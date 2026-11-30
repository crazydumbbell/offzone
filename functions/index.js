import { initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { onCall, onRequest, HttpsError } from 'firebase-functions/v2/https';
import { defineSecret } from 'firebase-functions/params';
import * as functionsV1 from 'firebase-functions/v1';
import { chargePass, deleteCustomer, spendRequest } from './purchases.js';
import {
  grantLifetimePro,
  hashPromoCode,
  isVerifiedAuthToken,
  normalizePromoCode,
  RedeemError,
} from './redeem.js';

initializeApp();
const db = getFirestore();
const secret = defineSecret('REVENUECAT_SECRET_KEY');
const project = 'projb8a02e7b';

async function requireActiveUser(uid) {
  let user;
  try {
    user = await getAuth().getUser(uid);
  } catch (error) {
    if (error?.code === 'auth/user-not-found' || error?.code === 'auth/user-disabled') {
      throw new HttpsError('unauthenticated', 'Sign in again.');
    }
    throw error;
  }
  if (user.disabled) throw new HttpsError('unauthenticated', 'Sign in again.');
}

export const spendUnlockPass = onCall({
  region: 'us-central1', secrets: [secret], timeoutSeconds: 30,
  maxInstances: 3, concurrency: 10, memory: '256MiB'
}, async request => {
  try {
    const uid = request.auth?.uid;
    const { key, sessionID } = spendRequest(uid, request.data);
    // Callable authentication verifies the token; also reject deleted/disabled
    // accounts whose otherwise-valid token has not expired yet.
    await requireActiveUser(uid);
    const account = db.collection('purchaseAccounts').doc(uid);
    const receipt = account.collection('spends').doc(key);
    const state = await db.runTransaction(async tx => {
      const [owner, existing] = await Promise.all([tx.get(account), tx.get(receipt)]);
      if (owner.get('deleted')) throw new HttpsError('unauthenticated', 'Account deleted.');
      if (existing.exists) return existing.data();
      const initial = { sessionID, status: 'pending', createdAt: Date.now() };
      tx.set(receipt, initial);
      return initial;
    });
    if (state.status === 'cancelled') return { sessionID, spent: false };
    if (!['pending', 'spent'].includes(state.status)) {
      throw new HttpsError('unavailable', 'The pass result needs review.');
    }
    if (state.status !== 'spent') {
      // RevenueCat documents at-most-once execution for the same idempotency key.
      // Pending requests always reuse that key, including after process death.
      await chargePass({ uid, key, secret: secret.value(), project });
      await receipt.update({ status: 'spent', completedAt: Date.now() });
    }
    return { sessionID, spent: true };
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    const code = ['unauthenticated', 'invalid-argument', 'failed-precondition'].includes(error?.code)
      ? error.code : 'unavailable';
    throw new HttpsError(code, code === 'failed-precondition'
      ? 'No unlock pass is available. Refresh your balance.' : 'Please retry the same request.');
  }
});

// Never replay a debit for a session the client can no longer release. A missing
// receipt is cancelled transactionally so a delayed spend cannot debit it later.
// Existing pending receipts stay uncertain; only a trusted ledger result may
// resolve them. Client claims about session expiry cannot authorize a refund.
export const reconcileUnlockPass = onCall({
  region: 'us-central1', timeoutSeconds: 30,
  maxInstances: 3, concurrency: 10, memory: '256MiB'
}, async request => {
  try {
    const uid = request.auth?.uid;
    const { key, sessionID } = spendRequest(uid, request.data);
    await requireActiveUser(uid);
    const account = db.collection('purchaseAccounts').doc(uid);
    const receipt = account.collection('spends').doc(key);
    const status = await db.runTransaction(async tx => {
      const [owner, existing] = await Promise.all([tx.get(account), tx.get(receipt)]);
      if (owner.get('deleted')) throw new HttpsError('unauthenticated', 'Account deleted.');
      if (!existing.exists) {
        tx.set(receipt, { sessionID, status: 'cancelled', createdAt: Date.now() });
        return 'cancelled';
      }
      const status = existing.get('status');
      if (!['cancelled', 'pending', 'spent'].includes(status)) {
        throw new HttpsError('unavailable', 'The pass result needs review.');
      }
      if (status !== 'cancelled') tx.update(receipt, { reviewRequestedAt: Date.now() });
      return status;
    });
    return { sessionID, status };
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    const code = ['unauthenticated', 'invalid-argument'].includes(error?.code) ? error.code : 'unavailable';
    throw new HttpsError(code, 'Could not check the previous pass. Please retry.');
  }
});

// Auth deletion is supported by the first-generation trigger. Retry failures;
// never put a RevenueCat secret in the iOS client.
export const deleteRevenueCatCustomer = functionsV1.region('us-central1')
  .runWith({ secrets: ['REVENUECAT_SECRET_KEY'], failurePolicy: true, maxInstances: 2 })
  .auth.user().onDelete(async user => {
    const account = db.collection('purchaseAccounts').doc(user.uid);
    await account.set({ deleted: true });
    await deleteCustomer({ uid: user.uid, secret: process.env.REVENUECAT_SECRET_KEY, project });
    // Preserve the tombstone so late requests cannot create another customer.
    await db.recursiveDelete(account.collection('spends'));
  });

// Web-only partner code redemption (https://offzone.app/redeem/). Never linked inside mobile apps.
export const redeemPromoCode = onRequest({
  region: 'us-central1',
  secrets: [secret],
  cors: ['https://offzone.app'],
  timeoutSeconds: 30,
  maxInstances: 3,
  concurrency: 10,
  memory: '256MiB',
}, async (req, res) => {
  if (req.method !== 'POST') {
    res.status(405).json({ error: 'method-not-allowed', message: 'Use POST.' });
    return;
  }
  try {
    const authHeader = String(req.headers.authorization || '');
    const match = authHeader.match(/^Bearer\s+(.+)$/i);
    if (!match) {
      throw new RedeemError('unauthenticated', 401, 'Sign in to your Offzone account first.');
    }
    let decoded;
    try {
      decoded = await getAuth().verifyIdToken(match[1], true);
    } catch {
      throw new RedeemError('unauthenticated', 401, 'Session expired. Sign in again.');
    }
    if (!isVerifiedAuthToken(decoded)) {
      throw new RedeemError('email-unverified', 403, 'Verify your email address first, then try again.');
    }
    const uid = decoded.uid;
    await requireActiveUser(uid);

    const normalized = normalizePromoCode(req.body?.code);
    const codeHash = hashPromoCode(normalized);
    const codeRef = db.collection('promoCodes').doc(codeHash);
    const accountRef = db.collection('purchaseAccounts').doc(uid);

    const claim = await db.runTransaction(async tx => {
      const [ownerDoc, codeDoc] = await Promise.all([tx.get(accountRef), tx.get(codeRef)]);
      if (ownerDoc.get('deleted')) {
        throw new RedeemError('unauthenticated', 401, 'Account deleted.');
      }
      if (!codeDoc.exists) {
        throw new RedeemError('invalid-code', 404, 'Code not found. Check for typos and try again.');
      }
      const data = codeDoc.data() || {};
      if (data.status === 'redeemed') {
        if (data.redeemedBy === uid) return { state: 'already-owned', batch: data.batch || null };
        throw new RedeemError('already-redeemed', 409, 'This code has already been redeemed.');
      }
      if (data.status === 'pending') {
        if (data.redeemedBy === uid) return { state: 'retry-grant', batch: data.batch || null };
        throw new RedeemError('already-redeemed', 409, 'This code is currently being redeemed.');
      }
      if (data.status !== 'available') {
        throw new RedeemError('invalid-code', 404, 'Code is not active.');
      }
      tx.update(codeRef, {
        status: 'pending',
        redeemedBy: uid,
        claimedAt: Date.now(),
      });
      return { state: 'grant', batch: data.batch || null };
    });

    if (claim.state !== 'already-owned') {
      await grantLifetimePro({ uid, secret: secret.value(), project });
      await codeRef.update({
        status: 'redeemed',
        redeemedAt: Date.now(),
      });
    }

    res.status(200).json({
      ok: true,
      alreadyRedeemed: claim.state === 'already-owned',
      entitlement: 'offzone_pro',
    });
  } catch (error) {
    if (error instanceof RedeemError) {
      res.status(error.status).json({ error: error.code, message: error.message });
      return;
    }
    if (error instanceof HttpsError) {
      const status = error.code === 'unauthenticated' ? 401 : 400;
      res.status(status).json({ error: error.code, message: error.message });
      return;
    }
    res.status(500).json({ error: 'internal', message: 'Something went wrong. Please retry.' });
  }
});
