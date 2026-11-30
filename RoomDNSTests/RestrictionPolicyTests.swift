import Darwin
import CoreLocation
import XCTest
import UIKit
import SwiftUI
import RevenueCat
@testable import RoomDNS

final class RestrictionPolicyTests: XCTestCase {
    @MainActor
    func testNookAssetsAndStateMapping() throws {
        XCTAssertEqual(OffzoneNookExpression.allCases.count, 8)
        XCTAssertEqual(OffzoneNookFullBody.allCases.count, 4)
        for expression in OffzoneNookExpression.allCases {
            XCTAssertNotNil(UIImage(named: expression.assetName), expression.assetName)
        }
        for expression in OffzoneNookFullBody.allCases {
            XCTAssertNotNil(UIImage(named: expression.assetName), expression.assetName)
        }
        let mapping: [(RoomSpiritState, OffzoneNookExpression)] = [
            (.welcome, .welcome), (.idle, .ready), (.attentive, .ready),
            (.guiding, .welcome), (.working, .reflection), (.confirmed, .ready),
            (.focused, .focused), (.needsAction, .needsAction), (.failed, .failed),
            (.celebrating, .ready), (.recovered, .recovered), (.returning, .welcome),
            (.finished, .finished)
        ]
        XCTAssertEqual(mapping.count, 13)
        for (state, portrait) in mapping {
            XCTAssertEqual(OffzoneNookExpression.expression(for: state), portrait)
        }
        XCTAssertEqual(OffzoneNookFullBody.expression(for: .welcome), .welcome)
        XCTAssertNil(OffzoneNookFullBody.expression(for: .failed))
        XCTAssertEqual(RoomSpiritMotion.sample(at: 0.7).breath, 1, accuracy: 0.001)
        XCTAssertEqual(RoomSpiritReaction.sample(state: .welcome, elapsed: 0.9), .init())
    }

    @MainActor
    func testBundledFacesAndReadableSizes() {
        let expected = Font.suitFace(forLanguage: Bundle.main.preferredLocalizations.first)
        for weight: Font.Weight in [.ultraLight, .thin, .light, .regular, .medium, .semibold, .bold, .heavy, .black] {
            XCTAssertEqual(Font.suitFace(weight), expected)
        }
        let jua = UIFont(name: "Jua-Regular", size: 16)
        XCTAssertNotNil(jua)
        XCTAssertTrue(jua?.familyName.contains("Jua") == true)
        let fredoka = UIFont(name: "Fredoka-SemiBold", size: 16)
        XCTAssertNotNil(fredoka)
        XCTAssertTrue(fredoka?.familyName.contains("Fredoka") == true)
        for lang in ["de", "de-DE", "es", "fr", "it", "pt", "pt-BR"] {
            XCTAssertEqual(Font.suitFace(forLanguage: lang), "Fredoka-SemiBold", lang)
        }
        for lang in ["en", "en-US", "ko", "ko-KR", "ja", "zh-Hans", "zh-Hant", nil] {
            XCTAssertEqual(Font.suitFace(forLanguage: lang), "Jua-Regular", lang ?? "nil")
        }
        for style: Font.TextStyle in [.caption2, .caption, .footnote, .subheadline, .body, .headline, .title, .largeTitle] {
            XCTAssertGreaterThanOrEqual(Font.suitSize(style), 14)
        }
    }

    func testOnboardingMigrationAndSuggestedTimes() {
        XCTAssertTrue(OnboardingProfile.shouldShowWelcome(hasRules: false, storageError: false, completed: false))
        XCTAssertFalse(OnboardingProfile.shouldShowWelcome(hasRules: true, storageError: false, completed: false))
        XCTAssertFalse(OnboardingProfile.shouldShowWelcome(hasRules: false, storageError: false, completed: true))
        XCTAssertFalse(OnboardingProfile.shouldShowWelcome(hasRules: false, storageError: true, completed: false))
        XCTAssertEqual(FocusGoal.rest.suggestedWindow, .evening)
        XCTAssertEqual(FocusGoal.work.suggestedWindow, .morning)
        XCTAssertNil(FocusGoal(rawValue: "invalid"))
        for window in FocusWindow.allCases {
            XCTAssertEqual(RestrictionPolicy.intervalMinutes(start: window.startMinutes, end: window.endMinutes), 60)
            XCTAssertEqual(Calendar.current.component(.hour, from: window.date(minutes: window.startMinutes)), window.startMinutes / 60)
        }
        XCTAssertFalse(BillingTerms.duration(SubscriptionPeriod(value: 1, unit: .week)).isEmpty)
        XCTAssertNotEqual(BillingTerms.duration(SubscriptionPeriod(value: 1, unit: .month)),
                          BillingTerms.duration(SubscriptionPeriod(value: 1, unit: .month), count: 3))
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let start = calendar.date(from: DateComponents(year: 2026, month: 1, day: 31))!
        let end = BillingTerms.endDate(SubscriptionPeriod(value: 1, unit: .month), starting: start, calendar: calendar)!
        XCTAssertEqual(calendar.component(.month, from: end), 2)
        XCTAssertEqual(calendar.component(.day, from: end), 28)
    }

    func testOnboardingDraftWindowChoices() {
        XCTAssertEqual(FocusWindow.allCases.count, 3)
        let custom = OnboardingProfile.draftMinutes(windowRaw: "custom", goal: .work, customStartMinutes: 23 * 60 + 45)
        XCTAssertEqual(custom.start, 23 * 60 + 45)
        XCTAssertEqual(custom.end, 45)

        let unsureWork = OnboardingProfile.draftMinutes(windowRaw: "unsure", goal: .work, customStartMinutes: 0)
        XCTAssertEqual(unsureWork.start, FocusWindow.morning.startMinutes)
        XCTAssertEqual(unsureWork.end, FocusWindow.morning.endMinutes)

        let unsureRest = OnboardingProfile.draftMinutes(windowRaw: "unsure", goal: .rest, customStartMinutes: 0)
        XCTAssertEqual(unsureRest.start, FocusWindow.evening.startMinutes)
        XCTAssertEqual(unsureRest.end, FocusWindow.evening.endMinutes)
    }

    private var originalDefaults: [String: Any] = [:]
    private var originalRuntime: Data?

    override func setUpWithError() throws {
        originalDefaults = SharedState.defaults.persistentDomain(forName: SharedState.appGroupIdentifier) ?? [:]
        if let url = SharedState.runtimeURL { originalRuntime = try? Data(contentsOf: url) }
        SharedState.defaults.removePersistentDomain(forName: SharedState.appGroupIdentifier)
        if let url = SharedState.runtimeURL, FileManager.default.fileExists(atPath: url.path) {
            try FileManager.default.removeItem(at: url)
        }
    }

    override func tearDownWithError() throws {
        SharedState.clearRestrictions()
        SharedState.defaults.setPersistentDomain(originalDefaults, forName: SharedState.appGroupIdentifier)
        if let url = SharedState.runtimeURL {
            if let originalRuntime { try originalRuntime.write(to: url, options: .atomic) }
            else if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
        }
    }

    @MainActor
    func testStartRequestDoesNotRequirePreviousLocationButRetainsSafetyGates() {
        var state = RuntimeState(rule: sampleRule(), enabled: true)
        func eligible(checking: Bool = false, focused: Bool = false, authorized: Bool = true,
                      attention: Bool = false, scheduled: Bool = true) -> Bool {
            AppModel.canRequestPlaceFocus(state: state, isChecking: checking, isFocused: focused,
                screenTimeAuthorized: authorized, monitoringNeedsAttention: attention, scheduleActive: scheduled)
        }
        XCTAssertNil(state.placeObservedAt)
        XCTAssertFalse(state.insidePlace)
        XCTAssertTrue(eligible()) // Request is allowed; fresh validation still happens before blocking.
        XCTAssertFalse(eligible(checking: true))
        XCTAssertFalse(eligible(focused: true))
        XCTAssertFalse(eligible(authorized: false))
        XCTAssertFalse(eligible(attention: true))
        XCTAssertFalse(eligible(scheduled: false))
        state.recoveryPaused = true
        XCTAssertFalse(eligible())
        state.recoveryPaused = false
        state.enabled = false
        XCTAssertFalse(eligible())
        state.enabled = true
        state.rule = sampleRule(mode: .nfc)
        XCTAssertFalse(eligible())
        state.rule = nil
        XCTAssertFalse(eligible())
    }

    func testWeekdaysBelongToTheStartDayAndOldRulesRunDaily() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Seoul"))
        func at(_ day: Int, _ hour: Int) throws -> Date {
            try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 9, day: day, hour: hour)))
        }
        let friday = try at(25, 23)
        XCTAssertEqual(calendar.component(.weekday, from: friday), 6)
        var night = sampleRule()
        night.startMinutes = 22 * 60
        night.endMinutes = 2 * 60
        night.days = RestrictionPolicy.dayBit(weekday: 6)
        XCTAssertTrue(RestrictionPolicy.isScheduleActive(at: friday, rule: night, calendar: calendar))
        XCTAssertTrue(RestrictionPolicy.isScheduleActive(at: try at(26, 1), rule: night, calendar: calendar))
        XCTAssertFalse(RestrictionPolicy.isScheduleActive(at: try at(26, 23), rule: night, calendar: calendar))
        XCTAssertFalse(RestrictionPolicy.isScheduleActive(at: try at(25, 1), rule: night, calendar: calendar))
        XCTAssertNil(RestrictionPolicy.scheduleOccurrenceStart(at: try at(26, 23), startMinutes: night.startMinutes,
                                                               endMinutes: night.endMinutes, days: night.activeDays,
                                                               calendar: calendar))
        XCTAssertEqual(RestrictionPolicy.nextScheduleStart(after: friday, rule: night, calendar: calendar),
                       try at(25, 22).addingTimeInterval(7 * 86_400))
        XCTAssertEqual(RestrictionPolicy.nextScheduleStart(after: try at(25, 9), rule: night, calendar: calendar),
                       try at(25, 22))

        var weekdays = sampleRule()
        weekdays.startMinutes = 9 * 60
        weekdays.endMinutes = 17 * 60
        weekdays.days = RestrictionPolicy.weekdays
        XCTAssertTrue(RestrictionPolicy.isScheduleActive(at: try at(25, 10), rule: weekdays, calendar: calendar))
        XCTAssertFalse(RestrictionPolicy.isScheduleActive(at: try at(26, 10), rule: weekdays, calendar: calendar))
        XCTAssertEqual(RestrictionPolicy.nextScheduleStart(after: try at(25, 18), rule: weekdays, calendar: calendar),
                       try at(28, 9))

        // Rules saved before weekdays existed decode without the key and keep running daily.
        var old = sampleRule()
        old.days = nil
        let data = try JSONEncoder().encode(old)
        XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("\"days\""))
        let decoded = try JSONDecoder().decode(FocusRule.self, from: data)
        XCTAssertEqual(decoded.activeDays, RestrictionPolicy.everyDay)
        XCTAssertTrue((25...31).allSatisfy { day in
            (try? at(day, 12)).map { RestrictionPolicy.isScheduleActive(at: $0, rule: decoded, calendar: calendar) } ?? false
        })
    }

    private func sampleRule(mode: PlaceMode = .gps) -> FocusRule {
        FocusRule(id: UUID(), name: "Evening", selection: .init(), targetCount: 1,
                  startMinutes: 0, endMinutes: 1439, placeMode: mode,
                  hasPlace: mode == .gps, placeLatitude: 37.5, placeLongitude: 127,
                  nfcConfigured: mode == .nfc)
    }

#if targetEnvironment(simulator)
    @MainActor
    func testQuickFocusIsTimedExclusiveAndFreeToEnd() async throws {
        let model = AppModel()
        let granted = await model.requestScreenTimeAuthorization()
        XCTAssertTrue(granted)
        XCTAssertFalse(model.startQuickFocus(minutes: 25)) // Nothing selected.
        model.requestQuickSelection()
        XCTAssertFalse(model.startQuickFocus(minutes: 1)) // Below the OS schedule minimum.
        XCTAssertTrue(model.startQuickFocus(minutes: 15))
        let end = try XCTUnwrap(model.quickEndsAt)
        XCTAssertEqual(end.timeIntervalSinceNow, 15 * 60, accuracy: 5)
        XCTAssertFalse(model.startQuickFocus(minutes: 25)) // One session at a time.
        XCTAssertFalse(model.canStartPlaceFocus)
        model.endQuickFocus()
        XCTAssertNil(model.quickEndsAt)
        XCTAssertNil(QuickFocus.endsAt)
        // An expired session is cleared by whoever looks first.
        SharedState.defaults.set(Date.now.addingTimeInterval(-1), forKey: "quickFocus.endsAt")
        model.refresh()
        XCTAssertNil(model.quickEndsAt)
        XCTAssertNil(SharedState.defaults.object(forKey: "quickFocus.endsAt"))
    }

    @MainActor
    func testDeletionProtectionOptInSurvivesEditingWithoutChangingActiveRule() throws {
        let legacy = sampleRule()
        var encoded = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(legacy)) as? [String: Any])
        encoded.removeValue(forKey: "preventAppRemoval")
        let decoded = try JSONDecoder().decode(FocusRule.self, from: JSONSerialization.data(withJSONObject: encoded))
        XCTAssertNil(decoded.preventAppRemoval)
        try SharedState.saveRules([decoded])
        let model = AppModel()
        model.loadRuleForEditing(decoded.id)
        XCTAssertFalse(model.preventAppRemoval)
        XCTAssertTrue(model.activateRule(decoded.id))
        model.preventAppRemoval = true
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        XCTAssertTrue(model.hasUnappliedChanges(decoded.id))
        XCTAssertNotEqual(SharedState.appliedRule?.preventAppRemoval, true)
        XCTAssertTrue(model.activateRule(decoded.id))
        XCTAssertEqual(SharedState.appliedRule?.preventAppRemoval, true)
        model.beginNewRuleDraft()
        XCTAssertFalse(model.preventAppRemoval)
        model.loadRuleForEditing(decoded.id)
        XCTAssertTrue(model.preventAppRemoval)
        model.preventAppRemoval = false
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        XCTAssertEqual(SharedState.appliedRule?.preventAppRemoval, true)
        XCTAssertTrue(model.hasUnappliedChanges(decoded.id))
        XCTAssertTrue(model.activateRule(decoded.id))
        XCTAssertEqual(SharedState.appliedRule?.preventAppRemoval, false)
        model.safetyRelease()
        XCTAssertFalse(SharedState.shouldShield)
        XCTAssertTrue(model.deleteRule(decoded.id))
        XCTAssertNil(SharedState.appliedRule)
    }

    @MainActor
    func testFeedbackShowsErrorsWithoutNormalStatusMessages() {
        let model = AppModel()
        XCTAssertNil(model.errorMessage)
        XCTAssertFalse(model.saveRule(placeMode: .gps))
        XCTAssertEqual(model.errorMessage, model.message)
        model.requestTargetSelection()
        XCTAssertNil(model.errorMessage)
        model.selectPlace(.init(latitude: 37.5, longitude: 127))
        XCTAssertNil(model.errorMessage)
        SharedState.defaults.set("invalid rules", forKey: "rules")
        model.refresh()
        XCTAssertNotNil(model.errorMessage)
    }

    @MainActor
    func testCancelledLocationLookupLeavesNewDraftUntouched() async {
        let model = AppModel()
        model.requestCurrentPlace()
        model.beginNewRuleDraft()
        model.locationManager(CLLocationManager(), didUpdateLocations: [CLLocation(latitude: 37.5, longitude: 127)])
        let message = model.message
        model.locationManager(CLLocationManager(), didFailWithError: CLError(.locationUnknown))
        // Give delegate deliveries their MainActor turn after the draft was replaced.
        await Task.yield()
        XCTAssertFalse(model.draftHasPlace)
        XCTAssertNil(model.draftPlaceCoordinate)
        XCTAssertEqual(model.message, message)
    }

    @MainActor
    func testSaveDoesNotActivateOrOverwriteAppliedRuleAndRecovery() async throws {
        let model = AppModel()
        let granted = await model.requestScreenTimeAuthorization()
        XCTAssertTrue(granted)
        model.requestTargetSelection()
        model.selectPlace(.init(latitude: 37.5665, longitude: 126.9780))
        model.startTime = .now
        model.endTime = .now.addingTimeInterval(30 * 60)
        model.ruleName = "Work"
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        XCTAssertFalse(SharedState.ruleEnabled)
        XCTAssertNil(model.activeRuleID)
        let id = try XCTUnwrap(model.editingRuleID)
        XCTAssertTrue(model.activateRule(id))
        XCTAssertEqual(model.activeRule?.name, "Work")
        let url = try XCTUnwrap(SharedState.runtimeURL)
        let applied = try Data(contentsOf: url)
        model.ruleName = "Rest"
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        XCTAssertEqual(try Data(contentsOf: url), applied)
        XCTAssertEqual(model.activeRule?.name, "Work")
        XCTAssertTrue(model.hasUnappliedChanges(id))
        model.safetyRelease()
        let released = try Data(contentsOf: url)
        model.ruleName = "Personal time"
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        XCTAssertEqual(try Data(contentsOf: url), released)
        XCTAssertTrue(SharedState.safetyReleased)
    }

    @MainActor
    func testTimeOnlyRuleSavesActivatesAndStartsWithoutAPlaceOrLocation() async throws {
        let model = AppModel()
        let granted = await model.requestScreenTimeAuthorization()
        XCTAssertTrue(granted)
        model.requestTargetSelection()
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        model.days = RestrictionPolicy.everyDay
        model.ruleName = "No location"
        XCTAssertFalse(model.draftHasPlace)
        XCTAssertFalse(model.saveRule(placeMode: .gps)) // A place rule still needs its place.
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let id = try XCTUnwrap(model.editingRuleID)
        XCTAssertEqual(model.rules.first { $0.id == id }?.placeMode, .anywhere)
        XCTAssertEqual(model.rules.first { $0.id == id }?.hasPlace, false)
        XCTAssertTrue(model.activateRule(id))
        XCTAssertNil(model.errorMessage)
        XCTAssertTrue(SharedState.ruleEnabled)
        XCTAssertTrue(model.canStartPlaceFocus)
        XCTAssertFalse(model.isFocused) // Armed, not started.
        model.startPlaceFocus()
        XCTAssertNil(model.errorMessage)
        XCTAssertTrue(SharedState.runtime.placeFocusConfirmed(at: .now))
        XCTAssertTrue(model.isFocused)
        model.safetyRelease()
        XCTAssertFalse(model.isFocused)
        XCTAssertTrue(model.deleteRule(id))
    }

    @MainActor
    func testDeletingActiveRuleDoesNotActivateAnotherAfterRestart() async throws {
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.requestTargetSelection()
        model.selectPlace(.init(latitude: 37.5, longitude: 127))
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        let first = try XCTUnwrap(model.editingRuleID)
        XCTAssertTrue(model.activateRule(first))
        model.beginNewRuleDraft()
        model.ruleName = "Second"
        model.selectPlace(.init(latitude: 37.5, longitude: 127))
        XCTAssertTrue(model.saveRule(placeMode: .gps))
        XCTAssertTrue(model.deleteRule(first))
        XCTAssertEqual(model.rules.count, 1)
        XCTAssertNil(SharedState.activeRuleID)
        XCTAssertFalse(SharedState.ruleEnabled)
        let restarted = AppModel()
        XCTAssertEqual(restarted.activeRuleID, nil)
        XCTAssertFalse(SharedState.ruleEnabled)
    }

    @MainActor
    func testAutoArmSavedRuleArmsOnlyWhenNoRuleIsActive() async throws {
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.requestTargetSelection()
        model.ruleName = "First"
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        XCTAssertFalse(SharedState.ruleEnabled)
        XCTAssertTrue(model.autoArmSavedRuleIfNeeded())
        XCTAssertTrue(SharedState.ruleEnabled)
        XCTAssertEqual(model.activeRule?.name, "First")

        // Second rule does not override an already active rule.
        model.beginNewRuleDraft()
        model.ruleName = "Second"
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        XCTAssertFalse(model.autoArmSavedRuleIfNeeded())
        XCTAssertEqual(model.activeRule?.name, "First")
    }
#endif

    func testLegacyMigrationAndExplicitInactiveState() throws {
        let rule = sampleRule()
        SharedState.defaults.set(try JSONEncoder().encode([rule]), forKey: "rules")
        SharedState.defaults.set(try JSONEncoder().encode(rule.selection), forKey: "selection")
        SharedState.defaults.set(true, forKey: "ruleEnabled")
        SharedState.defaults.set(rule.id.uuidString, forKey: "activeRuleID")
        SharedState.defaults.set("nfc", forKey: "placeMode")
        SharedState.defaults.set(0, forKey: "scheduleStart")
        SharedState.defaults.set(1439, forKey: "scheduleEnd")
        XCTAssertEqual(try SharedState.readRuntime().rule?.id, rule.id)
        try SharedState.deactivate()
        XCTAssertNil(try SharedState.readRuntime().rule)
        XCTAssertFalse(SharedState.ruleEnabled)
        XCTAssertTrue(SharedState.defaults.bool(forKey: "ruleEnabled")) // Legacy is preserved, never resurrected.
    }

    func testInvalidLegacyActiveIDDoesNotChooseAnotherRule() throws {
        let rule = sampleRule()
        SharedState.defaults.set(try JSONEncoder().encode([rule]), forKey: "rules")
        SharedState.defaults.set(try JSONEncoder().encode(rule.selection), forKey: "selection")
        SharedState.defaults.set(true, forKey: "ruleEnabled")
        SharedState.defaults.set(UUID().uuidString, forKey: "activeRuleID")
        let state = try SharedState.readRuntime()
        XCTAssertNil(state.rule)
        XCTAssertTrue(state.recoveryPaused)
        XCTAssertEqual(SharedState.rules.count, 1)
    }

    func testCorruptRulesAndUnknownRuntimeAreNotOverwritten() throws {
        SharedState.defaults.set("unexpected storage type", forKey: "rules")
        XCTAssertThrowsError(try SharedState.saveRules([]))
        XCTAssertEqual(SharedState.defaults.string(forKey: "rules"), "unexpected storage type")
        SharedState.defaults.removeObject(forKey: "rules")
        let corrupt = Data("not valid rules".utf8)
        SharedState.defaults.set(corrupt, forKey: "rules")
        XCTAssertThrowsError(try SharedState.saveRules([]))
        XCTAssertEqual(SharedState.defaults.data(forKey: "rules"), corrupt)
        SharedState.defaults.removeObject(forKey: "rules")
        _ = try SharedState.readRuntime()
        let url = try XCTUnwrap(SharedState.runtimeURL)
        var unknown = RuntimeState()
        unknown.schemaVersion = 99
        let original = try JSONEncoder().encode(unknown)
        try original.write(to: url, options: .atomic)
        XCTAssertThrowsError(try SharedState.readRuntime())
        XCTAssertThrowsError(try SharedState.activate(sampleRule()))
        XCTAssertTrue(SharedState.runtime.recoveryPaused)
        XCTAssertEqual(try Data(contentsOf: url), original)
    }

    func testExplicitPlaceStartFreshnessExitRecoveryAndOccurrence() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 9, day: 16, hour: 23)))
        var rule = sampleRule()
        rule.startMinutes = 22 * 60
        rule.endMinutes = 2 * 60
        try SharedState.activate(rule)
        let generation = SharedState.runtime.generation
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar))
        SharedState.setInsidePlace(true, generation: generation, confirmed: true, observedAt: now.addingTimeInterval(-31))
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar))
        SharedState.setInsidePlace(true, generation: generation, confirmed: true, observedAt: now)
        XCTAssertFalse(SharedState.runtime.placeFocusConfirmed(at: now, calendar: calendar)) // Arrival alone.
        try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar)
        XCTAssertTrue(SharedState.runtime.placeFocusConfirmed(at: now, calendar: calendar))
        XCTAssertTrue(SharedState.runtime.placeFocusConfirmed(at: now.addingTimeInterval(2 * 3600), calendar: calendar))
        XCTAssertFalse(SharedState.runtime.placeFocusConfirmed(at: now.addingTimeInterval(24 * 3600), calendar: calendar))
        SharedState.setInsidePlace(false, generation: generation, confirmed: true)
        SharedState.setInsidePlace(true, generation: generation, confirmed: true, observedAt: now)
        XCTAssertFalse(SharedState.runtime.placeFocusConfirmed(at: now, calendar: calendar)) // Reentry needs tap.
        try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar)
        try SharedState.restoreAccess(pause: false, at: now)
        SharedState.setInsidePlace(true, generation: generation, confirmed: true, observedAt: now)
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar))
        XCTAssertFalse(SharedState.insidePlace)
        let resumedGeneration = SharedState.runtime.generation
        SharedState.setInsidePlace(true, generation: resumedGeneration, confirmed: true, observedAt: now)
        try SharedState.startPlaceFocus(generation: resumedGeneration, at: now, calendar: calendar)
        XCTAssertNil(SharedState.safetyReleaseUntil)
        let occurrence = try XCTUnwrap(SharedState.runtime.placeFocusOccurrenceStart)
        let session = RestrictionPolicy.unlockSessionID(generation: resumedGeneration, occurrenceStart: occurrence)
        XCTAssertTrue(try SharedState.restoreAccess(usingUnlockPass: session, at: now, calendar: calendar))
        XCTAssertNil(SharedState.runtime.placeFocusOccurrenceStart)
        XCTAssertFalse(try SharedState.restoreAccess(usingUnlockPass: session, at: now, calendar: calendar))
        try SharedState.restoreAccess(pause: true)
        SharedState.setInsidePlace(true, generation: SharedState.runtime.generation, confirmed: true, observedAt: now)
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: SharedState.runtime.generation, at: now, calendar: calendar))
        try SharedState.activate(rule)
        XCTAssertNil(SharedState.runtime.placeFocusOccurrenceStart)
        XCTAssertFalse(SharedState.insidePlace)
    }

    func testTimeOnlyRuleNeedsNoPlaceOrLocationButStillNeedsAnExplicitStart() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 9, day: 16, hour: 12)))
        func shield(_ mode: PlaceMode, inside: Bool, started: Bool) -> Bool {
            RestrictionPolicy.shouldShield(ruleEnabled: true, hasSelection: true, scheduleActive: true,
                placeMode: mode, insidePlace: inside, placeFocusConfirmed: started, safetyReleased: false)
        }
        XCTAssertTrue(shield(.anywhere, inside: false, started: true))
        XCTAssertFalse(shield(.anywhere, inside: false, started: false)) // Still an explicit Start focus.
        XCTAssertFalse(shield(.gps, inside: false, started: true)) // Place rules are unchanged.
        XCTAssertTrue(shield(.gps, inside: true, started: true))

        let rule = sampleRule(mode: .anywhere)
        XCTAssertFalse(rule.hasPlace)
        try SharedState.activate(rule)
        let generation = SharedState.runtime.generation
        XCTAssertFalse(SharedState.runtime.placeFocusConfirmed(at: now, calendar: calendar))
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: UUID(), at: now, calendar: calendar))
        try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar)
        XCTAssertTrue(SharedState.runtime.placeFocusConfirmed(at: now, calendar: calendar))
        SharedState.reconcileRestrictions(locationAllowed: false) // Location off must not end it.
        XCTAssertNotNil(SharedState.runtime.placeFocusOccurrenceStart)
        try SharedState.restoreAccess(pause: false, at: now)
        XCTAssertNil(SharedState.runtime.placeFocusOccurrenceStart) // Recovery still ends it.
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: generation, at: now, calendar: calendar))
    }

    func testConfirmedOutsidePlacePreservesObservedTimestampForFeedback() throws {
        let rule = sampleRule(mode: .gps)
        try SharedState.activate(rule)
        let generation = SharedState.runtime.generation
        let observed = Date.now
        SharedState.setInsidePlace(false, generation: generation, confirmed: true, observedAt: observed)
        let runtime = try SharedState.readRuntime()
        XCTAssertFalse(runtime.insidePlace)
        XCTAssertEqual(runtime.confirmedInsidePlace, false)
        XCTAssertNotNil(runtime.placeObservedAt)
        XCTAssertNil(runtime.placeFocusOccurrenceStart)
    }

    func testWallClockScheduleOccurrencePreservesLocalHourAcrossDST() throws {
        var ny = Calendar(identifier: .gregorian)
        ny.timeZone = try XCTUnwrap(TimeZone(identifier: "America/New_York"))
        // 2026-03-08 is US spring-forward DST day (23-hour day).
        let springNoon = try XCTUnwrap(ny.date(from: DateComponents(year: 2026, month: 3, day: 8, hour: 12, minute: 0)))
        let occurrence = try XCTUnwrap(RestrictionPolicy.scheduleOccurrenceStart(
            at: springNoon, startMinutes: 9 * 60, endMinutes: 17 * 60, calendar: ny))
        XCTAssertEqual(ny.component(.hour, from: occurrence), 9)
        XCTAssertEqual(ny.component(.minute, from: occurrence), 0)
    }

    func testLegacyNFCSessionIsPreservedButCannotActivate() throws {
        let rule = sampleRule(mode: .nfc)
        try SharedState.saveRules([rule])
        let old = RuntimeState(rule: rule, enabled: true, insidePlace: true, nfcActive: true)
        let url = try XCTUnwrap(SharedState.runtimeURL)
        try JSONEncoder().encode(old).write(to: url, options: .atomic)
        XCTAssertFalse(try SharedState.readRuntime().enabled)
        XCTAssertFalse(SharedState.shouldShield)
        XCTAssertEqual(try SharedState.readRules().first?.id, rule.id)
        XCTAssertThrowsError(try SharedState.activate(rule))
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: old.generation))
    }

    func testLocationUncertaintyAndHysteresis() {
        let now = Date.now
        func presence(_ distance: Double, _ accuracy: Double, _ inside: Bool = false, age: Double = 0) -> Bool? {
            RestrictionPolicy.placePresence(distance: distance, horizontalAccuracy: accuracy,
                sampleDate: now.addingTimeInterval(-age), now: now, wasInside: inside)
        }
        XCTAssertEqual(presence(130, 20), true)
        XCTAssertEqual(presence(140, 20), false)
        XCTAssertEqual(presence(190, 20, true), true)
        XCTAssertEqual(presence(220, 20, true), true)
        XCTAssertEqual(presence(221, 20, true), false)
        XCTAssertNil(presence(0, 101))
        XCTAssertNil(presence(0, -1))
        XCTAssertNil(presence(0, 10, age: 31))
        XCTAssertNil(presence(0, 10, age: -1))
        XCTAssertNil(presence(.nan, 10))
    }

    func testContendedRuntimeLockFailsWithinBoundedTime() throws {
        _ = try SharedState.readRuntime()
        let url = try XCTUnwrap(SharedState.runtimeURL)
        let bytes = try Data(contentsOf: url)
        let path = url.deletingLastPathComponent().appendingPathComponent("runtime.lock").path
        let descriptor = open(path, O_RDWR)
        XCTAssertGreaterThanOrEqual(descriptor, 0)
        defer { flock(descriptor, LOCK_UN); close(descriptor) }
        XCTAssertEqual(flock(descriptor, LOCK_EX | LOCK_NB), 0)
        let start = Date.now
        XCTAssertThrowsError(try SharedState.readRuntime())
        XCTAssertThrowsError(try SharedState.startPlaceFocus(generation: UUID()))
        XCTAssertLessThan(Date.now.timeIntervalSince(start), 0.5)
        XCTAssertEqual(try Data(contentsOf: url), bytes)
    }

    func testRoomSpiritHomeStatePriority() {
        XCTAssertEqual(RoomSpiritState.home(focused: false, needsAction: false), .idle)
        XCTAssertEqual(RoomSpiritState.home(focused: true, needsAction: false), .focused)
        XCTAssertEqual(RoomSpiritState.home(focused: true, needsAction: true), .needsAction)

        XCTAssertEqual(RoomSpiritMotion.sample(at: 0), .still)
        XCTAssertEqual(RoomSpiritMotion.sample(at: 0.7).breath, 1, accuracy: 0.001)
        XCTAssertEqual(RoomSpiritMotion.sample(at: 2.1).breath, -1, accuracy: 0.001)
    }

    func testRoomieResultsNeverOverrideFocusRecoveryOrErrors() {
        XCTAssertEqual(RoomSpiritState.home(focused: true, needsAction: false, reaction: .celebrating), .focused)
        XCTAssertEqual(RoomSpiritState.home(focused: false, needsAction: true, recovered: true, reaction: .confirmed), .needsAction)
        XCTAssertEqual(RoomSpiritState.home(focused: false, needsAction: false, recovered: true, reaction: .returning), .recovered)
        XCTAssertEqual(RoomSpiritState.home(focused: false, needsAction: false, reaction: .celebrating), .celebrating)
        for state in [RoomSpiritState.focused, .needsAction, .recovered, .celebrating, .returning] {
            XCTAssertFalse(state.allowsAmbientMotion)
        }
        XCTAssertTrue(RoomSpiritState.working.allowsAmbientMotion)
        XCTAssertTrue(RoomSpiritState.idle.allowsAmbientMotion)
        XCTAssertLessThan(RoomSpiritReaction.sample(state: .celebrating, elapsed: 0.4).lift, 0)
        for state in [RoomSpiritState.welcome, .guiding, .confirmed, .celebrating, .returning, .finished, .recovered] {
            XCTAssertEqual(RoomSpiritReaction.sample(state: state, elapsed: -1), .init())
            XCTAssertEqual(RoomSpiritReaction.sample(state: state, elapsed: 1), .init())
        }
        XCTAssertEqual(RoomSpiritReaction.sample(state: .focused, elapsed: 0.4), .init())
        XCTAssertEqual(RoomSpiritReaction.sample(state: .needsAction, elapsed: 0.42), .init())
    }

    func testRestrictionPriorityAndOvernightSchedule() throws {
        XCTAssertFalse(RestrictionPolicy.shouldShield(ruleEnabled: true, hasSelection: true,
            scheduleActive: true, placeMode: .gps, insidePlace: true,
            placeFocusConfirmed: false, safetyReleased: false))
        XCTAssertTrue(RestrictionPolicy.shouldShield(
            ruleEnabled: true,
            hasSelection: true,
            scheduleActive: true,
            placeMode: .gps,
            insidePlace: true,
            placeFocusConfirmed: true,
            safetyReleased: false
        ))
        XCTAssertFalse(RestrictionPolicy.shouldShield(
            ruleEnabled: true,
            hasSelection: true,
            scheduleActive: true,
            placeMode: .gps,
            insidePlace: true,
            placeFocusConfirmed: true,
            safetyReleased: true
        ))
        XCTAssertFalse(RestrictionPolicy.shouldShield(
            ruleEnabled: false,
            hasSelection: true,
            scheduleActive: true,
            placeMode: .gps,
            insidePlace: true,
            placeFocusConfirmed: true,
            safetyReleased: false
        ))
        XCTAssertFalse(RestrictionPolicy.shouldShield(
            ruleEnabled: true,
            hasSelection: true,
            scheduleActive: true,
            placeMode: .gps,
            insidePlace: false,
            placeFocusConfirmed: true,
            safetyReleased: false
        ))
        XCTAssertFalse(RestrictionPolicy.shouldShield(
            ruleEnabled: true,
            hasSelection: true,
            scheduleActive: true,
            placeMode: .nfc,
            insidePlace: false,
            placeFocusConfirmed: true,
            safetyReleased: false
        ))

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let late = try XCTUnwrap(calendar.date(from: DateComponents(
            calendar: calendar,
            timeZone: calendar.timeZone,
            year: 2026,
            month: 9,
            day: 4,
            hour: 23
        )))
        let early = try XCTUnwrap(calendar.date(from: DateComponents(
            calendar: calendar,
            timeZone: calendar.timeZone,
            year: 2026,
            month: 9,
            day: 5,
            hour: 1
        )))

        XCTAssertTrue(RestrictionPolicy.isScheduleActive(
            at: late,
            startMinutes: 22 * 60,
            endMinutes: 2 * 60,
            calendar: calendar
        ))
        XCTAssertTrue(RestrictionPolicy.isScheduleActive(
            at: early,
            startMinutes: 22 * 60,
            endMinutes: 2 * 60,
            calendar: calendar
        ))
        XCTAssertEqual(RestrictionPolicy.intervalMinutes(start: 23 * 60, end: 15), 75)
        XCTAssertEqual(
            RestrictionPolicy.nextScheduleEnd(after: late, endMinutes: 2 * 60, calendar: calendar),
            calendar.date(from: DateComponents(
                calendar: calendar,
                timeZone: calendar.timeZone,
                year: 2026,
                month: 9,
                day: 5,
                hour: 2
            ))
        )

        let lateStart = try XCTUnwrap(RestrictionPolicy.scheduleOccurrenceStart(
            at: late, startMinutes: 22 * 60, endMinutes: 2 * 60, calendar: calendar))
        let earlyStart = try XCTUnwrap(RestrictionPolicy.scheduleOccurrenceStart(
            at: early, startMinutes: 22 * 60, endMinutes: 2 * 60, calendar: calendar))
        XCTAssertEqual(lateStart, earlyStart)
        let generation = UUID()
        let sessionID = RestrictionPolicy.unlockSessionID(generation: generation, occurrenceStart: lateStart)
        XCTAssertEqual(sessionID.count, 64)
        XCTAssertEqual(sessionID, RestrictionPolicy.unlockSessionID(generation: generation, occurrenceStart: earlyStart))
        XCTAssertNotEqual(sessionID, RestrictionPolicy.unlockSessionID(generation: UUID(), occurrenceStart: earlyStart))
    }

    func testHomeViewPolicyHidesCardSuggestedRowActionAndKeepsSingleRestorePath() {
        let first = UUID()
        let second = UUID()
        let suggested = HomeViewPolicy.cardSuggestedRuleID(
            screenTimeAuthorized: true, rulesEmpty: false,
            ruleEnabled: false, safetyReleased: false, suggestedRuleID: first
        )
        XCTAssertEqual(suggested, first)
        // Row already suggested by the top card hides its Activate/Apply button; other rows keep theirs.
        XCTAssertFalse(HomeViewPolicy.showsRowActivateAction(
            ruleID: first, isActive: false, hasUnappliedChanges: false, canResume: false, cardSuggestedRuleID: suggested
        ))
        XCTAssertTrue(HomeViewPolicy.showsRowActivateAction(
            ruleID: second, isActive: false, hasUnappliedChanges: false, canResume: false, cardSuggestedRuleID: suggested
        ))

        // After recovery, top card suggests the active rule; row Resume button is hidden while other rows keep Activate.
        let recoveredSuggested = HomeViewPolicy.cardSuggestedRuleID(
            screenTimeAuthorized: true, rulesEmpty: false,
            ruleEnabled: true, safetyReleased: true, suggestedRuleID: first
        )
        XCTAssertEqual(recoveredSuggested, first)
        XCTAssertFalse(HomeViewPolicy.showsRowActivateAction(
            ruleID: first, isActive: true, hasUnappliedChanges: false, canResume: true, cardSuggestedRuleID: recoveredSuggested
        ))
        XCTAssertTrue(HomeViewPolicy.showsRowActivateAction(
            ruleID: second, isActive: false, hasUnappliedChanges: false, canResume: false, cardSuggestedRuleID: recoveredSuggested
        ))

        // When rule is active and not safety-released, top card does not suggest Activate, so Apply changes stays on row.
        let activeCardSuggested = HomeViewPolicy.cardSuggestedRuleID(
            screenTimeAuthorized: true, rulesEmpty: false,
            ruleEnabled: true, safetyReleased: false, suggestedRuleID: first
        )
        XCTAssertNil(activeCardSuggested)
        XCTAssertTrue(HomeViewPolicy.showsRowActivateAction(
            ruleID: first, isActive: true, hasUnappliedChanges: true, canResume: false, cardSuggestedRuleID: activeCardSuggested
        ))

        // Restore access: on Home during Quick focus, card owns the single Restore button (top bar hidden).
        XCTAssertFalse(HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: true, hasActiveSession: true, quickFocusActive: true, ruleFocused: false, shouldShield: false
        ))
        // Away from Home during Quick focus, top bar restores access so at least one recovery path remains.
        XCTAssertTrue(HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: false, hasActiveSession: true, quickFocusActive: true, ruleFocused: false, shouldShield: false
        ))
        // During rule focus on Home (no Quick focus card), top bar shows Restore access.
        XCTAssertTrue(HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: true, hasActiveSession: true, quickFocusActive: false, ruleFocused: true, shouldShield: true
        ))
        // No active session: no top bar Restore access.
        XCTAssertFalse(HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: true, hasActiveSession: false, quickFocusActive: false, ruleFocused: false, shouldShield: false
        ))
    }

    func testSetupFlowPolicyKeepsStepCountConsistentPerFlow() {
        // 3-step flow (permission -> targets -> schedule) keeps total == 3 throughout.
        XCTAssertEqual(SetupFlowPolicy.progress(step: .permission, includesPermission: true, permissionOnly: false)?.current, 1)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .permission, includesPermission: true, permissionOnly: false)?.total, 3)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .targets, includesPermission: true, permissionOnly: false)?.current, 2)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .targets, includesPermission: true, permissionOnly: false)?.total, 3)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .schedule, includesPermission: true, permissionOnly: false)?.current, 3)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .schedule, includesPermission: true, permissionOnly: false)?.total, 3)

        // 2-step flow (targets -> schedule) keeps total == 2 throughout.
        XCTAssertEqual(SetupFlowPolicy.progress(step: .targets, includesPermission: false, permissionOnly: false)?.current, 1)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .targets, includesPermission: false, permissionOnly: false)?.total, 2)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .schedule, includesPermission: false, permissionOnly: false)?.current, 2)
        XCTAssertEqual(SetupFlowPolicy.progress(step: .schedule, includesPermission: false, permissionOnly: false)?.total, 2)

        // Standalone Screen Time check from Home hides progress.
        XCTAssertNil(SetupFlowPolicy.progress(step: .permission, includesPermission: false, permissionOnly: true))

        // First step of initial post-subscription setup hides Back; later steps and Home flows keep Back.
        XCTAssertFalse(SetupFlowPolicy.showsBackButton(step: .permission, includesPermission: true, canReturnHome: false))
        XCTAssertTrue(SetupFlowPolicy.showsBackButton(step: .targets, includesPermission: true, canReturnHome: false))
        XCTAssertTrue(SetupFlowPolicy.showsBackButton(step: .schedule, includesPermission: true, canReturnHome: false))
        XCTAssertFalse(SetupFlowPolicy.showsBackButton(step: .targets, includesPermission: false, canReturnHome: false))
        XCTAssertTrue(SetupFlowPolicy.showsBackButton(step: .permission, includesPermission: true, canReturnHome: true))
        XCTAssertTrue(SetupFlowPolicy.showsBackButton(step: .targets, includesPermission: false, canReturnHome: true))
    }

#if targetEnvironment(simulator)
    @MainActor
    func testSafetyReleaseAndPlaceArrivalHideRedundantIdleCopy() async throws {
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.requestTargetSelection()
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        model.days = RestrictionPolicy.everyDay
        model.preventAppRemoval = false
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let id = try XCTUnwrap(model.editingRuleID)
        XCTAssertTrue(model.activateRule(id))

        // Active schedule without preventAppRemoval: safety release has no redundant extra paragraph.
        XCTAssertNil(model.safetyReleaseDescription)

        // Enabling preventAppRemoval surfaces the deletion restriction notice.
        model.preventAppRemoval = true
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        XCTAssertTrue(model.activateRule(id))
        XCTAssertEqual(model.safetyReleaseDescription, roomString("This also removes this rule’s app deletion restriction."))

        // Idle GPS rule without a fresh observation hides redundant idle prompt text.
        let gpsRule = sampleRule(mode: .gps)
        try SharedState.activate(gpsRule)
        model.refresh()
        XCTAssertNil(model.placeArrivalText)

        // Fresh observation surfaces status text conditionally.
        SharedState.setInsidePlace(true, generation: SharedState.runtime.generation, confirmed: true, observedAt: .now)
        XCTAssertNotNil(model.placeArrivalText)
    }

    @MainActor
    func testDeepLockBlocksDeletionAndHidesTopBarRestoreWhileLegacyRulesDecodeAsCooldown() async throws {
        // Legacy rule JSON without lockMode decodes cleanly and defaults to .cooldown.
        let legacy = sampleRule(mode: .anywhere)
        var encoded = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(legacy)) as? [String: Any])
        encoded.removeValue(forKey: "lockMode")
        let decoded = try JSONDecoder().decode(FocusRule.self, from: JSONSerialization.data(withJSONObject: encoded))
        XCTAssertNil(decoded.lockMode)
        XCTAssertEqual(decoded.effectiveLockMode, .cooldown)
        XCTAssertFalse(decoded.enforcesAppRemoval)

        // New rule draft defaults to Deep Lock and enforces app removal protection.
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.beginNewRuleDraft()
        XCTAssertEqual(model.lockMode, .deepLock)
        model.requestTargetSelection()
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        model.days = RestrictionPolicy.everyDay
        model.ruleName = "Deep work"
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let id = try XCTUnwrap(model.editingRuleID)
        let saved = try XCTUnwrap(model.rules.first { $0.id == id })
        XCTAssertEqual(saved.effectiveLockMode, .deepLock)
        XCTAssertTrue(saved.enforcesAppRemoval)

        // Starting Deep Lock locks the active rule against deletion and hides Top Bar Restore.
        XCTAssertTrue(model.activateRule(id))
        model.startPlaceFocus()
        XCTAssertTrue(model.isFocused)
        XCTAssertTrue(model.isActiveDeepLock)
        XCTAssertTrue(model.isRuleLocked(id))
        XCTAssertFalse(model.deleteRule(id))
        XCTAssertFalse(HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: true, hasActiveSession: true, quickFocusActive: false,
            ruleFocused: true, shouldShield: true, deepLockActive: true
        ))

        // After safety release (e.g. emergency recovery), rule unlocks and can be deleted cleanly.
        model.safetyRelease()
        XCTAssertFalse(model.isFocused)
        XCTAssertFalse(model.isRuleLocked(id))
        XCTAssertTrue(model.deleteRule(id))
    }

    @MainActor
    func testQuickFocusSupportsNinetyMinutesAndRecordsStatsOnlyOnNaturalCompletion() async throws {
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.requestQuickSelection()
        XCTAssertTrue(QuickFocus.durations.contains(90))
        XCTAssertTrue(model.startQuickFocus(minutes: 90, lockMode: .deepLock))
        XCTAssertEqual(model.activeSessionLockMode, .deepLock)
        XCTAssertNotNil(model.quickStartedAt)
        // Early cancellation does NOT increment focus stats.
        model.endQuickFocus()
        XCTAssertEqual(model.focusStats.completedSessions, 0)

        // Natural expiration records exactly one completed session (deduplicated).
        let end = Date.now.addingTimeInterval(-5)
        let start = end.addingTimeInterval(-25 * 60)
        SharedState.defaults.set(start, forKey: "quickFocus.startedAt")
        SharedState.defaults.set(end, forKey: "quickFocus.endsAt")
        QuickFocus.reconcile()
        QuickFocus.reconcile()
        let stats = FocusStatsStore.snapshot()
        XCTAssertEqual(stats.completedSessions, 1)
        XCTAssertEqual(stats.todayMinutes, 25)
        XCTAssertEqual(stats.streakDays, 1)
    }
#endif

    func testFocusStatsStoreTracksConsecutiveStreakAndYesterdayGrace() throws {
        let suiteName = "com.exchip.roomdns.stats-test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let day1 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 1, hour: 10)))
        let day2 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 2, hour: 11)))
        let day3 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 3, hour: 9)))
        let day5 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 5, hour: 9)))

        FocusStatsStore.recordCompletedSession(sessionKey: "s1", minutes: 25, endedAt: day1, calendar: calendar, defaults: defaults)
        FocusStatsStore.recordCompletedSession(sessionKey: "s1", minutes: 25, endedAt: day1, calendar: calendar, defaults: defaults) // deduped
        FocusStatsStore.recordCompletedSession(sessionKey: "s2", minutes: 50, endedAt: day2, calendar: calendar, defaults: defaults)

        // On day 3 morning before today's session, 2-day streak from day 1-2 is still alive.
        let morningSnap = FocusStatsStore.snapshot(at: day3, calendar: calendar, defaults: defaults)
        XCTAssertEqual(morningSnap.completedSessions, 2)
        XCTAssertEqual(morningSnap.todayMinutes, 0)
        XCTAssertEqual(morningSnap.totalMinutes, 75)
        XCTAssertEqual(morningSnap.streakDays, 2)

        // Completing a session on day 3 advances streak to 3.
        FocusStatsStore.recordCompletedSession(sessionKey: "s3", minutes: 15, endedAt: day3, calendar: calendar, defaults: defaults)
        let afterSnap = FocusStatsStore.snapshot(at: day3, calendar: calendar, defaults: defaults)
        XCTAssertEqual(afterSnap.todayMinutes, 15)
        XCTAssertEqual(afterSnap.streakDays, 3)

        // Skipping day 4 resets streak to 0 on day 5.
        let brokenSnap = FocusStatsStore.snapshot(at: day5, calendar: calendar, defaults: defaults)
        XCTAssertEqual(brokenSnap.streakDays, 0)
        XCTAssertEqual(brokenSnap.totalMinutes, 90)
    }
}
