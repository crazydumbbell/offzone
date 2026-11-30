import test from 'node:test';
import assert from 'node:assert/strict';
import {
  grantLifetimePro,
  hashPromoCode,
  isVerifiedAuthToken,
  normalizePromoCode,
  RedeemError,
} from './redeem.js';

test('normalizePromoCode trims, uppercases, and validates length/charset', () => {
  assert.equal(normalizePromoCode('  as-ab12_cd34  '), 'AS-AB12_CD34');
  assert.throws(() => normalizePromoCode('ab'), RedeemError);
  assert.throws(() => normalizePromoCode('bad code!'), RedeemError);
  assert.throws(() => normalizePromoCode(12345), RedeemError);
});

test('hashPromoCode is deterministic SHA-256 hex', () => {
  const h = hashPromoCode('OFFZONE-TEST-1234');
  assert.match(h, /^[a-f0-9]{64}$/);
  assert.equal(h, hashPromoCode('OFFZONE-TEST-1234'));
});

test('isVerifiedAuthToken accepts verified email, Apple, and Google identities only', () => {
  assert.equal(isVerifiedAuthToken({ uid: 'u1', email_verified: true }), true);
  assert.equal(isVerifiedAuthToken({ uid: 'u1', email_verified: false, firebase: { identities: { 'google.com': ['1'] } } }), true);
  assert.equal(isVerifiedAuthToken({ uid: 'u1', email_verified: false, firebase: { identities: { 'apple.com': ['1'] } } }), true);
  assert.equal(isVerifiedAuthToken({ uid: 'u1', email_verified: false, firebase: { identities: { password: ['a@b.com'] } } }), false);
  assert.equal(isVerifiedAuthToken(null), false);
});

test('grantLifetimePro creates customer (allowing 409) and grants lifetime entitlement', async () => {
  const calls = [];
  const fetchImpl = async (url, opts) => {
    calls.push({ url, method: opts.method, body: JSON.parse(opts.body) });
    if (calls.length === 1) return { ok: false, status: 409 };
    return { ok: true, status: 201 };
  };
  await grantLifetimePro({ uid: 'uid-123', secret: 'sk_test', project: 'projb8a02e7b', fetchImpl });
  assert.equal(calls.length, 2);
  assert.match(calls[0].url, /\/projects\/projb8a02e7b\/customers$/);
  assert.deepEqual(calls[0].body, { id: 'uid-123' });
  assert.match(calls[1].url, /\/customers\/uid-123\/actions\/grant_entitlement$/);
  assert.equal(calls[1].body.entitlement_id, 'entl57ca66e7ab');
  assert.equal(calls[1].body.expires_at, 4102444800000);
});

test('grantLifetimePro throws RedeemError on upstream failure', async () => {
  const fetchImpl = async () => ({ ok: false, status: 500 });
  await assert.rejects(
    () => grantLifetimePro({ uid: 'uid-123', secret: 'sk_test', project: 'projb8a02e7b', fetchImpl }),
    err => err instanceof RedeemError && err.status === 503,
  );
});
