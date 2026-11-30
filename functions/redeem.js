import { createHash } from 'node:crypto';

export const PROMO_ENTITLEMENT_ID = 'entl57ca66e7ab';
export const LIFETIME_EXPIRES_AT_MS = 4102444800000; // 2100-01-01T00:00:00Z

export class RedeemError extends Error {
  constructor(code, status, message) {
    super(message);
    this.code = code;
    this.status = status;
  }
}

export function normalizePromoCode(raw) {
  if (typeof raw !== 'string') {
    throw new RedeemError('invalid-code', 400, 'Enter a valid redemption code.');
  }
  const normalized = raw.trim().toUpperCase().replace(/\s+/g, '');
  if (normalized.length < 3 || normalized.length > 200 || !/^[A-Z0-9_-]+$/.test(normalized)) {
    throw new RedeemError('invalid-code', 400, 'Enter a valid redemption code.');
  }
  return normalized;
}

export function hashPromoCode(normalizedCode) {
  return createHash('sha256').update(normalizedCode, 'utf8').digest('hex');
}

export function isVerifiedAuthToken(decoded) {
  if (!decoded || typeof decoded.uid !== 'string' || !decoded.uid.length) return false;
  if (decoded.email_verified === true) return true;
  const identities = decoded.firebase?.identities;
  if (identities && typeof identities === 'object') {
    return Object.prototype.hasOwnProperty.call(identities, 'apple.com') ||
      Object.prototype.hasOwnProperty.call(identities, 'google.com');
  }
  return false;
}

export async function grantLifetimePro({
  uid,
  secret,
  project,
  entitlementId = PROMO_ENTITLEMENT_ID,
  expiresAt = LIFETIME_EXPIRES_AT_MS,
  fetchImpl = fetch,
}) {
  const headers = {
    Authorization: `Bearer ${secret}`,
    'Content-Type': 'application/json',
  };
  const base = `https://api.revenuecat.com/v2/projects/${encodeURIComponent(project)}`;
  // Ensure the RevenueCat customer record exists before granting (handles web-first signups).
  const createRes = await fetchImpl(`${base}/customers`, {
    method: 'POST',
    headers,
    body: JSON.stringify({ id: uid }),
    signal: AbortSignal.timeout(15000),
  });
  if (!createRes.ok && createRes.status !== 409) {
    throw new RedeemError('upstream-error', 503, 'Could not connect to billing service. Please retry.');
  }
  const grantRes = await fetchImpl(
    `${base}/customers/${encodeURIComponent(uid)}/actions/grant_entitlement`,
    {
      method: 'POST',
      headers,
      body: JSON.stringify({ entitlement_id: entitlementId, expires_at: expiresAt }),
      signal: AbortSignal.timeout(15000),
    },
  );
  if (!grantRes.ok) {
    throw new RedeemError('upstream-error', 503, 'Could not grant Pro access right now. Please retry.');
  }
}
