import test from 'node:test';
import assert from 'node:assert/strict';
import { executePromoRedemption, RedeemError } from '../redeem.js';

const DELETE_SENTINEL = Symbol('FieldValue.delete');

function createFakeFirestore(initialDocs = {}) {
  const store = new Map();
  for (const [path, data] of Object.entries(initialDocs)) {
    store.set(path, { ...data });
  }

  function makeRef(path) {
    return {
      path,
      async update(patch) {
        if (!store.has(path)) throw new Error(`Missing doc ${path}`);
        const next = { ...store.get(path) };
        for (const [k, v] of Object.entries(patch)) {
          if (v === DELETE_SENTINEL) delete next[k];
          else next[k] = v;
        }
        store.set(path, next);
      },
    };
  }

  function makeSnap(path) {
    const exists = store.has(path);
    const data = exists ? { ...store.get(path) } : undefined;
    return {
      exists,
      data: () => (exists ? { ...data } : undefined),
      get: field => (exists ? data[field] : undefined),
    };
  }

  return {
    store,
    collection(col) {
      return {
        doc(id) {
          return makeRef(`${col}/${id}`);
        },
      };
    },
    async runTransaction(fn) {
      const updates = [];
      const tx = {
        async get(ref) {
          return makeSnap(ref.path);
        },
        update(ref, patch) {
          updates.push([ref, patch]);
        },
      };
      const result = await fn(tx);
      for (const [ref, patch] of updates) {
        await ref.update(patch);
      }
      return result;
    },
  };
}

test('executePromoRedemption rolls back pending lock to available when grantLifetimePro fails and allows clean retry', async () => {
  const codeHash = 'hash-rollback-1';
  const db = createFakeFirestore({
    [`promoCodes/${codeHash}`]: { status: 'available', batch: 'launch-2026' },
  });

  let attempts = 0;
  const grantFn = async () => {
    attempts++;
    if (attempts === 1) {
      throw new RedeemError('upstream-error', 503, 'Could not grant Pro access right now. Please retry.');
    }
  };

  await assert.rejects(
    () => executePromoRedemption({
      db,
      uid: 'uid-alice',
      codeHash,
      secretValue: 'sk_test',
      project: 'projb8a02e7b',
      grantFn,
      now: () => 1760000000000,
      deleteFieldValue: () => DELETE_SENTINEL,
    }),
    err => err instanceof RedeemError && err.code === 'upstream-error' && err.status === 503,
  );

  // Code must be restored to available with no dangling ownership/timestamp markers.
  const afterFailure = db.store.get(`promoCodes/${codeHash}`);
  assert.equal(afterFailure.status, 'available');
  assert.equal('redeemedBy' in afterFailure, false);
  assert.equal('claimedBy' in afterFailure, false);
  assert.equal('claimedAt' in afterFailure, false);
  assert.equal(afterFailure.batch, 'launch-2026');

  // Subsequent retry (even by another user or the same user) succeeds cleanly.
  const retryResult = await executePromoRedemption({
    db,
    uid: 'uid-alice',
    codeHash,
    secretValue: 'sk_test',
    project: 'projb8a02e7b',
    grantFn,
    now: () => 1760000005000,
    deleteFieldValue: () => DELETE_SENTINEL,
  });

  assert.deepEqual(retryResult, {
    ok: true,
    alreadyRedeemed: false,
    entitlement: 'offzone_pro',
  });
  const afterSuccess = db.store.get(`promoCodes/${codeHash}`);
  assert.equal(afterSuccess.status, 'redeemed');
  assert.equal(afterSuccess.redeemedBy, 'uid-alice');
  assert.equal(afterSuccess.redeemedAt, 1760000005000);
});

test('executePromoRedemption rollback does not revert if code was concurrently moved to redeemed', async () => {
  const codeHash = 'hash-race-1';
  const db = createFakeFirestore({
    [`promoCodes/${codeHash}`]: { status: 'available' },
  });

  const grantFn = async () => {
    // Simulate a concurrent completion marking the doc redeemed before this call fails.
    db.store.set(`promoCodes/${codeHash}`, {
      status: 'redeemed',
      redeemedBy: 'uid-alice',
      redeemedAt: 1760000001000,
    });
    throw new RedeemError('upstream-error', 503, 'Timeout after remote grant.');
  };

  await assert.rejects(
    () => executePromoRedemption({
      db,
      uid: 'uid-alice',
      codeHash,
      secretValue: 'sk_test',
      project: 'projb8a02e7b',
      grantFn,
      now: () => 1760000000000,
      deleteFieldValue: () => DELETE_SENTINEL,
    }),
    RedeemError,
  );

  assert.equal(db.store.get(`promoCodes/${codeHash}`).status, 'redeemed');
});
