package com.exchip.offzone

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import org.junit.Assert.*
import org.junit.Test

class AccountIdentityTest {
    @Test fun identityAndExpiryNeverLeakAcrossAccounts() {
        assertFalse(AccountIdentity.verified(setOf("password"), false))
        assertTrue(AccountIdentity.verified(setOf("google.com"), false))
        assertTrue(AccountIdentity.verified(setOf("apple.com", "password"), false))
        assertTrue(AccountIdentity.verified(setOf("password"), true))
        assertFalse(AccountIdentity.accepts("B", "A", 2, 1))
        assertFalse(AccountIdentity.accepts("A", "A", 3, 1)) // A -> B -> A still rejects old callback.
        assertFalse(AccountIdentity.accepts(null, null, 1, 1))
        assertTrue(AccountIdentity.accepts("A", "A", 3, 3))
        assertFalse(AccountIdentity.proAccess("B", "A", true, null, 100))
        assertFalse(AccountIdentity.proAccess(null, "A", true, null, 100))
        assertFalse(AccountIdentity.proAccess("A", "A", true, 100, 100))
        assertFalse(AccountIdentity.proAccess("A", "A", false, 101, 100))
        assertTrue(AccountIdentity.proAccess("A", "A", true, 101, 100))
        assertTrue(AccountIdentity.sessionID("a".repeat(64)))
        assertFalse(AccountIdentity.sessionID("A".repeat(64)))
        assertFalse(AccountIdentity.sessionID("a".repeat(63)))
    }

    @Test fun entitlementActiveAllowsPlaySandboxInRelease() {
        // Release production entitlement -> active
        assertTrue(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = true, isDebug = false, isSandbox = false, isPlayStore = true,
        ))
        assertTrue(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = true, isDebug = false, isSandbox = false, isPlayStore = false,
        ))
        // Release Play Store sandbox (Play license tester) -> active
        assertTrue(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = true, isDebug = false, isSandbox = true, isPlayStore = true,
        ))
        // Release non-Play sandbox (e.g. iOS App Store sandbox) -> inactive
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = true, isDebug = false, isSandbox = true, isPlayStore = false,
        ))
        // Debug non-Play sandbox -> active
        assertTrue(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = true, isDebug = true, isSandbox = true, isPlayStore = false,
        ))
        // Verification failed -> inactive across all build/store combinations
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = true, hasEntitlement = true, isDebug = false, isSandbox = false, isPlayStore = true,
        ))
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = true, hasEntitlement = true, isDebug = false, isSandbox = true, isPlayStore = true,
        ))
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = true, hasEntitlement = true, isDebug = true, isSandbox = true, isPlayStore = false,
        ))
        // Missing entitlement -> inactive across all build/store combinations
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = false, isDebug = false, isSandbox = false, isPlayStore = true,
        ))
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = false, isDebug = false, isSandbox = true, isPlayStore = true,
        ))
        assertFalse(AccountIdentity.entitlementActive(
            verificationFailed = false, hasEntitlement = false, isDebug = true, isSandbox = true, isPlayStore = false,
        ))
    }

    @Test fun rejectsIncompleteFirebaseInitProviderOptions() {
        assertFalse(AccountIdentity.hasCompleteFirebaseOptions("api-key", "1:123:android:abc", null))
        assertFalse(AccountIdentity.hasCompleteFirebaseOptions("api-key", "1:123:android:abc", "   "))
        assertFalse(AccountIdentity.hasCompleteFirebaseOptions(null, "1:123:android:abc", "roomdns-exchip"))
        assertFalse(AccountIdentity.hasCompleteFirebaseOptions("api-key", "", "roomdns-exchip"))
        assertTrue(AccountIdentity.hasCompleteFirebaseOptions("api-key", "1:123:android:abc", "roomdns-exchip"))
    }

    @Test fun identityPreservationRestoreAndPaywallReturnPolicies() {
        assertTrue(AccountIdentity.shouldPreserveIdentity("u1", "u1", "u1", true, true, "u1"))
        assertFalse(AccountIdentity.shouldPreserveIdentity("u1", "u1", "u2", true, true, "u1"))
        assertFalse(AccountIdentity.shouldPreserveIdentity("u1", "u1", "u1", false, true, "u1"))
        assertFalse(AccountIdentity.shouldPreserveIdentity("u1", "u1", "u1", true, true, "anon"))
        assertFalse(AccountIdentity.shouldPreserveIdentity("u1", null, "u1", true, true, "u1"))

        assertTrue(AccountIdentity.canAttemptStoreRestore(verified = true, offersEnabled = true, purchasesConfigured = false))
        assertTrue(AccountIdentity.canAttemptStoreRestore(verified = true, offersEnabled = false, purchasesConfigured = true))
        assertFalse(AccountIdentity.canAttemptStoreRestore(verified = false, offersEnabled = true, purchasesConfigured = true))
        assertFalse(AccountIdentity.canAttemptStoreRestore(verified = true, offersEnabled = false, purchasesConfigured = false))

        assertTrue(AccountIdentity.shouldShowSignInAction(null))
        assertFalse(AccountIdentity.shouldShowSignInAction("u1"))

        assertTrue(AccountIdentity.shouldAutoReturnToPaywall(HardPaywallFlow.ROUTE_PAYWALL, "", true))
        assertTrue(AccountIdentity.shouldAutoReturnToPaywall(HardPaywallFlow.ROUTE_PAYWALL, "monthly", true))
        assertFalse(AccountIdentity.shouldAutoReturnToPaywall(HardPaywallFlow.ROUTE_PAYWALL, null, true))
        assertFalse(AccountIdentity.shouldAutoReturnToPaywall(HardPaywallFlow.ROUTE_PAYWALL, "monthly", false))
        assertFalse(AccountIdentity.shouldAutoReturnToPaywall(HardPaywallFlow.ROUTE_HOME, "monthly", true))
    }

    @Test fun lifetimeCacheHydrationThreeWayOutcomeAndFeedbackTimeout() {
        // BPR-07: Lifetime Pro detection.
        assertTrue(AccountIdentity.isLifetimeEntitlement(null, false, "com.exchip.roomdns.pro.annual"))
        assertTrue(AccountIdentity.isLifetimeEntitlement(999L, true, "promo_grant"))
        assertTrue(AccountIdentity.isLifetimeEntitlement(999L, false, "com.exchip.roomdns.pro.lifetime"))
        assertFalse(AccountIdentity.isLifetimeEntitlement(999L, false, "com.exchip.roomdns.pro.annual"))

        // BPR-01: Synchronous offline cache hydration enforces strict UID and expiry comparison.
        assertTrue(AccountIdentity.cachedProAccess("u1", "u1", true, null, 1_000L))
        assertTrue(AccountIdentity.cachedProAccess("u1", "u1", true, 1_001L, 1_000L))
        assertFalse(AccountIdentity.cachedProAccess("u1", "u1", true, 1_000L, 1_000L))
        assertFalse(AccountIdentity.cachedProAccess("u1", "u2", true, 2_000L, 1_000L))
        assertFalse(AccountIdentity.cachedProAccess("u1", "u1", false, 2_000L, 1_000L))

        assertEquals("u1", AccountIdentity.effectiveEntitlementUID("u1", null, "u1", "u1"))
        assertEquals("u1", AccountIdentity.effectiveEntitlementUID("u1", "u1", "u1", null))
        assertNull(AccountIdentity.effectiveEntitlementUID("u1", "u2", "u1", "u1"))
        assertNull(AccountIdentity.effectiveEntitlementUID("u2", null, "u1", "u1"))
        assertNull(AccountIdentity.effectiveEntitlementUID(null, null, "u1", "u1"))

        // 4-way login outcome contract: RC failures never masquerade as SIGNED_IN_NO_PRO (Opus N1).
        assertEquals(
            AuthOutcomeKind.PRO_RESTORED,
            AccountIdentity.classifyAuthOutcome(signedIn = true, verified = true, hasPro = true, email = "a@b.com", error = null)?.kind,
        )
        assertEquals(
            AuthOutcomeKind.SIGNED_IN_NO_PRO,
            AccountIdentity.classifyAuthOutcome(signedIn = true, verified = true, hasPro = false, email = "a@b.com", error = null)?.kind,
        )
        val checkFailed = AccountIdentity.classifyAuthOutcome(
            signedIn = true,
            verified = true,
            hasPro = false,
            email = "a@b.com",
            error = null,
            purchaseCheckFailed = true,
            purchaseCheckError = "network timeout",
        )
        assertEquals(AuthOutcomeKind.CHECK_FAILED, checkFailed?.kind)
        assertEquals("network timeout", checkFailed?.message)
        assertEquals(
            AuthOutcomeKind.ERROR,
            AccountIdentity.classifyAuthOutcome(signedIn = false, verified = false, hasPro = false, email = "", error = "network")?.kind,
        )
        assertNull(AccountIdentity.classifyAuthOutcome(signedIn = true, verified = false, hasPro = false, email = "a@b.com", error = null))

        // Reset password dialog email check + BPR-02 12s feedback timeout.
        assertTrue(AccountIdentity.isValidEmail("user@example.com"))
        assertFalse(AccountIdentity.isValidEmail("   "))
        assertFalse(AccountIdentity.isValidEmail("not-an-email"))
        assertEquals(12_000L, AccountStore.FEEDBACK_TIMEOUT_MS)
    }

    @Test fun saveGoalUsesMergeWriteToPreserveStarterAnchor() {
        // R2: saveGoal must merge so server-anchored starterStartedAt is never stripped (avoiding PERMISSION_DENIED).
        assertEquals(SetOptions.merge(), AccountStore.GOAL_WRITE_OPTIONS)
        val payload = AccountStore.goalWritePayload("presence")
        assertEquals(setOf("goal", "updatedAt"), payload.keys)
        assertEquals("presence", payload["goal"])
        assertEquals(FieldValue.serverTimestamp(), payload["updatedAt"])
        assertFalse("starterStartedAt" in payload)
        assertTrue(runCatching { AccountStore.goalWritePayload("invalid_goal") }.isFailure)
    }
}
