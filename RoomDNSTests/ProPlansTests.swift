import XCTest
import RevenueCat
@testable import RoomDNS

final class ProPlansTests: XCTestCase {
    private func plan(_ amount: String, annual: Bool = false, currency: String? = "USD", trial: Int? = nil) -> ProPlanDisplay {
        .init(id: annual ? "annual" : "monthly", annual: annual, price: Decimal(string: amount)!,
              priceText: amount, currency: currency, trialDays: trial)
    }

    func testOnlyEligibleFreeTrialsArePromised() {
        XCTAssertTrue(ProPlanMath.canUseFreeTrial(eligibility: .eligible, mode: .freeTrial))
        for status: IntroEligibilityStatus? in [nil, .unknown, .ineligible] {
            XCTAssertFalse(ProPlanMath.canUseFreeTrial(eligibility: status, mode: .freeTrial))
        }
        XCTAssertFalse(ProPlanMath.canUseFreeTrial(eligibility: .eligible, mode: .payAsYouGo))
        XCTAssertFalse(ProPlanMath.canUseFreeTrial(eligibility: .eligible, mode: .payUpFront))
        XCTAssertFalse(ProPlanMath.canUseFreeTrial(eligibility: .eligible, mode: nil))
    }

    func testSavingsRoundToNearestAndOnlyCompareMatchingCurrencies() {
        XCTAssertEqual(ProPlanMath.savingsPercent(annual: plan("29.99", annual: true), monthly: plan("4.99")), 50)
        XCTAssertEqual(ProPlanMath.savingsPercent(annual: plan("50.001", annual: true), monthly: plan("10")), 58)
        XCTAssertEqual(ProPlanMath.savingsPercent(annual: plan("60.6", annual: true), monthly: plan("10")), 50)
        XCTAssertEqual(ProPlanMath.savingsPercent(annual: plan("60.7", annual: true), monthly: plan("10")), 49)
        XCTAssertNil(ProPlanMath.savingsPercent(annual: plan("60", annual: true), monthly: plan("4.99")))
        XCTAssertNil(ProPlanMath.savingsPercent(annual: plan("59.88", annual: true), monthly: plan("4.99")))
        XCTAssertNil(ProPlanMath.savingsPercent(annual: plan("29.99", annual: true, currency: "EUR"), monthly: plan("4.99")))
        XCTAssertNil(ProPlanMath.savingsPercent(annual: plan("29.99", annual: true, currency: nil), monthly: plan("4.99")))
        XCTAssertNil(ProPlanMath.savingsPercent(annual: plan("29.99", annual: true), monthly: plan("0")))
        XCTAssertNil(ProPlanMath.savingsPercent(annual: nil, monthly: plan("4.99")))
    }

    func testMonthlyEquivalentRetainsDecimalPrecisionAndFormatsCurrency() throws {
        let annual = plan("29.99", annual: true)
        let amount = try XCTUnwrap(ProPlanMath.monthlyEquivalent(annual: annual, monthly: plan("4.99")))
        XCTAssertEqual(amount, Decimal(string: "29.99")! / 12)
        XCTAssertEqual(ProPlanMath.money(amount, currency: "USD", locale: Locale(identifier: "en_US")), "$2.50")
        XCTAssertEqual(ProPlanMath.money(0, currency: "JPY", locale: Locale(identifier: "ja_JP")), "¥0")
        XCTAssertNil(ProPlanMath.money(amount, currency: nil))
        XCTAssertNil(ProPlanMath.monthlyEquivalent(annual: annual, monthly: plan("4.99", currency: "EUR")))
        XCTAssertNil(ProPlanMath.monthlyEquivalent(annual: annual, monthly: nil))
    }

    func testDefaultPlanExplicitlyPinsAnnual() {
        let monthly = plan("4.99", trial: 14)
        let annual = plan("29.99", annual: true)
        XCTAssertEqual(ProPlanMath.defaultPlan([annual, monthly])?.id, annual.id)
        XCTAssertEqual(ProPlanMath.defaultPlan([monthly, annual])?.id, annual.id)
        XCTAssertEqual(ProPlanMath.defaultPlan([plan("4.99"), plan("29.99", annual: true, trial: 7)])?.id, annual.id)
        XCTAssertEqual(ProPlanMath.defaultPlan([plan("4.99"), annual])?.id, annual.id)
        XCTAssertEqual(ProPlanMath.defaultPlan([monthly])?.id, monthly.id)
        XCTAssertNil(ProPlanMath.defaultPlan([]))
    }

    func testCardOrderPlacesAnnualFirstThenLifetimeThenMonthly() {
        let monthly = plan("4.99", trial: 14)
        let annual = plan("29.99", annual: true)
        XCTAssertEqual(ProPlanMath.ordered([annual, monthly]).map(\.id), [annual.id, monthly.id])
        XCTAssertEqual(ProPlanMath.ordered([monthly, annual]).map(\.id), [annual.id, monthly.id])
        XCTAssertEqual(ProPlanMath.ordered([plan("4.99"), annual]).map(\.id), [annual.id, monthly.id])
        XCTAssertTrue(ProPlanMath.ordered([]).isEmpty)
    }

    func testLifetimePlanOrderingCadenceAndSavingsExclusion() {
        let monthly = plan("4.99")
        let annual = plan("29.99", annual: true)
        let lifetime = ProPlanDisplay(id: "lifetime", annual: false, lifetime: true, price: Decimal(string: "89.99")!, priceText: "$89.99", currency: "USD", trialDays: 14)
        XCTAssertNil(lifetime.trialDays)
        XCTAssertEqual(lifetime.cadence, "$89.99")
        XCTAssertEqual(lifetime.price, Decimal(string: "89.99")!)
        XCTAssertNil(ProPlanMath.savingsPercent(annual: annual, monthly: lifetime))
        XCTAssertEqual(ProPlanMath.ordered([monthly, lifetime, annual]).map(\.id), ["annual", "lifetime", "monthly"])
        let trialMonthly = plan("4.99", trial: 14)
        XCTAssertEqual(ProPlanMath.ordered([lifetime, annual, trialMonthly]).map(\.id), ["annual", "lifetime", "monthly"])
    }

    func testStoreActionsAllowUnauthenticatedRestoreButRequireAccountForPurchase() {
        XCTAssertEqual(ProPlanMath.storeAction(verifiedAccount: false), .signIn)
        XCTAssertEqual(ProPlanMath.storeAction(verifiedAccount: false, restoring: true), .restore)
        XCTAssertEqual(ProPlanMath.storeAction(verifiedAccount: true), .purchase)
        XCTAssertEqual(ProPlanMath.storeAction(verifiedAccount: true, restoring: true), .restore)
    }

    func testStorePeriodsAndTimelineHandleShortTrials() {
        XCTAssertEqual(ProPlanMath.days(.init(value: 14, unit: .day)), 14)
        XCTAssertEqual(ProPlanMath.days(.init(value: 2, unit: .week)), 14)
        XCTAssertEqual(ProPlanMath.days(.init(value: 1, unit: .week)), 7)
        XCTAssertEqual(ProPlanMath.days(.init(value: 1, unit: .month), count: 2), 60)
        XCTAssertNil(ProPlanMath.days(.init(value: 1, unit: .day), count: 0))
        XCTAssertNil(ProPlanMath.days(.init(value: Int.max, unit: .week)))
        XCTAssertEqual(ProPlanMath.timelineDays(14), [0, 13, 14])
        XCTAssertEqual(ProPlanMath.timelineDays(3), [0, 2, 3])
        XCTAssertEqual(ProPlanMath.timelineDays(1), [0, 1])
        XCTAssertEqual(ProPlanMath.timelineDays(0), [])
    }

    func testReminderIsExactly24HoursBeforeConfirmedExpiry() {
        let now = Date(timeIntervalSince1970: 1000)
        let end = now.addingTimeInterval(14 * 86_400)
        XCTAssertEqual(ProPlanMath.reminderDate(trialEndsAt: end, now: now), now.addingTimeInterval(13 * 86_400))
        XCTAssertNil(ProPlanMath.reminderDate(trialEndsAt: now.addingTimeInterval(86_400), now: now))
        XCTAssertNil(ProPlanMath.reminderDate(trialEndsAt: now.addingTimeInterval(86_399), now: now))
        XCTAssertNil(ProPlanMath.reminderDate(trialEndsAt: now, now: now))
    }

    func testProAccessGateGatesFocusActionsButNeverGatesActiveSessionRestore() {
        XCTAssertFalse(ProAccessGate.canActivateRule(hasProAccess: false))
        XCTAssertTrue(ProAccessGate.canActivateRule(hasProAccess: true))

        XCTAssertFalse(ProAccessGate.canStartFocus(hasProAccess: false))
        XCTAssertTrue(ProAccessGate.canStartFocus(hasProAccess: true))

        XCTAssertFalse(ProAccessGate.canQuickFocus(hasProAccess: false))
        XCTAssertTrue(ProAccessGate.canQuickFocus(hasProAccess: true))

        // Safety invariant: active session restore must never depend on Pro access.
        XCTAssertFalse(ProAccessGate.canRestoreActiveSession(hasActiveSession: false))
        XCTAssertTrue(ProAccessGate.canRestoreActiveSession(hasActiveSession: true))
        XCTAssertFalse(HardPaywallPolicy.showsPaywallRestoreAccess(hasActiveSession: false))
        XCTAssertTrue(HardPaywallPolicy.showsPaywallRestoreAccess(hasActiveSession: true))

        // Day 15+ Free Forever floor: 1 Flexible Anywhere rule & 25m single Flexible quick focus stay free.
        XCTAssertTrue(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .flexible, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 1, isAlreadyEnabled: false, lockMode: .flexible, placeMode: .anywhere))
        XCTAssertTrue(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 1, isAlreadyEnabled: true, lockMode: .flexible, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .deepLock, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .cooldown, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .flexible, placeMode: .gps))
        XCTAssertTrue(ProAccessGate.canEnableRule(hasFullAccess: true, enabledCount: 5, isAlreadyEnabled: false, lockMode: .deepLock, placeMode: .gps))

        XCTAssertTrue(ProAccessGate.canStartRuleFocus(hasFullAccess: false, lockMode: .flexible, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canStartRuleFocus(hasFullAccess: false, lockMode: .deepLock, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canStartRuleFocus(hasFullAccess: false, lockMode: .cooldown, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canStartRuleFocus(hasFullAccess: false, lockMode: .flexible, placeMode: .gps))

        XCTAssertTrue(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: false, minutes: 25, lockMode: .flexible))
        XCTAssertFalse(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: false, minutes: 50, lockMode: .flexible))
        XCTAssertFalse(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: false, minutes: 15, lockMode: .flexible))
        XCTAssertFalse(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: false, minutes: 90, lockMode: .flexible))
        XCTAssertFalse(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: true, minutes: 25, lockMode: .flexible))
        XCTAssertFalse(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: false, minutes: 25, lockMode: .deepLock))
        XCTAssertFalse(ProAccessGate.canStartQuickFocus(hasFullAccess: false, isInterval: false, minutes: 25, lockMode: .cooldown))
        XCTAssertTrue(ProAccessGate.canStartQuickFocus(hasFullAccess: true, isInterval: true, minutes: 50, lockMode: .deepLock))

        XCTAssertFalse(ProAccessGate.canWriteJournal(hasFullAccess: false))
        XCTAssertTrue(ProAccessGate.canWriteJournal(hasFullAccess: true))
        XCTAssertFalse(ProAccessGate.canUsePlaceMode(hasFullAccess: false))
        XCTAssertTrue(ProAccessGate.canUsePlaceMode(hasFullAccess: true))
        XCTAssertTrue(ProAccessGate.canUseLockMode(.flexible, hasFullAccess: false))
        XCTAssertFalse(ProAccessGate.canUseLockMode(.cooldown, hasFullAccess: false))
        XCTAssertFalse(ProAccessGate.canUseLockMode(.deepLock, hasFullAccess: false))
    }

    func testHardPaywallFlowBlocksNonProAndRoutesUnlockedUsers() {
        // Fresh user without Pro starts on Welcome, then enters Paywall on Get started.
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, shouldShowWelcome: true, welcomeDismissed: false),
            .welcome
        )
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, shouldShowWelcome: true, welcomeDismissed: true),
            .paywall
        )

        // Existing user without Pro is covered immediately by Paywall.
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, shouldShowWelcome: false, welcomeDismissed: false),
            .paywall
        )

        // Pro access unlocks the app unless holding the purchase confirmation or previewing the paywall.
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: true, shouldShowWelcome: true, welcomeDismissed: false),
            .unlocked
        )
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: true, shouldShowWelcome: false, welcomeDismissed: true, holdingPaywallDone: true),
            .paywall
        )
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: true, shouldShowWelcome: false, welcomeDismissed: false, previewPaywall: true),
            .paywall
        )

        // Post-unlock routing: fresh users enter setup (permission -> targets), existing users enter Home.
        XCTAssertEqual(
            HardPaywallPolicy.postUnlockStep(onboardingCompleted: false, hasRules: false, storageError: false, screenTimeAuthorized: false),
            .permission
        )
        XCTAssertEqual(
            HardPaywallPolicy.postUnlockStep(onboardingCompleted: false, hasRules: false, storageError: false, screenTimeAuthorized: true),
            .targets
        )
        XCTAssertNil(
            HardPaywallPolicy.postUnlockStep(onboardingCompleted: true, hasRules: false, storageError: false, screenTimeAuthorized: false)
        )
        XCTAssertNil(
            HardPaywallPolicy.postUnlockStep(onboardingCompleted: false, hasRules: true, storageError: false, screenTimeAuthorized: false)
        )
        XCTAssertNil(
            HardPaywallPolicy.postUnlockStep(onboardingCompleted: false, hasRules: false, storageError: true, screenTimeAuthorized: false)
        )
    }

    func testPaywallLegalNoticeCombinesParagraphsVerbatimIntoSingleBlock() {
        let storage = "Stored only on this iPhone, excluded from backup."
        let legal = "Cancel anytime in your App Store subscriptions. Renews automatically until cancelled."
        let combined = ProPlansLegalNotice.combined(storage: storage, intro: nil, legal: legal)
        XCTAssertEqual(combined, "\(storage) \(legal)")
        XCTAssertFalse(combined.contains("\n"))

        let withIntro = ProPlansLegalNotice.combined(storage: storage, intro: "Intro offer.", legal: legal)
        XCTAssertEqual(withIntro, "\(storage) Intro offer. \(legal)")
    }

    func testReviewPromptPolicyTriggersOnSecondMomentThenRespectsCooldownAndDelta() {
        let suiteName = "com.exchip.roomdns.review-test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let day0 = Date(timeIntervalSince1970: 1_700_000_000)
        // First completed moment does not prompt yet.
        XCTAssertFalse(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0))
        // Second positive moment triggers the first OS review prompt.
        XCTAssertTrue(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0.addingTimeInterval(600)))
        // Within cooldown: never prompts even after several more moments.
        XCTAssertFalse(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0.addingTimeInterval(86_400)))
        XCTAssertFalse(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0.addingTimeInterval(2 * 86_400)))
        // After 60-day cooldown, 3rd new moment since last prompt triggers again.
        let day61 = day0.addingTimeInterval(61 * 86_400)
        XCTAssertTrue(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day61))
        // Immediately after repeat prompt, requires both cooldown and delta again.
        XCTAssertFalse(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day61.addingTimeInterval(65 * 86_400)))
    }

    func testStarterAccessGrantsFourteenDaysThenExpiresCleanly() {
        let day0 = Date(timeIntervalSince1970: 1_700_000_000)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(firstLaunchAt: day0, now: day0), 14)
        XCTAssertTrue(StarterAccessPolicy.isActive(firstLaunchAt: day0, now: day0))
        XCTAssertFalse(StarterAccessPolicy.showsExpiryReminderBanner(hasProAccess: false, remainingDays: 14))

        let day11 = day0.addingTimeInterval(11 * 86_400 + 60)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(firstLaunchAt: day0, now: day11), 3)
        XCTAssertTrue(StarterAccessPolicy.showsExpiryReminderBanner(hasProAccess: false, remainingDays: 3))
        XCTAssertFalse(StarterAccessPolicy.showsExpiryReminderBanner(hasProAccess: true, remainingDays: 3))

        let day14 = day0.addingTimeInterval(14 * 86_400)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(firstLaunchAt: day0, now: day14), 0)
        XCTAssertFalse(StarterAccessPolicy.isActive(firstLaunchAt: day0, now: day14))
        XCTAssertFalse(StarterAccessPolicy.showsExpiryReminderBanner(hasProAccess: false, remainingDays: 0))

        // Clock skew backward cannot extend remaining days past the highest observed timestamp.
        XCTAssertEqual(StarterAccessPolicy.remainingDays(firstLaunchAt: day0, now: day0.addingTimeInterval(-3600)), 14)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(firstLaunchAt: day0, now: day0, maxObservedAt: day11), 3)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(firstLaunchAt: day0, now: day0, maxObservedAt: day14), 0)
        XCTAssertFalse(StarterAccessPolicy.isActive(firstLaunchAt: day0, now: day0, maxObservedAt: day14))

        // Transition delay wakes at the next day step and stops once expired.
        let suiteName = "com.exchip.roomdns.starter-delay-test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        _ = StarterAccessPolicy.ensureStarted(defaults: defaults, now: day0)
        XCTAssertEqual(try XCTUnwrap(StarterAccessPolicy.nextTransitionDelay(defaults: defaults, now: day0)), 86_401, accuracy: 0.01)
        XCTAssertEqual(try XCTUnwrap(StarterAccessPolicy.nextTransitionDelay(defaults: defaults, now: day0.addingTimeInterval(13 * 86_400 + 86_300))), 101, accuracy: 0.01)
        XCTAssertNil(StarterAccessPolicy.nextTransitionDelay(defaults: defaults, now: day14))

        // Rolling device clock backwards after advancing keeps remaining days monotonic.
        let clockSuite = "com.exchip.roomdns.starter-clock-test.\(UUID().uuidString)"
        let clockDefaults = UserDefaults(suiteName: clockSuite)!
        defer { clockDefaults.removePersistentDomain(forName: clockSuite) }
        _ = StarterAccessPolicy.ensureStarted(defaults: clockDefaults, now: day0)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(defaults: clockDefaults, now: day11), 3)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(defaults: clockDefaults, now: day0), 3)
        // Earlier remote Firestore anchor tightens local start date monotonically.
        let earlier = day0.addingTimeInterval(-10 * 86_400)
        XCTAssertEqual(StarterAccessPolicy.mergeAnchorDate(local: day0, remote: earlier, defaults: clockDefaults), earlier)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(defaults: clockDefaults, now: day11), 0)
    }

    func testHardPaywallPolicyUnlocksDuringActiveStarterThenGatesAfterExpiry() {
        // Fresh user with active 14-day starter still sees Welcome first, then unlocks directly on Get started.
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, starterAccessActive: true, shouldShowWelcome: true, welcomeDismissed: false),
            .welcome
        )
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, starterAccessActive: true, shouldShowWelcome: true, welcomeDismissed: true),
            .unlocked
        )
        // Returning user with active starter lands unlocked.
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, starterAccessActive: true, shouldShowWelcome: false, welcomeDismissed: false),
            .unlocked
        )
        // Expired starter without Pro shows Paywall once, then unlocks into Free Forever floor once dismissed.
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(hasProAccess: false, starterAccessActive: false, shouldShowWelcome: false, welcomeDismissed: false),
            .paywall
        )
        XCTAssertEqual(
            HardPaywallPolicy.rootGate(
                hasProAccess: false,
                starterAccessActive: false,
                shouldShowWelcome: false,
                welcomeDismissed: false,
                expiredPaywallDismissed: true
            ),
            .unlocked
        )
    }

    func testStarterAccessCustomDefaultsStaysIsolated() {
        let suiteA = "com.exchip.roomdns.starter-iso-a.\(UUID().uuidString)"
        let suiteB = "com.exchip.roomdns.starter-iso-b.\(UUID().uuidString)"
        let defaultsA = UserDefaults(suiteName: suiteA)!
        let defaultsB = UserDefaults(suiteName: suiteB)!
        defer {
            defaultsA.removePersistentDomain(forName: suiteA)
            defaultsB.removePersistentDomain(forName: suiteB)
        }
        let day0 = Date(timeIntervalSince1970: 1_700_000_000)
        let day20 = day0.addingTimeInterval(20 * 86_400)
        XCTAssertEqual(StarterAccessPolicy.ensureStarted(defaults: defaultsA, now: day0), day0)
        XCTAssertEqual(StarterAccessPolicy.ensureStarted(defaults: defaultsB, now: day20), day20)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(defaults: defaultsA, now: day20), 0)
        XCTAssertEqual(StarterAccessPolicy.remainingDays(defaults: defaultsB, now: day20), 14)
    }

    func testFeedbackValidationTrimsAndBoundsInputs() {
        XCTAssertNil(FeedbackValidation.sanitize(message: "  ", contact: ""))
        XCTAssertNil(FeedbackValidation.sanitize(message: "hi", contact: ""))
        XCTAssertNil(FeedbackValidation.sanitize(message: String(repeating: "a", count: 2001), contact: ""))
        XCTAssertNil(FeedbackValidation.sanitize(message: "Valid bug report", contact: String(repeating: "x", count: 255)))

        let ok = FeedbackValidation.sanitize(message: "  Rule timer works great  ", contact: "  ")
        XCTAssertEqual(ok?.message, "Rule timer works great")
        XCTAssertNil(ok?.contact)

        let withContact = FeedbackValidation.sanitize(message: "Location alert delayed", contact: " test@example.com ")
        XCTAssertEqual(withContact?.contact, "test@example.com")

        // Multi-scalar emoji boundary matches Firestore's Unicode scalar size limit.
        let overScalarLimit = String(repeating: "👨‍👩‍👧‍👦", count: 400) // 400 graphemes, 2800 scalars
        XCTAssertNil(FeedbackValidation.sanitize(message: overScalarLimit, contact: ""))
    }

    func testReviewPromptDeferredMarkDoesNotBurnCooldownUntilShown() {
        let suiteName = "com.exchip.roomdns.review-defer-test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let day0 = Date(timeIntervalSince1970: 1_700_000_000)
        XCTAssertFalse(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0, markPrompted: false))
        // Second moment qualifies, but prompt is suppressed before showing -> cooldown must not burn.
        XCTAssertTrue(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0.addingTimeInterval(60), markPrompted: false))
        // Third moment still qualifies immediately because prompt was not marked shown yet.
        XCTAssertTrue(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0.addingTimeInterval(120), markPrompted: false))
        // Once shown and marked, cooldown activates.
        ReviewPromptPolicy.markPrompted(defaults: defaults, now: day0.addingTimeInterval(120))
        XCTAssertFalse(ReviewPromptPolicy.recordPositiveMoment(defaults: defaults, now: day0.addingTimeInterval(180), markPrompted: false))
    }
}
