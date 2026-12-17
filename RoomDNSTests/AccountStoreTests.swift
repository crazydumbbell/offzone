import XCTest
import FirebaseAuth
import RevenueCat
@testable import RoomDNS

final class AccountStoreTests: XCTestCase {
    func testJournalDraftGuardKeepsOtherUnsavedEditorDirtyAfterSavingOne() {
        let plan = ProJournalData.Plan(intention: "Read", context: "personal", weekdays: [2])
        let reflection = ProJournalData.Reflection(note: "A quiet hour", outcome: "Kept my intention")
        var baseline = JournalDraftBaseline(plan: plan, reflection: reflection)
        var editedPlan = plan
        editedPlan.weekdays.insert(3)
        var editedReflection = reflection
        editedReflection.note = "New unsaved reflection"
        XCTAssertFalse(baseline.hasChanges(plan: plan, reflection: reflection))
        XCTAssertTrue(baseline.hasChanges(plan: editedPlan, reflection: reflection))
        baseline.plan = editedPlan // Saving the plan must not discard the reflection warning.
        XCTAssertTrue(baseline.hasChanges(plan: editedPlan, reflection: editedReflection))
        baseline.reflection = editedReflection
        XCTAssertFalse(baseline.hasChanges(plan: editedPlan, reflection: editedReflection))
        editedPlan.context = "work"
        XCTAssertTrue(baseline.hasChanges(plan: editedPlan, reflection: editedReflection))
    }

    @MainActor
    func testResetIdentitySynchronouslyPreservesStarterAccessAndAnonymousSyncPolicy() {
        let suiteName = "com.exchip.roomdns.account-reset.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let now = Date.now
        let start = now.addingTimeInterval(-2 * 86_400)
        _ = StarterAccessPolicy.ensureStarted(defaults: defaults, now: start)

        let account = AccountStore(bundle: Bundle(for: Self.self), starterDefaults: defaults)
        account.refreshStarterAccess(now: now)
        XCTAssertEqual(account.starterRemainingDays, 12)

        account.resetIdentityStateSynchronously(now: now)
        XCTAssertFalse(account.isPro)
        XCTAssertEqual(account.starterRemainingDays, 12)
        XCTAssertTrue(account.hasAppAccess)

        XCTAssertTrue(AccountStore.shouldSyncPurchasesAfterLogin(pendingAnonymousRestore: true))
        XCTAssertFalse(AccountStore.shouldSyncPurchasesAfterLogin(pendingAnonymousRestore: false))
    }

    @MainActor
    func testProAccessRequiresCurrentIdentityAndUnexpiredVerifiedEntitlement() {
        let expiry = Date(timeIntervalSince1970: 100)
        func allowed(signedIn: Bool = true, current: String? = "a", owner: String? = "a",
                     verified: Bool = true, expiration: Date? = Date(timeIntervalSince1970: 100),
                     now: Date = Date(timeIntervalSince1970: 99)) -> Bool {
            AccountStore.proAccessIsValid(signedIn: signedIn, currentUID: current,
                entitlementUID: owner, verifiedActive: verified, expirationDate: expiration, now: now)
        }
        XCTAssertTrue(allowed())
        XCTAssertFalse(allowed(now: expiry))
        XCTAssertFalse(allowed(now: expiry.addingTimeInterval(1)))
        XCTAssertFalse(allowed(signedIn: false))
        XCTAssertFalse(allowed(current: nil))
        XCTAssertFalse(allowed(current: "b"))
        XCTAssertFalse(allowed(owner: nil))
        XCTAssertFalse(allowed(verified: false))
        XCTAssertTrue(allowed(expiration: nil)) // Verified lifetime/promotional entitlement.
    }

    @MainActor
    func testPasswordOnlyIdentityRequiresVerificationAndEmailValidationPreservesAddress() throws {
        XCTAssertFalse(AccountStore.identityIsVerified(providerIDs: ["password"], emailVerified: false))
        XCTAssertTrue(AccountStore.identityIsVerified(providerIDs: ["password"], emailVerified: true))
        XCTAssertFalse(AccountStore.identityIsVerified(providerIDs: [], emailVerified: true))
        XCTAssertTrue(AccountStore.identityIsVerified(providerIDs: ["apple.com"], emailVerified: false))
        XCTAssertTrue(AccountStore.identityIsVerified(providerIDs: ["google.com", "password"], emailVerified: false))
        XCTAssertEqual(try AccountStore.validatedEmail("  person+offzone@example.com\n"), "person+offzone@example.com")
        for invalid in ["", "person", "@example.com", "a@@example.com", "a@.com", "a@example.", "a b@example.com"] {
            XCTAssertThrowsError(try AccountStore.validatedEmail(invalid))
        }
    }

    @MainActor
    func testMissingConfigurationStaysFreeAndOfferRequiresCompleteApproval() async {
        let account = AccountStore(bundle: Bundle(for: Self.self))
        XCTAssertFalse(account.isConfigured)
        XCTAssertFalse(account.isSignedIn)
        XCTAssertFalse(account.purchasesConfigured)
        XCTAssertFalse(account.canShowOffer)
        await account.refresh()
        await account.loadOfferings()
        await account.saveGoal("work")
        await account.signInWithEmail(email: "person@example.com", password: "password")
        await account.createEmailAccount(email: "person@example.com", password: "password")
        await account.linkEmailAccount(email: "person@example.com", password: "password")
        await account.sendEmailVerification()
        await account.reloadEmailVerification()
        await account.sendPasswordReset(email: "person@example.com")
        await account.signInWithGoogle()
        await account.deleteAccountWithPassword("password")
        await account.deleteAccountWithGoogle()
        XCTAssertFalse(account.googleSignInConfigured)
        XCTAssertFalse(account.needsEmailVerification)
        XCTAssertTrue(account.providerIDs.isEmpty)
        XCTAssertFalse(account.hasProAccess)
        XCTAssertFalse(account.isPro)
        XCTAssertTrue(account.packages.isEmpty)

        let legal = URL(string: "https://example.com/legal")!
        XCTAssertFalse(AccountStore.offerIsReady(ready: false, offeringID: "main", entitlementID: "pro", benefits: ["Implemented benefit"], termsURL: legal, privacyURL: legal))
        XCTAssertFalse(AccountStore.offerIsReady(ready: true, offeringID: "", entitlementID: "pro", benefits: ["Implemented benefit"], termsURL: legal, privacyURL: legal))
        XCTAssertFalse(AccountStore.offerIsReady(ready: true, offeringID: "main", entitlementID: "", benefits: ["Implemented benefit"], termsURL: legal, privacyURL: legal))
        XCTAssertFalse(AccountStore.offerIsReady(ready: true, offeringID: "main", entitlementID: "pro", benefits: [], termsURL: legal, privacyURL: legal))
        XCTAssertFalse(AccountStore.offerIsReady(ready: true, offeringID: "main", entitlementID: "pro", benefits: ["Implemented benefit"], termsURL: nil, privacyURL: legal))
        XCTAssertTrue(AccountStore.offerIsReady(ready: true, offeringID: "main", entitlementID: "pro", benefits: ["Implemented benefit"], termsURL: legal, privacyURL: legal))
    }

    func testSDKAndStoreErrorsMapToCleanLocalizedMessages() {
        let networkError = URLError(.notConnectedToInternet)
        let authMessage = AccountStore.localizedAuthError(networkError)
        XCTAssertFalse(authMessage.contains("NSURLErrorDomain"))
        XCTAssertFalse(authMessage.isEmpty)

        let wrongPassword = NSError(domain: AuthErrorDomain, code: AuthErrorCode.wrongPassword.rawValue)
        let authPasswordMessage = AccountStore.localizedAuthError(wrongPassword)
        XCTAssertFalse(authPasswordMessage.contains("FIRAuthErrorDomain"))
        XCTAssertFalse(authPasswordMessage.isEmpty)

        let storeProblem = ErrorCode.storeProblemError
        let storeMessage = AccountStore.localizedStoreError(storeProblem)
        XCTAssertFalse(storeMessage.contains("RevenueCat"))
        XCTAssertFalse(storeMessage.localizedCaseInsensitiveContains("continue with free"))
        XCTAssertFalse(storeMessage.isEmpty)
    }

    func testJournalDateKeyParsingHandlesValidAndInvalidDates() {
        XCTAssertNotNil(ProJournalStore.date(fromKey: "2026-11-22"))
        XCTAssertNil(ProJournalStore.date(fromKey: "2026-02-30"))
        XCTAssertNil(ProJournalStore.date(fromKey: "not-a-date"))
    }

    func testJournalOutcomeLocalizationKeySeparatesTryAgainWithoutChangingStoredValues() {
        XCTAssertEqual(ProJournalStore.outcomes, ["Kept my intention", "Partly", "Try again"])
        XCTAssertEqual(ProJournalStore.outcomeKey("Kept my intention"), "Kept my intention")
        XCTAssertEqual(ProJournalStore.outcomeKey("Partly"), "Partly")
        XCTAssertEqual(ProJournalStore.outcomeKey("Try again"), "journal_outcome_try_again")
    }

    func testAccountViewPolicyCollapsesSignInWhenProIsActiveAndDeduplicatesStatus() {
        XCTAssertTrue(AccountViewPolicy.showsSignInMethods(hasProAccess: false, signInExpanded: false))
        XCTAssertFalse(AccountViewPolicy.showsSignInMethods(hasProAccess: true, signInExpanded: false))
        XCTAssertTrue(AccountViewPolicy.showsSignInMethods(hasProAccess: true, signInExpanded: true))

        let status = "Your Pro subscription is active."
        XCTAssertFalse(AccountViewPolicy.showsAccountStatusMessage(status, matching: status))
        XCTAssertTrue(AccountViewPolicy.showsAccountStatusMessage("Email verified.", matching: status))
        XCTAssertFalse(AccountViewPolicy.showsAccountStatusMessage(nil, matching: status))
    }

    func testAccountOverviewAndManageSubscreenPolicies() {
        XCTAssertTrue(AccountViewPolicy.showsManageSubscriptionOnOverview(hasProAccess: true))
        XCTAssertFalse(AccountViewPolicy.showsManageSubscriptionOnOverview(hasProAccess: true, isLifetimePro: true))
        XCTAssertFalse(AccountViewPolicy.showsManageSubscriptionOnOverview(hasProAccess: false))
        XCTAssertEqual(AccountViewPolicy.subscriptionStatusKey(hasProAccess: true), "Your Pro subscription is active.")
        XCTAssertEqual(AccountViewPolicy.subscriptionStatusKey(hasProAccess: true, isLifetimePro: true), "pro_lifetime_sub")
        XCTAssertEqual(AccountViewPolicy.subscriptionStatusKey(hasProAccess: false), "No active subscription.")

        XCTAssertTrue(AccountViewPolicy.showsJournalLink(hasProAccess: true, hasLocalJournalFile: false))
        XCTAssertTrue(AccountViewPolicy.showsJournalLink(hasProAccess: false, hasLocalJournalFile: true))
        XCTAssertFalse(AccountViewPolicy.showsJournalLink(hasProAccess: false, hasLocalJournalFile: false))

        // Post-trial-expiry (starterRemainingDays == 0) overview must keep Upgrade and Sign in reachable.
        XCTAssertTrue(AccountViewPolicy.showsUpgradeOnOverview(hasProAccess: false, starterRemainingDays: 0))
        XCTAssertTrue(AccountViewPolicy.showsUpgradeOnOverview(hasProAccess: false, starterRemainingDays: 5))
        XCTAssertFalse(AccountViewPolicy.showsUpgradeOnOverview(hasProAccess: true, starterRemainingDays: 0))
        XCTAssertTrue(AccountViewPolicy.showsSignInButtonOnOverview(isSignedIn: false, isConfigured: true, hasProAccess: false))
        XCTAssertFalse(AccountViewPolicy.showsSignInButtonOnOverview(isSignedIn: true, isConfigured: true, hasProAccess: false))
        XCTAssertFalse(AccountViewPolicy.showsSignInButtonOnOverview(isSignedIn: false, isConfigured: false, hasProAccess: false))
        XCTAssertFalse(AccountViewPolicy.showsSignInButtonOnOverview(isSignedIn: false, isConfigured: true, hasProAccess: true))

        // Verified users keep Restore reachable even before RevenueCat finishes configuring/logging in.
        XCTAssertTrue(AccountViewPolicy.showsRestorePurchases(needsEmailVerification: false, offersEnabled: true, purchasesConfigured: false))
        XCTAssertTrue(AccountViewPolicy.showsRestorePurchases(needsEmailVerification: false, offersEnabled: false, purchasesConfigured: true))
        XCTAssertFalse(AccountViewPolicy.showsRestorePurchases(needsEmailVerification: true, offersEnabled: true, purchasesConfigured: true))
        XCTAssertFalse(AccountViewPolicy.showsRestorePurchases(needsEmailVerification: false, offersEnabled: false, purchasesConfigured: false))

        // Paywall Account sheet auto-dismisses only when Pro access is confirmed in the sign-in/manage flow.
        XCTAssertTrue(AccountViewPolicy.shouldAutoDismissAccountSheet(hasProAccess: true, startedInManage: true))
        XCTAssertFalse(AccountViewPolicy.shouldAutoDismissAccountSheet(hasProAccess: true, startedInManage: false))
        XCTAssertFalse(AccountViewPolicy.shouldAutoDismissAccountSheet(hasProAccess: false, startedInManage: true))

        XCTAssertFalse(AccountViewPolicy.showsSignInOutcomeBanner(.none))
        XCTAssertTrue(AccountViewPolicy.showsSignInOutcomeBanner(.checking))
        XCTAssertTrue(AccountViewPolicy.showsSignInOutcomeBanner(.proRestored))
        XCTAssertTrue(AccountViewPolicy.showsSignInOutcomeBanner(.signedInNoPro(email: "a@example.com")))
        XCTAssertTrue(AccountViewPolicy.showsSignInOutcomeBanner(.error("Network error.")))
    }

    @MainActor
    func testThreeBranchSignInOutcomeContract() {
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: false, hasProAccess: true,
                email: "pro@example.com", accountName: "Pro", errorMessage: nil, isChecking: false
            ),
            .proRestored
        )
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: false, hasProAccess: false,
                email: "free@example.com", accountName: "Free", errorMessage: nil, isChecking: false
            ),
            .signedInNoPro(email: "free@example.com")
        )
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: false, hasProAccess: false,
                email: "free@example.com", accountName: "Free", errorMessage: "Network error.", isChecking: false
            ),
            .error("Network error.")
        )
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: false, hasProAccess: false,
                email: "free@example.com", accountName: "Free", errorMessage: nil, isChecking: true
            ),
            .checking
        )
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: true, hasProAccess: false,
                email: "new@example.com", accountName: "New", errorMessage: nil, isChecking: false
            ),
            .none
        )
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: false, hasProAccess: false,
                email: "free@example.com", accountName: "Free",
                proCheckFailedMessage: "Timed out.", proCheckConfirmed: false,
                errorMessage: nil, isChecking: false
            ),
            .signedInProCheckFailed(email: "free@example.com", message: "Timed out.")
        )
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: true, needsEmailVerification: false, hasProAccess: false,
                email: "free@example.com", accountName: "Free",
                proCheckConfirmed: false,
                errorMessage: nil, isChecking: false
            ),
            .signedInProCheckFailed(
                email: "free@example.com",
                message: NSLocalizedString("Subscription service is unavailable right now. Please try again.", comment: "")
            )
        )
        XCTAssertTrue(AccountViewPolicy.showsSignInOutcomeBanner(
            .signedInProCheckFailed(email: "free@example.com", message: "Timed out.")
        ))
        XCTAssertFalse(AccountViewPolicy.showsInlineError(
            "Timed out.",
            outcome: .signedInProCheckFailed(email: "free@example.com", message: "Timed out.")
        ))
        XCTAssertEqual(
            AccountStore.resolveSignInOutcome(
                isSignedIn: false, needsEmailVerification: false, hasProAccess: false,
                email: "", accountName: "", errorMessage: nil, isChecking: false
            ),
            .none
        )
    }

    @MainActor
    func testCachedCustomerInfoDoesNotSkewClockAndIdentityPreservationMatchesUID() {
        let now = Date(timeIntervalSince1970: 1_700_000_000 + 15 * 86_400)
        let staleCacheDate = Date(timeIntervalSince1970: 1_700_000_000)
        XCTAssertNil(AccountStore.resolvedClockOffset(requestDate: staleCacheDate, now: now, isCached: true))
        XCTAssertEqual(AccountStore.resolvedClockOffset(requestDate: now.addingTimeInterval(2), now: now, isCached: false), 0)
        let freshSkew = AccountStore.resolvedClockOffset(requestDate: now.addingTimeInterval(-120), now: now, isCached: false)
        XCTAssertEqual(freshSkew ?? 0, -120, accuracy: 0.001)

        XCTAssertTrue(AccountStore.shouldPreserveIdentity(
            displayedUID: "u1", purchaseUID: "u1", nextUID: "u1",
            isVerified: true, purchasesConfigured: true, storeUserID: "u1"
        ))
        XCTAssertFalse(AccountStore.shouldPreserveIdentity(
            displayedUID: "u1", purchaseUID: "u1", nextUID: "u2",
            isVerified: true, purchasesConfigured: true, storeUserID: "u1"
        ))
        XCTAssertFalse(AccountStore.shouldPreserveIdentity(
            displayedUID: "u1", purchaseUID: "u1", nextUID: "u1",
            isVerified: false, purchasesConfigured: true, storeUserID: "u1"
        ))
        XCTAssertFalse(AccountStore.shouldPreserveIdentity(
            displayedUID: "u1", purchaseUID: "u1", nextUID: "u1",
            isVerified: true, purchasesConfigured: true, storeUserID: "anon"
        ))
        XCTAssertFalse(AccountStore.shouldPreserveIdentity(
            displayedUID: "u1", purchaseUID: nil, nextUID: "u1",
            isVerified: true, purchasesConfigured: true, storeUserID: "u1"
        ))
        XCTAssertTrue(AccountStore.canRetryStoreAction(canMakeStorePurchase: false, hasVerifiedAccount: true))
        XCTAssertTrue(AccountStore.canRetryStoreAction(canMakeStorePurchase: true, hasVerifiedAccount: false))
        XCTAssertFalse(AccountStore.canRetryStoreAction(canMakeStorePurchase: false, hasVerifiedAccount: false))
    }

    @MainActor
    func testSaveGoalWritePlansPreserveStarterAnchorWithMerge() {
        let suiteName = "com.exchip.roomdns.save-goal.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let started = Date(timeIntervalSince1970: 1_735_000_000)
        let anchor = StarterAccessPolicy.ensureStarted(defaults: defaults, now: started)
        let anchorMs = Int64(anchor.timeIntervalSince1970 * 1000)

        let primary = AccountStore.primaryGoalWritePlan(goal: "work", starterStartedAtMs: anchorMs)
        XCTAssertTrue(primary.merge, "Primary saveGoal write must merge so existing fields are not stripped")
        XCTAssertEqual(primary.data["goal"] as? String, "work")
        XCTAssertEqual(primary.data["starterStartedAt"] as? Int64, anchorMs)
        XCTAssertNotNil(primary.data["updatedAt"])

        let fallback = AccountStore.fallbackGoalWritePlan(goal: "rest")
        XCTAssertTrue(fallback.merge, "Fallback saveGoal write must merge to preserve existing server starterStartedAt")
        XCTAssertEqual(fallback.data["goal"] as? String, "rest")
        XCTAssertNil(fallback.data["starterStartedAt"], "Fallback updates goal/updatedAt via merge without pushing starterStartedAt forward")
        XCTAssertNotNil(fallback.data["updatedAt"])
    }

    func testJournalSummaryPolicyHidesZeroTilesWhenEmpty() {
        XCTAssertFalse(JournalSummaryPolicy.shouldShowSummary(planned: 0, reflected: 0, kept: 0))
        XCTAssertTrue(JournalSummaryPolicy.shouldShowSummary(planned: 3, reflected: 0, kept: 0))
        XCTAssertTrue(JournalSummaryPolicy.shouldShowSummary(planned: 0, reflected: 1, kept: 0))
        XCTAssertTrue(JournalSummaryPolicy.shouldShowSummary(planned: 5, reflected: 2, kept: 1))
        XCTAssertFalse(JournalSummaryPolicy.shouldShowCharacterCount(0))
        XCTAssertFalse(JournalSummaryPolicy.shouldShowCharacterCount(1599))
        XCTAssertTrue(JournalSummaryPolicy.shouldShowCharacterCount(1600))
        XCTAssertTrue(JournalSummaryPolicy.shouldShowCharacterCount(2000))
    }
}
