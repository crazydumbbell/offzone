# Offzone purchase backend

`spendUnlockPass` charges exactly one `PASS` to the authenticated Firebase UID; `deleteRevenueCatCustomer` retries RevenueCat cleanup after Firebase Auth deletion. RevenueCat owns the balance. Firestore `purchaseAccounts/{uid}/spends/{hash}` stores server-only idempotent spend receipts; root rules already deny client access. A deleted-account tombstone remains to reject late requests.

Deployed and verified ACTIVE on 2026-09-09: `reconcileUnlockPass` accepts the same session-only payload and returns `cancelled`, `pending`, or `spent`. It transactionally cancels a missing request so late delivery cannot charge it. Existing pending/spent receipts remain preserved for review; reconciliation never calls RevenueCat. Deploy the updated spend handler first, verify it is serving and let old handlers drain, then deploy reconciliation. Never expose cancellation while the old spend handler is still serving. Local gitignored notes (`_workspace/UNLOCK_RECONCILIATION_STATUS.md`) track scope and remaining compensation policy outside Git.

`spendUnlockPass` accepts callable JSON `{ "data": { "sessionID": "<64 lowercase hex characters>" } }`. The session ID hashes the actual local runtime generation **and current schedule occurrence**, not just a rule ID. The client persists the UID-specific request before sending, retries that exact ID after interruption, and clears it only after a locked same-session release. Purchase success by itself never releases restrictions. The stale-session compensation policy and signed-device verification are still pending; **do not enable sales yet**.

Deployment configuration:

- Firebase project `roomdns-exchip` uses Blaze on the user-authorized billing account (billing account ID kept outside Git). A monthly KRW 10,000 alert-only budget is active; it is not a spending cap.
- The scoped RevenueCat v2 key (Customers and Purchases read/write) is secured outside the repo and registered as Secret Manager `REVENUECAT_SECRET_KEY` version 1. Never ship it in the app.
- Legacy consumable `PASS` backend handlers remain deployed only for existing reconciliation compatibility and are disabled in v3.0.1 clients (Active Pro products: Monthly `$4.99`, Annual `$29.99`, Lifetime `$89.99`).
- Confirm RC customer-deletion retention policy, signed-device session race/recovery behavior and actual sandbox purchase/restore behavior.

Review/deploy only these functions:

```sh
env DEBUG='' firebase deploy --project roomdns-exchip --only functions:spendUnlockPass,functions:reconcileUnlockPass,functions:deleteRevenueCatCustomer --force --non-interactive
```

Local checks (no production writes):

```sh
npm --prefix functions test
env DEBUG='' PATH='/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin:/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin' firebase emulators:exec --project demo-roomdns --config firebase.auth-test.json --only firestore 'node tools/firebase-rules-check.mjs'
```

Email authentication, Functions receipt logic, and Firestore-rule regression (demo project only):

```sh
env DEBUG='' PATH='/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin:/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin' firebase emulators:exec --project demo-roomdns --config firebase.auth-test.json --only auth,firestore 'npm --prefix functions test'
```

`auth-rules.test.js` checks email signup/verification/reset/deletion, explicit Google/Apple linking with the same UID, verified write access, cross-account denial, invalid goals, and unverified owners retaining read/delete access. Provider credentials and email action codes here are emulated; this does not verify OAuth UI or real mail delivery. `firestore.rules` enforces verified identity for `users/{uid}` writes server-side, matching the app. A linked Google/Apple identity remains eligible without separate email verification. `users/{uid}` also accepts an optional `starterStartedAt` integer epoch-ms anchor (`>= 1700000000000` and `<= request.time + 24h`) that cannot be stripped or moved forward once stored, blocking trial clock resets.

`userFeedback/{feedbackId}` remains intentionally create-only without requiring `request.auth != null` because Offzone runs account-free for the 14-day starter window and Day 15+ Free Forever floor, and users hitting sign-in failures must still be able to file reports. Reads, updates, and deletes are denied; rules enforce field allowlists, trimmed message length (`3..2000`), version/locale bounds, server timestamps, and strict `uid == request.auth.uid` binding whenever `uid` is supplied.

`redeemPromoCode` (`executePromoRedemption` in `redeem.js`) claims available codes transactionally as `pending` before calling RevenueCat `grantLifetimePro`. If RevenueCat fails, a compensating transaction rolls the code back to `available` and deletes `redeemedBy`, `claimedBy`, and `claimedAt` (only while still `pending` for that UID) so the code is never pinned on transient upstream errors.

The emulator test exercises the actual function/Firestore receipt code while mocking authentication lookup and the external RC API. It covers concurrent replay, lost response after remote commit, persisted success, disabled/deleted accounts and cleanup retry. It does not prove Apple purchases or Firebase callable token verification; those require integration/device tests.

References: [RC currency security/idempotency](https://www.revenuecat.com/docs/offerings/virtual-currency), [customer deletion](https://www.revenuecat.com/docs/api-v2/customer), [Firebase billing/deploy](https://firebase.google.com/docs/functions/get-started), [Auth deletion trigger](https://firebase.google.com/docs/auth/extend-with-functions).

Live RC ledger check: local gitignored `_workspace/revenuecat-ledger-check.json` verifies administrative test credit, repeated same-key debit, rejection at zero balance and customer deletion (404). No Apple purchase was made.

Deployment completed 2026-09-07 09:35 UTC: `spendUnlockPass` and `deleteRevenueCatCustomer` ACTIVE in us-central1 on Node.js 22 with secret version 1 (`reconcileUnlockPass` deployed ACTIVE on 2026-09-09). Live missing-token and invalid-token requests returned 401 / UNAUTHENTICATED. This validates the deployed authentication boundary, not a successful purchase or authenticated debit. Local gitignored `_workspace/functions-deployment-status.json` and `_workspace/functions-live-auth-verification.json` hold those logs outside Git. Container images older than 1 day are automatically cleaned up.
