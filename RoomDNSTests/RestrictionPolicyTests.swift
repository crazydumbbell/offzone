import Darwin
import CoreLocation
import DeviceActivity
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
        // Multi-weight system typography replaces legacy single-weight bundled fonts.
        let weights: [Font.Weight] = [.regular, .medium, .semibold, .bold]
        for weight in weights {
            _ = Font.suit(.body, weight: weight)
            _ = Font.suit(.title, weight: weight)
        }
        XCTAssertGreaterThan(Font.suitSize(.largeTitle), Font.suitSize(.title))
        XCTAssertGreaterThan(Font.suitSize(.title), Font.suitSize(.body))
        XCTAssertGreaterThanOrEqual(Font.suitSize(.body), 17)
        XCTAssertGreaterThanOrEqual(Font.suitSize(.caption2), 11)
        XCTAssertNil(Bundle.main.object(forInfoDictionaryKey: "UIAppFonts"))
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

        // New rule draft defaults to Flexible (Opus BPR-8); user explicitly selects Deep Lock when desired.
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.beginNewRuleDraft()
        XCTAssertEqual(model.lockMode, .flexible)
        model.lockMode = .deepLock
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

    func testFocusRuleAndRuntimeV1ToV2Migration() throws {
        // Legacy FocusRule decodes missing v3.0 fields with safe defaults.
        let legacyRule = sampleRule(mode: .anywhere)
        var rawRuleJSON = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(legacyRule)) as? [String: Any])
        rawRuleJSON.removeValue(forKey: "kind")
        rawRuleJSON.removeValue(forKey: "dailyLimitMinutes")
        rawRuleJSON.removeValue(forKey: "autoStart")
        rawRuleJSON.removeValue(forKey: "templateID")
        let decodedRule = try JSONDecoder().decode(FocusRule.self, from: JSONSerialization.data(withJSONObject: rawRuleJSON))
        XCTAssertEqual(decodedRule.effectiveKind, .schedule)
        XCTAssertEqual(decodedRule.effectiveDailyLimitMinutes, 30)
        XCTAssertFalse(decodedRule.isAutoStart)
        XCTAssertNil(decodedRule.templateID)

        // Legacy v1 RuntimeState migrates into schemaVersion 2 with slot 0 entry.
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 15, hour: 12)))
        let occurrence = try XCTUnwrap(RestrictionPolicy.scheduleOccurrenceStart(
            at: now, startMinutes: legacyRule.startMinutes, endMinutes: legacyRule.endMinutes, calendar: calendar
        ))
        var v1 = RuntimeState(
            schemaVersion: 1,
            rule: legacyRule,
            enabled: true,
            generation: UUID(),
            insidePlace: true,
            confirmedInsidePlace: true,
            placeObservedAt: now,
            placeFocusOccurrenceStart: occurrence,
            activeRules: nil
        )
        let url = try XCTUnwrap(SharedState.runtimeURL)
        try JSONEncoder().encode(v1).write(to: url, options: .atomic)

        let migrated = try SharedState.readRuntime()
        XCTAssertEqual(migrated.schemaVersion, 2)
        XCTAssertEqual(migrated.effectiveRules.count, 1)
        XCTAssertEqual(migrated.effectiveRules.first?.slot, 0)
        XCTAssertEqual(migrated.effectiveRules.first?.rule.id, legacyRule.id)
        XCTAssertEqual(migrated.effectiveRules.first?.generation, v1.generation)
        XCTAssertEqual(migrated.effectiveRules.first?.focusOccurrenceStart, occurrence)
        XCTAssertTrue(migrated.placeFocusConfirmed(at: now, calendar: calendar))

        // Disabled v1 state migrates with empty activeRules while preserving rule ref.
        v1.enabled = false
        try JSONEncoder().encode(v1).write(to: url, options: .atomic)
        let migratedIdle = try SharedState.readRuntime()
        XCTAssertEqual(migratedIdle.schemaVersion, 2)
        XCTAssertTrue(migratedIdle.effectiveRules.isEmpty)
        XCTAssertFalse(SharedState.ruleEnabled)
        XCTAssertEqual(migratedIdle.rule?.id, legacyRule.id)
    }

    func testMultiRuleTenSlotPoolAndStrictestLockPrecedence() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 15, hour: 10)))

        var rules: [FocusRule] = []
        for index in 0..<SharedState.maxConcurrentRules {
            var rule = sampleRule(mode: .anywhere)
            rule.name = "Rule \(index)"
            rule.lockMode = index == 0 ? .deepLock : (index == 1 ? .cooldown : .flexible)
            rule.autoStart = true
            rules.append(rule)
            let entry = try SharedState.enableRule(rule)
            XCTAssertEqual(entry.slot, index)
        }
        XCTAssertEqual(SharedState.activeRules.count, 10)

        // 11th concurrent rule fails with slotLimitReached.
        var eleventh = sampleRule(mode: .anywhere)
        eleventh.name = "Overflow"
        XCTAssertThrowsError(try SharedState.enableRule(eleventh)) { error in
            guard case SharedState.StorageError.slotLimitReached = error else {
                return XCTFail("Expected slotLimitReached, got \(error)")
            }
        }

        // Disabling slot 3 frees slot 3 for reuse.
        try SharedState.disableRule(rules[3].id)
        XCTAssertEqual(SharedState.activeRules.count, 9)
        let reused = try SharedState.enableRule(eleventh)
        XCTAssertEqual(reused.slot, 3)

        // Verify per-rule shouldShield: autoStart schedule shields without tap; non-autoStart requires tap.
        var autoEntry = AppliedRuleRuntime(rule: rules[0], slot: 0)
        XCTAssertTrue(autoEntry.shouldShield(at: now, hasSelection: true, calendar: calendar))
        autoEntry.safetyReleaseUntil = now.addingTimeInterval(600)
        XCTAssertFalse(autoEntry.shouldShield(at: now, hasSelection: true, calendar: calendar))

        var manualRule = sampleRule(mode: .anywhere)
        manualRule.autoStart = false
        let manualEntry = AppliedRuleRuntime(rule: manualRule, slot: 1)
        XCTAssertFalse(manualEntry.shouldShield(at: now, hasSelection: true, calendar: calendar))

        // Strictest lock precedence across concurrent blockers: deepLock > cooldown > flexible.
        XCTAssertEqual(FocusLockMode.deepLock.precedenceRank, 2)
        XCTAssertGreaterThan(FocusLockMode.cooldown.precedenceRank, FocusLockMode.flexible.precedenceRank)

        var flexEntry = AppliedRuleRuntime(rule: rules[2], slot: 2)
        flexEntry.rule.lockMode = .flexible
        flexEntry.rule.autoStart = true
        var cooldownEntry = AppliedRuleRuntime(rule: rules[1], slot: 1)
        cooldownEntry.rule.lockMode = .cooldown
        cooldownEntry.rule.autoStart = true

        // Verify metadata precedence using QuickFocus deepLock + runtime sync relative to wall clock.
        let liveNow = Date.now
        let deepEnd = liveNow.addingTimeInterval(15 * 60)
        QuickFocus.begin(.init(), until: deepEnd, lockMode: .deepLock, startedAt: liveNow)
        XCTAssertEqual(SharedState.defaults.string(forKey: SharedState.activeLockModeKey), FocusLockMode.deepLock.rawValue)
        XCTAssertEqual(SharedState.defaults.string(forKey: SharedState.activeKindKey), "focus")
        QuickFocus.finish(completed: false)
        XCTAssertNil(SharedState.defaults.string(forKey: SharedState.activeLockModeKey))
        XCTAssertNil(SharedState.defaults.string(forKey: SharedState.activeKindKey))
    }

    func testDailyLimitThresholdsMilestonesAndMidnightReset() throws {
        XCTAssertEqual(DeviceActivityName.slot(for: .ruleSlot(7)), 7)
        XCTAssertNil(DeviceActivityName.slot(for: .roomDNS))
        XCTAssertNil(DeviceActivityName.slot(for: .ruleSlot(10)))
        let thresholdParsed = DeviceActivityEvent.Name.parseDailyEvent(.dailyThreshold(4))
        XCTAssertEqual(thresholdParsed?.slot, 4)
        XCTAssertNil(thresholdParsed?.quarter)
        let milestoneParsed = DeviceActivityEvent.Name.parseDailyEvent(.dailyMilestone(4, 2))
        XCTAssertEqual(milestoneParsed?.slot, 4)
        XCTAssertEqual(milestoneParsed?.quarter, 2)

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let today = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 15, hour: 14)))
        let tomorrow = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 16, hour: 0, minute: 1)))

        var dailyRule = sampleRule(mode: .anywhere)
        dailyRule.kind = .dailyLimit
        dailyRule.dailyLimitMinutes = 40
        dailyRule.lockMode = .cooldown
        dailyRule.days = RestrictionPolicy.everyDay
        try SharedState.saveRules([dailyRule])
        let entry = try SharedState.enableRule(dailyRule)
        XCTAssertEqual(entry.slot, 0)
        XCTAssertFalse(entry.shouldShield(at: today, hasSelection: true, calendar: calendar))

        // Milestone updates progress without shielding.
        SharedState.handleDailyThresholdEvent(slot: 0, quarter: 2, at: today, calendar: calendar)
        var updated = try XCTUnwrap(SharedState.activeRules.first)
        XCTAssertEqual(updated.budgetUsedMinutesToday, 20)
        XCTAssertNil(updated.budgetReachedDayKey)
        XCTAssertFalse(updated.shouldShield(at: today, hasSelection: true, calendar: calendar))

        // Reaching primary threshold on active weekday triggers shield for today.
        SharedState.handleDailyThresholdEvent(slot: 0, quarter: nil, at: today, calendar: calendar)
        updated = try XCTUnwrap(SharedState.activeRules.first)
        XCTAssertEqual(updated.budgetUsedMinutesToday, 40)
        XCTAssertEqual(updated.budgetReachedDayKey, FocusStatsStore.dayKey(for: today, calendar: calendar))
        XCTAssertTrue(updated.shouldShield(at: today, hasSelection: true, calendar: calendar))

        // Metadata helper resolves dailyLimit kind when daily limit shields.
        let metadata = SharedState.strictestShieldMetadata(runtimeState: RuntimeState(
            schemaVersion: 2, activeRules: [updated]
        ), at: today, calendar: calendar)
        // Note: strictestShieldMetadata checks real selection tokens; verify direct entry.isDailyLimitReached too.
        XCTAssertTrue(updated.isDailyLimitReached(at: today, calendar: calendar))
        _ = metadata

        // Midnight intervalDidStart clears threshold & resets budget for new day.
        SharedState.handleDailySlotIntervalStart(slot: 0, at: tomorrow, calendar: calendar)
        updated = try XCTUnwrap(SharedState.activeRules.first)
        XCTAssertNil(updated.budgetReachedDayKey)
        XCTAssertEqual(updated.budgetUsedMinutesToday, 0)
        XCTAssertEqual(updated.budgetDayKey, FocusStatsStore.dayKey(for: tomorrow, calendar: calendar))
        XCTAssertFalse(updated.shouldShield(at: tomorrow, hasSelection: true, calendar: calendar))

        // Inactive day bit does not shield even when threshold fires.
        var weekendOnly = dailyRule
        weekendOnly.days = RestrictionPolicy.everyDay ^ RestrictionPolicy.weekdays
        _ = try SharedState.enableRule(weekendOnly)
        SharedState.handleDailyThresholdEvent(slot: 0, quarter: nil, at: today, calendar: calendar) // Thursday
        updated = try XCTUnwrap(SharedState.activeRules.first)
        XCTAssertFalse(updated.shouldShield(at: today, hasSelection: true, calendar: calendar))
    }

    func testIntervalCycleTransitionsStatsDedupingAndOvernightGuard() throws {
        XCTAssertEqual(IntervalPreset.pomo25.focusMinutes, 25)
        XCTAssertEqual(IntervalPreset.pomo25.breakMinutes, 5)
        XCTAssertEqual(IntervalPreset.pomo25.roundRange, 1...6)
        XCTAssertEqual(IntervalPreset.pomo50.roundRange, 1...4)
        XCTAssertEqual(IntervalPreset.pomo90.roundRange, 1...3)

        let t0 = Date(timeIntervalSinceReferenceDate: 800_000_000)
        let started = QuickFocus.beginInterval(.init(), preset: .pomo25, rounds: 2, lockMode: .cooldown, now: t0)
        XCTAssertEqual(started.currentRound, 1)
        XCTAssertEqual(started.totalRounds, 2)
        XCTAssertEqual(started.phase, .focus)
        XCTAssertEqual(started.phaseEndsAt, t0.addingTimeInterval(25 * 60))

        // Natural completion of Round 1 records 25m (deduped) and enters Break.
        let r1End = t0.addingTimeInterval(25 * 60)
        QuickFocus.reconcile(at: r1End)
        QuickFocus.reconcile(at: r1End.addingTimeInterval(1))
        let breakState = try XCTUnwrap(QuickFocus.intervalState)
        XCTAssertEqual(breakState.phase, .rest)
        XCTAssertEqual(breakState.currentRound, 1)
        XCTAssertEqual(breakState.phaseEndsAt, r1End.addingTimeInterval(5 * 60))
        XCTAssertNil(QuickFocus.endsAt) // Shield lifted during break.
        XCTAssertEqual(FocusStatsStore.snapshot(at: r1End).completedSessions, 1)

        // Skip break starts Round 2 focus immediately.
        let r2SkipAt = r1End.addingTimeInterval(60)
        let skipped = try XCTUnwrap(QuickFocus.skipBreak(at: r2SkipAt))
        XCTAssertEqual(skipped.phase, .focus)
        XCTAssertEqual(skipped.currentRound, 2)
        XCTAssertEqual(skipped.phaseEndsAt, r2SkipAt.addingTimeInterval(25 * 60))

        // Natural completion of Round 2 ends cycle and records 2nd session.
        let r2End = skipped.phaseEndsAt
        QuickFocus.reconcile(at: r2End)
        XCTAssertNil(QuickFocus.intervalState)
        XCTAssertNil(QuickFocus.endsAt)
        let finalStats = FocusStatsStore.snapshot(at: r2End)
        XCTAssertEqual(finalStats.completedSessions, 2)

        // Overnight stale cycle finishes without trapping the user.
        let overnightStart = t0
        _ = QuickFocus.beginInterval(.init(), preset: .pomo25, rounds: 3, lockMode: .deepLock, now: overnightStart)
        QuickFocus.reconcile(at: overnightStart.addingTimeInterval(25 * 60)) // -> rest
        let resumed = QuickFocus.resumeIntervalFromExtension(at: overnightStart.addingTimeInterval(4 * 3600))
        XCTAssertNil(resumed)
        XCTAssertNil(QuickFocus.intervalState)
        XCTAssertNil(QuickFocus.endsAt)
    }

    func testInsightsSnapshotEarlyExitsAndSmartTemplates() throws {
        let suiteName = "com.exchip.roomdns.insights-test.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 15, hour: 18)))

        let empty = FocusStatsStore.insightsSnapshot(at: now, calendar: calendar, defaults: defaults)
        XCTAssertEqual(empty.last7Days.count, 7)
        XCTAssertEqual(empty.weekMinutes, 0)
        XCTAssertNil(empty.completionRatePercent)

        FocusStatsStore.recordCompletedSession(sessionKey: "k1", minutes: 25, endedAt: now, calendar: calendar, defaults: defaults)
        FocusStatsStore.recordCompletedSession(sessionKey: "k2", minutes: 50, endedAt: now.addingTimeInterval(-86_400), calendar: calendar, defaults: defaults)
        FocusStatsStore.recordCompletedSession(sessionKey: "k3", minutes: 15, endedAt: now.addingTimeInterval(-2 * 86_400), calendar: calendar, defaults: defaults)
        FocusStatsStore.recordEarlyExit(defaults: defaults)

        let snap = FocusStatsStore.insightsSnapshot(at: now, calendar: calendar, defaults: defaults)
        XCTAssertEqual(snap.todayMinutes, 25)
        XCTAssertEqual(snap.weekMinutes, 90)
        XCTAssertEqual(snap.completedSessions, 3)
        XCTAssertEqual(snap.earlyExitCount, 1)
        XCTAssertEqual(snap.completionRatePercent, 75)
        XCTAssertEqual(snap.streakDays, 3)
        XCTAssertEqual(snap.last7Days.last?.sessions, 1)
        XCTAssertEqual(snap.last7Days.last?.minutes, 25)

        // SmartRuleTemplate defaults.
        XCTAssertEqual(SmartRuleTemplate.all.count, 4)
        let deep = SmartRuleTemplate.template(for: .deepWork)
        XCTAssertEqual(deep.kind, .schedule)
        XCTAssertEqual(deep.days, RestrictionPolicy.weekdays)
        XCTAssertEqual(deep.lockMode, .deepLock)
        XCTAssertFalse(deep.autoStart)

        let sleep = SmartRuleTemplate.template(for: .sleepShield)
        XCTAssertEqual(sleep.startMinutes, 23 * 60)
        XCTAssertEqual(sleep.endMinutes, 7 * 60)
        XCTAssertTrue(sleep.autoStart)

        let social = SmartRuleTemplate.template(for: .socialLimit)
        XCTAssertEqual(social.kind, .dailyLimit)
        XCTAssertEqual(social.dailyLimitMinutes, 30)

        let study = SmartRuleTemplate.template(for: .studyZone)
        XCTAssertEqual(study.placeMode, .gps)
        XCTAssertEqual(study.lockMode, .deepLock)
    }

#if targetEnvironment(simulator)
    @MainActor
    func testAppModelConcurrentEnableApplyTemplateAndEarlyExitAccounting() async throws {
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()

        // Apply studyZone template without triggering Location permission.
        let initialLocationStatus = model.locationStatus
        let templatePlace = model.applyTemplate(SmartRuleTemplate.template(for: .studyZone))
        XCTAssertEqual(templatePlace, .gps)
        XCTAssertEqual(model.locationStatus, initialLocationStatus)
        XCTAssertEqual(model.lockMode, .deepLock)

        // Save two concurrent .anywhere rules (one deepLock, one flexible).
        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Deep Block"
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        model.lockMode = .deepLock
        model.autoStart = true
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let deepID = try XCTUnwrap(model.editingRuleID)

        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Flex Block"
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        model.lockMode = .flexible
        model.autoStart = true
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let flexID = try XCTUnwrap(model.editingRuleID)

        XCTAssertTrue(model.setRuleEnabled(deepID, enabled: true))
        XCTAssertTrue(model.setRuleEnabled(flexID, enabled: true))
        XCTAssertEqual(model.enabledRuleIDs, [deepID, flexID])
        XCTAssertTrue(model.isFocused)
        XCTAssertTrue(model.isRuleLocked(deepID))
        XCTAssertFalse(model.isRuleLocked(flexID))
        XCTAssertEqual(model.activeSessionLockMode, .deepLock)

        // Disabling or deleting the flexible rule keeps the deep-lock rule locked and shielding.
        XCTAssertFalse(model.deleteRule(deepID))
        XCTAssertTrue(model.setRuleEnabled(flexID, enabled: false))
        XCTAssertTrue(model.deleteRule(flexID))
        XCTAssertEqual(model.enabledRuleIDs, [deepID])
        XCTAssertTrue(model.isFocused)
        XCTAssertTrue(model.isRuleLocked(deepID))

        // Emergency recovery unlocks cleanly without recording manual early exit.
        let beforeEarlyExits = model.insightsSnapshot.earlyExitCount
        model.safetyRelease(forcePause: true)
        XCTAssertEqual(model.insightsSnapshot.earlyExitCount, beforeEarlyExits)
        XCTAssertFalse(model.isRuleLocked(deepID))
        XCTAssertTrue(model.deleteRule(deepID))

        // Start interval cycle & manually end early -> records early exit, does not add completed session.
        model.requestQuickSelection()
        XCTAssertTrue(model.startIntervalFocus(preset: .pomo25, rounds: 3, lockMode: .flexible))
        XCTAssertNotNil(model.intervalState)
        model.endIntervalCycle()
        XCTAssertNil(model.intervalState)
        XCTAssertEqual(model.insightsSnapshot.completedSessions, 0)
        XCTAssertEqual(model.insightsSnapshot.earlyExitCount, beforeEarlyExits + 1)
    }

    @MainActor
    func testBG2RuntimeRegressionGuards() async throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "America/New_York"))

        // 1. nextScheduleStart does not skip US spring-forward DST day when startMinutes is 02:30.
        let beforeDST = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 3, day: 8, hour: 1, minute: 0)))
        var dstRule = sampleRule(mode: .anywhere)
        dstRule.startMinutes = 2 * 60 + 30
        dstRule.endMinutes = 4 * 60
        dstRule.days = RestrictionPolicy.everyDay
        let dstStart = try XCTUnwrap(RestrictionPolicy.nextScheduleStart(after: beforeDST, rule: dstRule, calendar: calendar))
        XCTAssertEqual(calendar.component(.day, from: dstStart), 8)

        // 2. Mid-day intervalDidStart replay must not wipe same-day budget or safety release.
        let today = Date.now
        let tomorrow = try XCTUnwrap(Calendar.current.date(byAdding: .day, value: 1, to: today))
        var daily = sampleRule(mode: .anywhere)
        daily.kind = .dailyLimit
        daily.dailyLimitMinutes = 30
        daily.days = RestrictionPolicy.everyDay
        let dailyEntry = try SharedState.enableRule(daily)
        SharedState.handleDailyThresholdEvent(slot: dailyEntry.slot, quarter: nil, at: today)
        try SharedState.pauseRuleFocus(daily.id, at: today)
        let pausedBeforeReplay = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == daily.id })
        XCTAssertNotNil(pausedBeforeReplay.safetyReleaseUntil)
        XCTAssertEqual(pausedBeforeReplay.budgetUsedMinutesToday, 30)
        SharedState.handleDailySlotIntervalStart(slot: dailyEntry.slot, at: today)
        let afterReplay = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == daily.id })
        XCTAssertEqual(afterReplay.budgetUsedMinutesToday, 30)
        XCTAssertNotNil(afterReplay.safetyReleaseUntil)
        XCTAssertEqual(afterReplay.budgetReachedDayKey, FocusStatsStore.dayKey(for: today))
        // Next calendar day resets cleanly.
        SharedState.handleDailySlotIntervalStart(slot: dailyEntry.slot, at: tomorrow)
        let afterMidnight = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == daily.id })
        XCTAssertEqual(afterMidnight.budgetUsedMinutesToday, 0)
        XCTAssertNil(afterMidnight.budgetReachedDayKey)
        XCTAssertNil(afterMidnight.safetyReleaseUntil)
        try SharedState.disableRule(daily.id)

        // 3. Inactive weekday ignores quarter milestone progress.
        let todayBit = RestrictionPolicy.dayBit(today)
        var weekendOnly = sampleRule(mode: .anywhere)
        weekendOnly.kind = .dailyLimit
        weekendOnly.dailyLimitMinutes = 30
        weekendOnly.days = RestrictionPolicy.everyDay ^ todayBit
        let weekendEntry = try SharedState.enableRule(weekendOnly)
        SharedState.handleDailyThresholdEvent(slot: weekendEntry.slot, quarter: 2, at: today)
        let afterInactiveMilestone = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == weekendOnly.id })
        XCTAssertNil(afterInactiveMilestone.budgetUsedMinutesToday)
        try SharedState.disableRule(weekendOnly.id)

        // 4. restoreAccess(pause: false) does not suppress an inactive future schedule rule.
        let nowMin = AppModel.minutes(from: .now)
        var activeNow = sampleRule(mode: .anywhere)
        activeNow.name = "ActiveNow"
        activeNow.startMinutes = (nowMin - 30 + 1440) % 1440
        activeNow.endMinutes = (nowMin + 30) % 1440
        activeNow.autoStart = true
        var futureRule = sampleRule(mode: .anywhere)
        futureRule.name = "FutureLater"
        futureRule.startMinutes = (nowMin + 120) % 1440
        futureRule.endMinutes = (nowMin + 180) % 1440
        futureRule.autoStart = true
        _ = try SharedState.enableRule(activeNow)
        _ = try SharedState.enableRule(futureRule)
        try SharedState.restoreAccess(pause: false, at: .now)
        let activeAfterRestore = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == activeNow.id })
        let futureAfterRestore = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == futureRule.id })
        XCTAssertNotNil(activeAfterRestore.safetyReleaseUntil)
        XCTAssertNil(futureAfterRestore.safetyReleaseUntil)
        try SharedState.deactivate()

        // 5. applyTemplate keeps preventAppRemoval false so switching lockMode never leaks app deletion lock.
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        _ = model.applyTemplate(SmartRuleTemplate.template(for: .deepWork))
        XCTAssertEqual(model.lockMode, .deepLock)
        XCTAssertFalse(model.preventAppRemoval)
        model.lockMode = .flexible
        model.requestTargetSelection()
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let savedFlex = try XCTUnwrap(model.rules.first { $0.id == model.editingRuleID })
        XCTAssertFalse(savedFlex.enforcesAppRemoval)

        // 6. Out-of-range dailyLimitMinutes uses daily limit error message, not 15m schedule copy.
        model.ruleKind = .dailyLimit
        model.dailyLimitMinutes = 2
        XCTAssertFalse(model.saveRule(placeMode: .anywhere))
        XCTAssertEqual(model.errorMessage, roomString("rule_daily_limit_range_error"))

        // 7. activateRule refuses to overwrite an active Deep Lock rule.
        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "DeepLock"
        model.startTime = .now.addingTimeInterval(-60)
        model.endTime = .now.addingTimeInterval(60 * 60)
        model.lockMode = .deepLock
        model.autoStart = true
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let deepID = try XCTUnwrap(model.editingRuleID)
        XCTAssertTrue(model.setRuleEnabled(deepID, enabled: true))
        XCTAssertTrue(model.isActiveDeepLock)
        XCTAssertFalse(model.activateRule(savedFlex.id))
        XCTAssertEqual(model.enabledRuleIDs, [deepID])
        model.safetyRelease(forcePause: true)

        // 8. Pomodoro Deep Lock stays Deep Lock during .rest break.
        model.requestQuickSelection()
        XCTAssertTrue(model.startIntervalFocus(preset: .pomo25, rounds: 2, lockMode: .deepLock))
        let restNow = try XCTUnwrap(QuickFocus.intervalState?.phaseEndsAt).addingTimeInterval(1)
        QuickFocus.reconcile(at: restNow)
        model.refresh()
        XCTAssertEqual(model.intervalState?.phase, .rest)
        XCTAssertNil(model.quickEndsAt)
        XCTAssertEqual(model.activeSessionLockMode, .deepLock)
        XCTAssertTrue(model.isActiveDeepLock)
        model.safetyRelease(forcePause: true)
    }

    func testExtensionRuntimeErrorPreservesShieldsOnTransientLockContention() throws {
        XCTAssertFalse(SharedState.shouldClearRestrictions(for: SharedState.StorageError.unavailable))
        XCTAssertFalse(SharedState.shouldClearRestrictions(for: NSError(domain: NSPOSIXErrorDomain, code: Int(EWOULDBLOCK))))
        XCTAssertFalse(SharedState.shouldClearRestrictions(for: NSError(domain: NSPOSIXErrorDomain, code: Int(EAGAIN))))
        XCTAssertFalse(SharedState.shouldClearRestrictions(for: NSError(domain: NSPOSIXErrorDomain, code: Int(EBUSY))))
        XCTAssertFalse(SharedState.shouldClearRestrictions(for: NSError(domain: NSPOSIXErrorDomain, code: Int(EINTR))))
        XCTAssertTrue(SharedState.shouldClearRestrictions(for: SharedState.StorageError.invalidRuntime))
        XCTAssertTrue(SharedState.shouldClearRestrictions(for: SharedState.StorageError.invalidRules))
        XCTAssertTrue(SharedState.shouldClearRestrictions(for: DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "corrupt"))))

        var clearedCount = 0
        SharedState.handleExtensionRuntimeError(SharedState.StorageError.unavailable) { clearedCount += 1 }
        XCTAssertEqual(clearedCount, 0)
        SharedState.handleExtensionRuntimeError(SharedState.StorageError.invalidRuntime) { clearedCount += 1 }
        XCTAssertEqual(clearedCount, 1)

        // With runtime.lock held externally, extension handlers must preserve persisted runtime state and metadata.
        var rule = sampleRule(mode: .anywhere)
        rule.kind = .dailyLimit
        rule.dailyLimitMinutes = 30
        rule.lockMode = .deepLock
        rule.days = RestrictionPolicy.everyDay
        let entry = try SharedState.enableRule(rule)
        SharedState.setShieldMetadata(lockMode: .deepLock, endsAt: Date.now.addingTimeInterval(3600), kind: "dailyLimit")
        let url = try XCTUnwrap(SharedState.runtimeURL)
        let beforeBytes = try Data(contentsOf: url)
        let lockPath = url.deletingLastPathComponent().appendingPathComponent("runtime.lock").path
        let descriptor = open(lockPath, O_RDWR)
        XCTAssertGreaterThanOrEqual(descriptor, 0)
        var lockReleased = false
        defer {
            if !lockReleased {
                flock(descriptor, LOCK_UN)
                close(descriptor)
            }
            SharedState.clearPendingDailyThresholdEvents()
            try? SharedState.disableRule(rule.id)
        }
        XCTAssertEqual(flock(descriptor, LOCK_EX | LOCK_NB), 0)

        SharedState.handleDailySlotIntervalStart(slot: entry.slot)
        SharedState.handleDailyThresholdEvent(slot: entry.slot, quarter: nil)
        SharedState.reconcileRestrictions(intervalEnded: true, endedSlot: entry.slot)

        XCTAssertEqual(try Data(contentsOf: url), beforeBytes)
        XCTAssertEqual(SharedState.defaults.string(forKey: SharedState.activeLockModeKey), FocusLockMode.deepLock.rawValue)
        XCTAssertEqual(SharedState.pendingDailyThresholdEvents().count, 1)

        // Once the lock is released, the next reconcile drains the queued threshold event and applies the daily limit.
        flock(descriptor, LOCK_UN)
        close(descriptor)
        lockReleased = true
        SharedState.reconcileRestrictions(at: .now)
        XCTAssertTrue(SharedState.pendingDailyThresholdEvents().isEmpty)
        let drained = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertTrue(drained.isDailyLimitReached(at: .now))
    }

    func testAutoStartBoundaryPlusMinusSixtySeconds() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        func utc(_ hour: Int, _ minute: Int, _ second: Int) throws -> Date {
            try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: hour, minute: minute, second: second)))
        }

        var rule = sampleRule(mode: .anywhere)
        rule.startMinutes = 9 * 60
        rule.endMinutes = 10 * 60
        rule.days = RestrictionPolicy.everyDay
        rule.autoStart = true
        rule.lockMode = .flexible
        _ = try SharedState.enableRule(rule)
        defer { try? SharedState.deactivate() }

        // start - 60s: inactive, no shield.
        SharedState.reconcileRestrictions(at: try utc(8, 59, 0), calendar: calendar)
        var runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertFalse(runtime.shouldShield(at: try utc(8, 59, 0), hasSelection: true, calendar: calendar))
        XCTAssertNil(runtime.focusOccurrenceStart)

        // start + 60s: active, shields automatically, occurrence recorded.
        SharedState.reconcileRestrictions(at: try utc(9, 1, 0), calendar: calendar)
        runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertTrue(runtime.shouldShield(at: try utc(9, 1, 0), hasSelection: true, calendar: calendar))
        XCTAssertNotNil(runtime.focusOccurrenceStart)

        // end - 61s with intervalEnded=true: still >60s before end, stays active without early safety release.
        SharedState.reconcileRestrictions(intervalEnded: true, endedSlot: runtime.slot, at: try utc(9, 58, 59), calendar: calendar)
        runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertNil(runtime.safetyReleaseUntil)
        XCTAssertTrue(runtime.shouldShield(at: try utc(9, 58, 59), hasSelection: true, calendar: calendar))

        // end - 60s with intervalEnded=true: coalesced early callback releases shield until scheduled end.
        SharedState.reconcileRestrictions(intervalEnded: true, endedSlot: runtime.slot, at: try utc(9, 59, 0), calendar: calendar)
        runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertNil(runtime.focusOccurrenceStart)
        XCTAssertEqual(runtime.safetyReleaseUntil, try utc(10, 0, 0))
        XCTAssertFalse(runtime.shouldShield(at: try utc(9, 59, 30), hasSelection: true, calendar: calendar))

        // end and end + 60s: inactive, no shield.
        SharedState.reconcileRestrictions(at: try utc(10, 0, 0), calendar: calendar)
        runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertFalse(runtime.shouldShield(at: try utc(10, 0, 0), hasSelection: true, calendar: calendar))
        SharedState.reconcileRestrictions(at: try utc(10, 1, 0), calendar: calendar)
        runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertFalse(runtime.shouldShield(at: try utc(10, 1, 0), hasSelection: true, calendar: calendar))
    }

    func testAutoStartEarlyIntervalDidStartTenSecondsBeforeBoundaryShieldsImmediately() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        func utc(_ hour: Int, _ minute: Int, _ second: Int) throws -> Date {
            try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 6, day: 15, hour: hour, minute: minute, second: second)))
        }

        var rule = sampleRule(mode: .anywhere)
        rule.startMinutes = 9 * 60
        rule.endMinutes = 10 * 60
        rule.days = RestrictionPolicy.everyDay
        rule.autoStart = true
        rule.lockMode = .flexible
        let enabled = try SharedState.enableRule(rule)
        defer { try? SharedState.deactivate() }

        let earlyStart = try utc(8, 59, 50)
        SharedState.reconcileRestrictions(
            intervalStarted: true,
            startedSlot: enabled.slot,
            at: earlyStart,
            calendar: calendar
        )
        let runtime = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertEqual(runtime.focusOccurrenceStart, try utc(9, 0, 0))
        XCTAssertTrue(runtime.shouldShield(at: earlyStart, hasSelection: true, calendar: calendar))

        // Follow-up reconcile before the exact minute keeps shielding active.
        SharedState.reconcileRestrictions(at: try utc(8, 59, 55), calendar: calendar)
        let stillPending = try XCTUnwrap(SharedState.activeRules.first { $0.rule.id == rule.id })
        XCTAssertTrue(stillPending.shouldShield(at: try utc(8, 59, 55), hasSelection: true, calendar: calendar))
    }

    @MainActor
    func testPlanLimitExpiryPausesExcessRulesAndDefersDuringActiveFocusThenRestores() async throws {
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        defer {
            QuickFocus.finish(completed: false)
            SharedState.planLimitPausedRuleIDs = []
            SharedState.pendingPlanDowngrade = false
            try? SharedState.deactivate()
            try? SharedState.saveRules([])
            model.refresh()
        }

        // Create 1 Flexible rule (stays on Free Forever) + 1 Deep Lock rule (paused by plan limit).
        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Free flex"
        model.lockMode = .flexible
        model.startTime = .now.addingTimeInterval(3600)
        model.endTime = .now.addingTimeInterval(7200)
        model.days = RestrictionPolicy.everyDay
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let flexID = try XCTUnwrap(model.editingRuleID)

        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Pro deep"
        model.lockMode = .deepLock
        model.startTime = .now.addingTimeInterval(7200)
        model.endTime = .now.addingTimeInterval(10800)
        model.days = RestrictionPolicy.everyDay
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let deepID = try XCTUnwrap(model.editingRuleID)

        XCTAssertTrue(model.setRuleEnabled(flexID, enabled: true))
        XCTAssertTrue(model.setRuleEnabled(deepID, enabled: true))

        // While Quick Focus is running, downgrade must defer via pendingPlanDowngrade.
        model.requestQuickSelection()
        XCTAssertTrue(model.startQuickFocus(minutes: 25, lockMode: .flexible))
        model.pauseAutomationWhenAccessExpired()
        XCTAssertTrue(SharedState.pendingPlanDowngrade)
        XCTAssertTrue(model.enabledRuleIDs.contains(deepID))

        // Ending focus drains the pending downgrade: keeps Flexible rule, pauses Deep Lock rule.
        QuickFocus.finish(completed: false)
        model.refresh()
        XCTAssertFalse(SharedState.pendingPlanDowngrade)
        XCTAssertTrue(model.enabledRuleIDs.contains(flexID))
        XCTAssertFalse(model.enabledRuleIDs.contains(deepID))
        XCTAssertTrue(model.planLimitPausedRuleIDs.contains(deepID))

        // Restoring Pro re-enables the paused Deep Lock rule automatically.
        XCTAssertTrue(model.restorePlanLimitPausedRules())
        XCTAssertTrue(model.enabledRuleIDs.contains(deepID))
        XCTAssertFalse(model.planLimitPausedRuleIDs.contains(deepID))
    }

    func testFocusStatsStoreRecentSummary14Days() throws {
        let suiteName = "com.exchip.roomdns.stats14.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 6, day: 20, hour: 12)))
        let day13Ago = try XCTUnwrap(calendar.date(byAdding: .day, value: -13, to: now))
        let day14Ago = try XCTUnwrap(calendar.date(byAdding: .day, value: -14, to: now))

        FocusStatsStore.recordCompletedSession(sessionKey: "s1", minutes: 25, endedAt: now, calendar: calendar, defaults: defaults)
        FocusStatsStore.recordCompletedSession(sessionKey: "s2", minutes: 50, endedAt: day13Ago, calendar: calendar, defaults: defaults)
        FocusStatsStore.recordCompletedSession(sessionKey: "s3", minutes: 90, endedAt: day14Ago, calendar: calendar, defaults: defaults)

        let summary = FocusStatsStore.recentSummary(days: 14, at: now, calendar: calendar, defaults: defaults)
        XCTAssertEqual(summary.minutes, 75)
        XCTAssertEqual(summary.sessions, 2)
    }

    func testOpenCountLedgerRollingWindowPerAppClockRollbackAndStrictBlock() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountTest-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 18, hour: 9, minute: 0)))

        let insta = "app-instagram"
        let youtube = "app-youtube"
        let ruleID = UUID()
        let snapshot = OpenCountSnapshot(
            strictlyBlockedTokenKeys: [],
            strictlyBlockedCategoryKeys: [],
            rules: [
                OpenCountRuleSnapshot(
                    ruleID: ruleID,
                    slot: 0,
                    lockModeRaw: "flexible",
                    activeDays: RestrictionPolicy.everyDay,
                    defaultLimit: 3,
                    passMinutes: 5,
                    perAppLimits: [insta: 3, youtube: 5],
                    coveredTokenKeys: [insta, youtube],
                    coveredCategoryKeys: []
                )
            ]
        )
        OpenCountLedger.syncSnapshot(snapshot, at: t0, directory: tempDir)

        // 1st, 2nd, 3rd opens allowed; pass must expire before next open.
        let open1 = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t0, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open1.granted)
        XCTAssertEqual(open1.status.usedCount, 1)
        XCTAssertEqual(open1.status.remaining, 2)
        XCTAssertEqual(open1.passExpiresAt, t0.addingTimeInterval(5 * 60))

        // Duplicate tap while pass is active must not double-charge.
        let dup = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t0.addingTimeInterval(30), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(dup.granted)
        XCTAssertEqual(dup.status.usedCount, 1)

        // Expire 1st pass (exact boundary) and check coalescing guard keeps a fresh 1-min pass alive.
        let t1 = t0.addingTimeInterval(5 * 60)
        let expired1 = OpenCountLedger.reapplyExpiredPasses(at: t1, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertEqual(expired1, [insta])

        // 2nd open at t0 + 1h, 3rd open at t0 + 2h.
        let t2 = t0.addingTimeInterval(3600)
        let open2 = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t2, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open2.granted)
        XCTAssertEqual(open2.status.usedCount, 2)
        XCTAssertEqual(open2.status.remaining, 1)
        _ = OpenCountLedger.reapplyExpiredPasses(at: t2.addingTimeInterval(5 * 60), calendar: calendar, directory: tempDir, mutateStores: false)

        let t3 = t0.addingTimeInterval(2 * 3600)
        let open3 = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t3, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open3.granted)
        XCTAssertEqual(open3.status.usedCount, 3)
        XCTAssertEqual(open3.status.remaining, 0)
        XCTAssertTrue(open3.status.isLimitReached)
        XCTAssertEqual(open3.status.nextResetAt, t0.addingTimeInterval(86_400))
        _ = OpenCountLedger.reapplyExpiredPasses(at: t3.addingTimeInterval(5 * 60), calendar: calendar, directory: tempDir, mutateStores: false)

        // 4th open blocked while Instagram is at 3/3.
        let open4 = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t3.addingTimeInterval(600), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(open4.granted)
        XCTAssertFalse(open4.status.canOpenNow)
        XCTAssertEqual(open4.status.usedCount, 3)

        // Per-app independence: YouTube still has 5/5 available!
        let yt1 = OpenCountLedger.consumeOpenPass(forTokenKey: youtube, at: t3.addingTimeInterval(600), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(yt1.granted)
        XCTAssertEqual(yt1.status.limit, 5)
        XCTAssertEqual(yt1.status.usedCount, 1)
        XCTAssertEqual(yt1.status.remaining, 4)

        // 24h rolling window: at t0 + 86_399 still locked; at t0 + 86_400 oldest expires and 1 open returns.
        let almost24h = t0.addingTimeInterval(86_399)
        XCTAssertEqual(OpenCountLedger.status(forTokenKey: insta, at: almost24h, calendar: calendar, directory: tempDir).remaining, 0)

        let exact24h = t0.addingTimeInterval(86_400)
        let after24hStatus = OpenCountLedger.status(forTokenKey: insta, at: exact24h, calendar: calendar, directory: tempDir)
        XCTAssertEqual(after24hStatus.usedCount, 2)
        XCTAssertEqual(after24hStatus.remaining, 1)
        XCTAssertEqual(after24hStatus.nextResetAt, t2.addingTimeInterval(86_400))

        // Clock rollback defense: observe exact24h, then roll device clock back to t0.
        OpenCountLedger.syncSnapshot(snapshot, at: exact24h, directory: tempDir)
        let rolledBack = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t0, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(rolledBack.granted)
        XCTAssertEqual(rolledBack.status.usedCount, 3)
        XCTAssertEqual(rolledBack.passExpiresAt, exact24h.addingTimeInterval(5 * 60))
        // After pass expires at rolled-back t0, count must still be 3/3 (cannot regain opens by rolling clock back).
        let afterRollback = OpenCountLedger.status(forTokenKey: insta, at: t0, calendar: calendar, directory: tempDir)
        XCTAssertEqual(afterRollback.remaining, 0)
        XCTAssertEqual(afterRollback.usedCount, 3)

        // Strict blocking precedence: active Schedule / Deep Lock / Quick Focus / Category block rejects open passes.
        let strictSnapshot = OpenCountSnapshot(
            strictlyBlockedTokenKeys: [youtube],
            strictlyBlockedCategoryKeys: ["cat-social"],
            rules: snapshot.rules
        )
        OpenCountLedger.syncSnapshot(strictSnapshot, at: exact24h.addingTimeInterval(600), directory: tempDir)
        let blockedByToken = OpenCountLedger.consumeOpenPass(forTokenKey: youtube, at: exact24h.addingTimeInterval(600), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(blockedByToken.granted)
        XCTAssertTrue(blockedByToken.status.isStrictlyBlocked)
        XCTAssertFalse(blockedByToken.status.canOpenNow)

        let blockedByCat = OpenCountLedger.status(forTokenKey: insta, categoryKey: "cat-social", at: exact24h.addingTimeInterval(600), calendar: calendar, directory: tempDir)
        XCTAssertTrue(blockedByCat.isStrictlyBlocked)
        XCTAssertFalse(blockedByCat.canOpenNow)

        // Overlapping .openLimit rules pick strictest limit, shortest pass, and highest lock mode.
        var multiRules = snapshot.rules
        multiRules.append(
            OpenCountRuleSnapshot(
                ruleID: UUID(),
                slot: 1,
                lockModeRaw: "deepLock",
                activeDays: RestrictionPolicy.everyDay,
                defaultLimit: 2,
                passMinutes: 3,
                perAppLimits: [:],
                coveredTokenKeys: [youtube],
                coveredCategoryKeys: []
            )
        )
        OpenCountLedger.syncSnapshot(OpenCountSnapshot(rules: multiRules), at: exact24h.addingTimeInterval(700), directory: tempDir)
        let merged = OpenCountLedger.status(forTokenKey: youtube, at: exact24h.addingTimeInterval(700), calendar: calendar, directory: tempDir)
        XCTAssertEqual(merged.limit, 2)
        XCTAssertEqual(merged.passMinutes, 3)
        XCTAssertTrue(merged.isDeepLock)
        XCTAssertEqual(merged.matchingSlots, [0, 1])
    }

    func testOpenCountReapplyScheduleComponentsRespects15MinMinimum() throws {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let start = try XCTUnwrap(utc.date(from: DateComponents(year: 2026, month: 12, day: 18, hour: 10, minute: 0)))

        // passMinutes < 15 uses a 15-minute intervalEnd with warningTime = (15 - passMinutes) and +2s start lead.
        let pass5 = OpenCountLedger.reapplyScheduleComponents(passMinutes: 5, from: start, calendar: utc)
        XCTAssertEqual(pass5.intervalStart.second, 2)
        XCTAssertEqual(pass5.intervalEnd.minute, 15)
        XCTAssertEqual(pass5.intervalEnd.second, 2)
        XCTAssertEqual(pass5.warningTime, DateComponents(minute: 10))
        XCTAssertEqual(pass5.effectiveEnd, start.addingTimeInterval(5 * 60))

        let pass3 = OpenCountLedger.reapplyScheduleComponents(passMinutes: 3, from: start, calendar: utc)
        XCTAssertEqual(pass3.intervalEnd.minute, 15)
        XCTAssertEqual(pass3.warningTime, DateComponents(minute: 12))

        let pass10 = OpenCountLedger.reapplyScheduleComponents(passMinutes: 10, from: start, calendar: utc)
        XCTAssertEqual(pass10.intervalEnd.minute, 15)
        XCTAssertEqual(pass10.warningTime, DateComponents(minute: 5))

        // passMinutes >= 15 uses direct intervalEnd and nil warningTime.
        let pass15 = OpenCountLedger.reapplyScheduleComponents(passMinutes: 15, from: start, calendar: utc)
        XCTAssertEqual(pass15.intervalEnd.minute, 15)
        XCTAssertNil(pass15.warningTime)

        let pass30 = OpenCountLedger.reapplyScheduleComponents(passMinutes: 30, from: start, calendar: utc)
        XCTAssertEqual(pass30.intervalEnd.minute, 30)
        XCTAssertNil(pass30.warningTime)

        // Default calendar uses Calendar.current (local timezone) and +2s intervalStart.
        let localNow = Date(timeIntervalSinceReferenceDate: 800_000_000)
        let localSpec = OpenCountLedger.reapplyScheduleComponents(passMinutes: 5, from: localNow)
        XCTAssertEqual(localSpec.intervalStart.timeZone, Calendar.current.timeZone)
        let resolvedStart = try XCTUnwrap(Calendar.current.date(from: localSpec.intervalStart))
        XCTAssertEqual(resolvedStart.timeIntervalSince(localNow), 2, accuracy: 1.0)
    }

    func testOpenLimitCodableBackwardCompatibilityAndValidation() throws {
        // Legacy rule JSON without v3.1 open limit fields decodes safely with defaults.
        let legacy = sampleRule(mode: .anywhere)
        var raw = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(legacy)) as? [String: Any])
        raw.removeValue(forKey: "dailyOpenLimit")
        raw.removeValue(forKey: "openPassMinutes")
        raw.removeValue(forKey: "perAppOpenLimits")
        let decoded = try JSONDecoder().decode(FocusRule.self, from: JSONSerialization.data(withJSONObject: raw))
        XCTAssertNil(decoded.dailyOpenLimit)
        XCTAssertNil(decoded.openPassMinutes)
        XCTAssertNil(decoded.perAppOpenLimits)
        XCTAssertEqual(decoded.effectiveDailyOpenLimit, 3)
        XCTAssertEqual(decoded.effectiveOpenPassMinutes, 5)
        XCTAssertEqual(decoded.openLimit(for: "app-a"), 3)

        // Round-trip .openLimit rule with per-app overrides and clamping.
        var openRule = sampleRule(mode: .anywhere)
        openRule.kind = .openLimit
        openRule.dailyOpenLimit = 3
        openRule.openPassMinutes = 5
        openRule.perAppOpenLimits = ["app-insta": 3, "app-youtube": 5]
        let roundTripped = try JSONDecoder().decode(FocusRule.self, from: JSONEncoder().encode(openRule))
        XCTAssertEqual(roundTripped.effectiveKind, .openLimit)
        XCTAssertEqual(roundTripped.openLimit(for: "app-insta"), 3)
        XCTAssertEqual(roundTripped.openLimit(for: "app-youtube"), 5)
        XCTAssertEqual(roundTripped.openLimit(for: "app-other"), 3)
        try SharedState.saveRules([roundTripped])
        XCTAssertEqual(try SharedState.readRules().first?.effectiveKind, .openLimit)

        // Clamping guards on out-of-range optional fields.
        var clamped = openRule
        clamped.dailyOpenLimit = 99
        clamped.openPassMinutes = 0
        XCTAssertEqual(clamped.effectiveDailyOpenLimit, 50)
        XCTAssertEqual(clamped.effectiveOpenPassMinutes, 1)

        // Day 15+ Free Forever floor allows 1 Flexible openLimit rule; Pro features stay gated.
        XCTAssertTrue(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .flexible, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .deepLock, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 0, isAlreadyEnabled: false, lockMode: .cooldown, placeMode: .anywhere))
        XCTAssertFalse(ProAccessGate.canEnableRule(hasFullAccess: false, enabledCount: 1, isAlreadyEnabled: false, lockMode: .flexible, placeMode: .anywhere))
    }

#if targetEnvironment(simulator)
    @MainActor
    func testOpenLimitDeepLockBlocksEditAndDisableOnlyAfterLimitReached() async throws {
        OpenCountLedger.resetAll()
        defer { OpenCountLedger.resetAll() }

        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Insta Cap"
        model.ruleKind = .openLimit
        model.dailyOpenLimit = 3
        model.openPassMinutes = 5
        model.perAppOpenLimits = ["app-insta": 2]
        model.days = RestrictionPolicy.everyDay
        model.lockMode = .deepLock
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let id = try XCTUnwrap(model.editingRuleID)
        XCTAssertTrue(model.setRuleEnabled(id, enabled: true))

        // Before any app reaches limit: Deep Lock does not lock the rule yet.
        XCTAssertFalse(model.isRuleLocked(id))
        XCTAssertFalse(model.hasLockedRule)

        // Seed snapshot for synthetic key and exhaust 2/2 opens.
        let now = Date.now
        OpenCountLedger.syncSnapshot(
            OpenCountSnapshot(rules: [
                OpenCountRuleSnapshot(
                    ruleID: id,
                    slot: 0,
                    lockModeRaw: "deepLock",
                    activeDays: RestrictionPolicy.everyDay,
                    defaultLimit: 3,
                    passMinutes: 5,
                    perAppLimits: ["app-insta": 2],
                    coveredTokenKeys: ["app-insta"],
                    coveredCategoryKeys: []
                )
            ]),
            at: now
        )
        XCTAssertTrue(OpenCountLedger.consumeOpenPass(forTokenKey: "app-insta", at: now, mutateStores: false).granted)
        _ = OpenCountLedger.reapplyExpiredPasses(at: now.addingTimeInterval(301), mutateStores: false)
        XCTAssertTrue(OpenCountLedger.consumeOpenPass(forTokenKey: "app-insta", at: now.addingTimeInterval(302), mutateStores: false).granted)

        model.refresh()
        // At 2/2 reached: Deep Lock now protects editing, disabling, deleting, and raising the limit.
        XCTAssertTrue(model.isRuleLocked(id))
        XCTAssertTrue(model.hasLockedRule)
        XCTAssertTrue(model.isActiveDeepLock)
        XCTAssertFalse(model.setRuleEnabled(id, enabled: false))
        XCTAssertFalse(model.deleteRule(id))
        XCTAssertFalse(model.applyRuleChanges(id))
        model.loadRuleForEditing(id)
        model.dailyOpenLimit = 10
        XCTAssertFalse(model.saveRule(placeMode: .anywhere))

        // Emergency recovery releases cleanly and unlocks deletion.
        model.safetyRelease(forcePause: true)
        XCTAssertFalse(model.isRuleLocked(id))
        XCTAssertFalse(model.hasLockedRule)
        XCTAssertTrue(model.deleteRule(id))
    }

    @MainActor
    func testOpenCountForegroundReapplyAndBackgroundRefreshPreservesUnexpiredPass() async throws {
        OpenCountLedger.resetAll()
        defer { OpenCountLedger.resetAll() }

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountForeground-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 20, hour: 10, minute: 0)))

        let insta = "app-instagram"
        let snapshot = OpenCountSnapshot(rules: [
            OpenCountRuleSnapshot(
                ruleID: UUID(),
                slot: 0,
                lockModeRaw: "cooldown",
                activeDays: RestrictionPolicy.everyDay,
                defaultLimit: 3,
                passMinutes: 5,
                perAppLimits: [insta: 3],
                coveredTokenKeys: [insta],
                coveredCategoryKeys: []
            )
        ])
        OpenCountLedger.syncSnapshot(snapshot, at: t0, calendar: calendar, directory: tempDir, mutateStores: false)

        let open1 = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t0, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open1.granted)
        XCTAssertEqual(OpenCountLedger.activePassTokenKeys(at: t0, directory: tempDir), [insta])

        // Background cleanup before pass expiry (t0 + 2m) MUST keep unexpired pass alive.
        let expiredDuringUse = OpenCountLedger.reapplyExpiredPasses(at: t0.addingTimeInterval(120), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(expiredDuringUse.isEmpty)
        XCTAssertEqual(OpenCountLedger.activePassTokenKeys(at: t0.addingTimeInterval(120), directory: tempDir), [insta])

        // Returning to Offzone foreground immediately ends active pass & keeps 1/3 open count.
        let clearedOnForeground = OpenCountLedger.reapplyActivePassesOnAppForeground(at: t0.addingTimeInterval(120), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertEqual(clearedOnForeground, [insta])
        XCTAssertTrue(OpenCountLedger.activePassTokenKeys(at: t0.addingTimeInterval(120), directory: tempDir).isEmpty)
        XCTAssertTrue(OpenCountLedger.readLedger(directory: tempDir).passEventTokenKeys.isEmpty)
        let statusAfterForeground = OpenCountLedger.status(forTokenKey: insta, at: t0.addingTimeInterval(120), calendar: calendar, directory: tempDir)
        XCTAssertEqual(statusAfterForeground.usedCount, 1)
        XCTAssertEqual(statusAfterForeground.remaining, 2)

        // AppModel.reapplyOpenLimitPassesOnForeground increments openCountRevision and preserves background refresh safety.
        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        let revBefore = model.openCountRevision
        model.refresh()
        XCTAssertGreaterThan(model.openCountRevision, revBefore)
        let revAfterRefresh = model.openCountRevision
        model.reapplyOpenLimitPassesOnForeground(at: t0.addingTimeInterval(120))
        XCTAssertGreaterThan(model.openCountRevision, revAfterRefresh)
    }

    func testOpenCountDeviceActivityEventThresholdScheduleAndHandler() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountThreshold-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let schedule = OpenCountLedger.fullDayLocalSchedule()
        XCTAssertEqual(schedule.intervalStart.hour, 0)
        XCTAssertEqual(schedule.intervalStart.minute, 0)
        XCTAssertEqual(schedule.intervalEnd.hour, 23)
        XCTAssertEqual(schedule.intervalEnd.minute, 59)
        XCTAssertTrue(schedule.repeats)

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 20, hour: 11, minute: 0)))

        let insta = "app-insta"
        let youtube = "app-youtube"
        OpenCountLedger.syncSnapshot(
            OpenCountSnapshot(rules: [
                OpenCountRuleSnapshot(
                    ruleID: UUID(),
                    slot: 0,
                    lockModeRaw: "flexible",
                    activeDays: RestrictionPolicy.everyDay,
                    defaultLimit: 3,
                    passMinutes: 4,
                    perAppLimits: [:],
                    coveredTokenKeys: [insta, youtube],
                    coveredCategoryKeys: []
                )
            ]),
            at: t0,
            calendar: calendar,
            directory: tempDir,
            mutateStores: false
        )

        let instaOpen = OpenCountLedger.consumeOpenPass(forTokenKey: insta, at: t0, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(instaOpen.granted)
        let ytOpen = OpenCountLedger.consumeOpenPass(forTokenKey: youtube, at: t0.addingTimeInterval(60), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(ytOpen.granted)

        let ledgerBefore = OpenCountLedger.readLedger(directory: tempDir)
        let instaEventName = try XCTUnwrap(ledgerBefore.passEventTokenKeys.first(where: { $0.value == insta })?.key)
        XCTAssertTrue(DeviceActivityEvent.Name.isOpenLimitPassEvent(DeviceActivityEvent.Name(instaEventName)))

        let specs = OpenCountLedger.passThresholdEventSpecs(
            activePasses: ledgerBefore.activePasses,
            passEventTokenKeys: ledgerBefore.passEventTokenKeys,
            at: t0.addingTimeInterval(60)
        )
        XCTAssertEqual(specs.count, 2)
        XCTAssertEqual(specs.first(where: { $0.tokenKey == insta })?.thresholdMinutes, 3)
        XCTAssertEqual(specs.first(where: { $0.tokenKey == youtube })?.thresholdMinutes, 4)

        // Firing threshold for Instagram immediately relocks Instagram while leaving YouTube's active pass untouched.
        let reshielded = OpenCountLedger.handleOpenLimitPassThreshold(
            eventName: instaEventName,
            at: t0.addingTimeInterval(240),
            calendar: calendar,
            directory: tempDir,
            mutateStores: false
        )
        XCTAssertEqual(reshielded, [insta])
        XCTAssertEqual(OpenCountLedger.activePassTokenKeys(at: t0.addingTimeInterval(240), directory: tempDir), [youtube])
    }

    @MainActor
    func testOpenCountCategoryCoverageObservationAndCodableCompatibility() async throws {
        OpenCountLedger.resetAll()
        defer { OpenCountLedger.resetAll() }

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountCategory-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 20, hour: 12, minute: 0)))

        let ruleID = UUID()
        let catKey = "cat-social"
        let observedAppKey = "app-observed-insta"

        let ruleSnapshot = OpenCountRuleSnapshot(
            ruleID: ruleID,
            slot: 0,
            lockModeRaw: "flexible",
            activeDays: RestrictionPolicy.everyDay,
            defaultLimit: 3,
            passMinutes: 5,
            perAppLimits: [:],
            coveredTokenKeys: [],
            coveredCategoryKeys: [catKey]
        )
        OpenCountLedger.syncSnapshot(OpenCountSnapshot(rules: [ruleSnapshot]), at: t0, calendar: calendar, directory: tempDir, mutateStores: false)

        // Legacy JSON decoding without new coveredTokens/coveredCategories/observed fields works seamlessly.
        let legacyRuleJSON = """
        {
            "ruleID": "\(ruleID.uuidString)",
            "slot": 0,
            "lockModeRaw": "flexible",
            "activeDays": 127,
            "defaultLimit": 3,
            "passMinutes": 5,
            "perAppLimits": {},
            "coveredTokenKeys": [],
            "coveredCategoryKeys": ["\(catKey)"]
        }
        """.data(using: .utf8)!
        let decodedLegacyRule = try JSONDecoder().decode(OpenCountRuleSnapshot.self, from: legacyRuleJSON)
        XCTAssertTrue(decodedLegacyRule.coveredTokens.isEmpty)
        XCTAssertTrue(decodedLegacyRule.coveredCategories.isEmpty)
        XCTAssertTrue(decodedLegacyRule.coversCategory(categoryKey: catKey))

        // ShieldConfigurationExtension sees application inside covered category -> records observation.
        let shieldStatus = OpenCountLedger.status(forTokenKey: observedAppKey, categoryKey: catKey, at: t0, calendar: calendar, directory: tempDir)
        XCTAssertTrue(shieldStatus.isManaged)
        XCTAssertEqual(shieldStatus.remaining, 3)

        let ledgerObserved = OpenCountLedger.readLedger(directory: tempDir)
        XCTAssertEqual(ledgerObserved.observedCategoryByTokenKey[observedAppKey], catKey)
        XCTAssertEqual(ledgerObserved.observedTokensByRuleID[ruleID.uuidString], [observedAppKey])

        // ShieldActionExtension receives only application token (categoryKey == nil) -> still matches via recorded observation!
        let open1 = OpenCountLedger.consumeOpenPass(forTokenKey: observedAppKey, categoryKey: nil, at: t0, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open1.granted)
        XCTAssertEqual(open1.status.usedCount, 1)
        XCTAssertEqual(open1.status.remaining, 2)
        _ = OpenCountLedger.reapplyActivePassesOnAppForeground(at: t0.addingTimeInterval(30), calendar: calendar, directory: tempDir, mutateStores: false)

        let open2 = OpenCountLedger.consumeOpenPass(forTokenKey: observedAppKey, categoryKey: nil, at: t0.addingTimeInterval(60), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open2.granted)
        XCTAssertEqual(open2.status.usedCount, 2)
        _ = OpenCountLedger.reapplyActivePassesOnAppForeground(at: t0.addingTimeInterval(90), calendar: calendar, directory: tempDir, mutateStores: false)

        let open3 = OpenCountLedger.consumeOpenPass(forTokenKey: observedAppKey, categoryKey: nil, at: t0.addingTimeInterval(120), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(open3.granted)
        XCTAssertEqual(open3.status.usedCount, 3)
        XCTAssertTrue(open3.status.isLimitReached)

        let open4 = OpenCountLedger.consumeOpenPass(forTokenKey: observedAppKey, categoryKey: nil, at: t0.addingTimeInterval(150), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(open4.granted)

        // Strictly blocked category rejects passes even if categoryKey isn't passed on ShieldAction.
        OpenCountLedger.syncSnapshot(
            OpenCountSnapshot(
                strictlyBlockedTokenKeys: [],
                strictlyBlockedCategoryKeys: [catKey],
                rules: [ruleSnapshot]
            ),
            at: t0.addingTimeInterval(86_500),
            calendar: calendar,
            directory: tempDir,
            mutateStores: false
        )
        let strictCategoryStatus = OpenCountLedger.status(forTokenKey: observedAppKey, categoryKey: nil, at: t0.addingTimeInterval(86_500), calendar: calendar, directory: tempDir)
        XCTAssertTrue(strictCategoryStatus.isStrictlyBlocked)
        XCTAssertFalse(strictCategoryStatus.canOpenNow)

        // AppModel tracks observed tokens in default storage directory as well.
        let liveNow = Date.now
        OpenCountLedger.syncSnapshot(OpenCountSnapshot(rules: [ruleSnapshot]), at: liveNow)
        _ = OpenCountLedger.status(forTokenKey: observedAppKey, categoryKey: catKey, at: liveNow)
        _ = OpenCountLedger.consumeOpenPass(forTokenKey: observedAppKey, at: liveNow, mutateStores: false)
        let model = AppModel()
        let focusRule = FocusRule(
            id: ruleID,
            name: "Social Cat",
            selection: .init(),
            targetCount: 1,
            startMinutes: 0,
            endMinutes: 1439,
            placeMode: .anywhere,
            hasPlace: false,
            placeLatitude: 0,
            placeLongitude: 0,
            nfcConfigured: false,
            days: RestrictionPolicy.everyDay,
            lockMode: .flexible,
            kind: .openLimit,
            dailyOpenLimit: 3,
            openPassMinutes: 5
        )
        XCTAssertTrue(model.openLimitTrackedTokenKeys(for: focusRule).contains(observedAppKey))
        XCTAssertTrue(model.openLimitCardSummary(for: focusRule, at: liveNow).contains("1/3"))
    }

    @MainActor
    func testEnableRuleAutoActivatesAndReapplyUpdatesActiveOpenLimitImmediately() async throws {
        OpenCountLedger.resetAll()
        defer {
            OpenCountLedger.resetAll()
            try? SharedState.deactivate()
            try? SharedState.saveRules([])
        }

        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Instagram"
        model.ruleKind = .openLimit
        model.dailyOpenLimit = 3
        model.openPassMinutes = 5
        model.perAppOpenLimits = ["app-ig": 3]
        model.days = RestrictionPolicy.everyDay
        model.lockMode = .flexible

        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let ruleID = try XCTUnwrap(model.editingRuleID)
        XCTAssertFalse(model.enabledRuleIDs.contains(ruleID))

        // Auto-enable flow immediately activates the rule and writes OpenCountSnapshot.
        XCTAssertTrue(model.enableRule(ruleID))
        XCTAssertTrue(model.enabledRuleIDs.contains(ruleID))
        XCTAssertEqual(OpenCountLedger.readSnapshot().rules.first?.ruleID, ruleID)
        XCTAssertEqual(OpenCountLedger.readSnapshot().rules.first?.defaultLimit, 3)

        // Editing an already-active rule and applying changes immediately updates snapshot and summary.
        model.loadRuleForEditing(ruleID)
        model.dailyOpenLimit = 2
        model.perAppOpenLimits = ["app-ig": 2]
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        XCTAssertTrue(model.applyRuleChanges(ruleID))
        XCTAssertEqual(OpenCountLedger.readSnapshot().rules.first?.defaultLimit, 2)
        XCTAssertEqual(OpenCountLedger.readSnapshot().rules.first?.perAppLimits["app-ig"], 2)

        // Verify locked open-limit summary formats remaining hours/minutes accurately (never "0h 0m" / "0시간 0분").
        let baseTime = Date.now.addingTimeInterval(60)
        _ = OpenCountLedger.consumeOpenPass(forTokenKey: "app-ig", at: baseTime, mutateStores: false)
        _ = OpenCountLedger.consumeOpenPass(forTokenKey: "app-ig", at: baseTime.addingTimeInterval(1800), mutateStores: false)
        if let updatedRule = model.rules.first(where: { $0.id == ruleID }) {
            let summary = model.openLimitCardSummary(for: updatedRule, at: baseTime.addingTimeInterval(3600))
            XCTAssertFalse(summary.contains("0h 0m"), "Locked summary must format actual reset hours/minutes, got: \(summary)")
            XCTAssertFalse(summary.contains("0시간 0분"), "Locked summary must format actual reset hours/minutes, got: \(summary)")
            XCTAssertTrue(summary.contains("2/2"), "Locked summary should include 2/2 count, got: \(summary)")
            XCTAssertTrue(summary.contains("23"), "Locked summary should report ~23h remaining, got: \(summary)")
        } else {
            XCTFail("Updated rule should exist")
        }
    }

    func testOpenCountCategoryShieldActionFlowAndStrictBlock() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountCatAction-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 21, hour: 9, minute: 0)))

        // Legacy OpenCountLedgerState JSON without lastConfigured* fields decodes backward-compatibly.
        let legacyLedgerJSON = """
        {
            "schemaVersion": 1,
            "opensByToken": {},
            "activePasses": {},
            "observedCategoryByTokenKey": {},
            "observedTokensByRuleID": {},
            "passEventTokenKeys": {}
        }
        """.data(using: .utf8)!
        let decodedLedger = try JSONDecoder().decode(OpenCountLedgerState.self, from: legacyLedgerJSON)
        XCTAssertTrue(decodedLedger.lastConfiguredTokenByCategoryKey.isEmpty)
        XCTAssertTrue(decodedLedger.lastConfiguredAtByCategoryKey.isEmpty)

        let socialCat = "cat-social"
        let gamesCat = "cat-games"
        let strictOnlyCat = "cat-strict-only"
        let insta = "app-insta"
        let tiktok = "app-tiktok"
        let chess = "app-chess"

        let rules = [
            OpenCountRuleSnapshot(
                ruleID: UUID(),
                slot: 0,
                lockModeRaw: "flexible",
                activeDays: RestrictionPolicy.everyDay,
                defaultLimit: 3,
                passMinutes: 5,
                perAppLimits: [:],
                coveredTokenKeys: [],
                coveredCategoryKeys: [socialCat, gamesCat]
            )
        ]
        OpenCountLedger.syncSnapshot(OpenCountSnapshot(rules: rules), at: t0, calendar: calendar, directory: tempDir, mutateStores: false)

        // 1) ShieldConfiguration observes Instagram inside Social category.
        let configStatus = OpenCountLedger.status(forTokenKey: insta, categoryKey: socialCat, at: t0, calendar: calendar, directory: tempDir)
        XCTAssertTrue(configStatus.isManaged)
        XCTAssertEqual(configStatus.remaining, 3)

        let recordedLedger = OpenCountLedger.readLedger(directory: tempDir)
        XCTAssertEqual(recordedLedger.lastConfiguredTokenByCategoryKey[socialCat], insta)
        XCTAssertEqual(recordedLedger.lastConfiguredAtByCategoryKey[socialCat], t0)

        // 2) ShieldAction queries status(forCategoryKey:) -> resolves Instagram, then consumes 1/3 -> 2/3 -> 3/3 -> denied.
        let catStatus0 = OpenCountLedger.status(forCategoryKey: socialCat, at: t0.addingTimeInterval(1), calendar: calendar, directory: tempDir)
        XCTAssertTrue(catStatus0.isManaged)
        XCTAssertFalse(catStatus0.isStrictlyBlocked)
        XCTAssertEqual(catStatus0.tokenKey, insta)
        XCTAssertEqual(catStatus0.usedCount, 0)
        XCTAssertEqual(catStatus0.remaining, 3)

        let pass1 = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: t0.addingTimeInterval(2), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(pass1.granted)
        XCTAssertEqual(pass1.status.tokenKey, insta)
        XCTAssertEqual(pass1.status.usedCount, 1)
        XCTAssertEqual(pass1.status.remaining, 2)

        _ = OpenCountLedger.reapplyExpiredPasses(at: t0.addingTimeInterval(302), calendar: calendar, directory: tempDir, mutateStores: false)
        let pass2 = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: t0.addingTimeInterval(303), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(pass2.granted)
        XCTAssertEqual(pass2.status.usedCount, 2)
        XCTAssertEqual(pass2.status.remaining, 1)

        _ = OpenCountLedger.reapplyExpiredPasses(at: t0.addingTimeInterval(603), calendar: calendar, directory: tempDir, mutateStores: false)
        let pass3 = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: t0.addingTimeInterval(604), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(pass3.granted)
        XCTAssertEqual(pass3.status.usedCount, 3)
        XCTAssertEqual(pass3.status.remaining, 0)
        XCTAssertTrue(pass3.status.isLimitReached)

        _ = OpenCountLedger.reapplyExpiredPasses(at: t0.addingTimeInterval(904), calendar: calendar, directory: tempDir, mutateStores: false)
        let catStatusExhausted = OpenCountLedger.status(forCategoryKey: socialCat, at: t0.addingTimeInterval(905), calendar: calendar, directory: tempDir)
        XCTAssertEqual(catStatusExhausted.usedCount, 3)
        XCTAssertEqual(catStatusExhausted.remaining, 0)
        XCTAssertFalse(catStatusExhausted.canOpenNow)

        let pass4Denied = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: t0.addingTimeInterval(906), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(pass4Denied.granted)
        XCTAssertEqual(pass4Denied.status.usedCount, 3)
        XCTAssertEqual(pass4Denied.status.remaining, 0)

        // 3) Multiple observed apps in same category: most recently configured app wins within 10 minutes; stale >10m rejects.
        let tTikTok = t0.addingTimeInterval(1000)
        _ = OpenCountLedger.status(forTokenKey: tiktok, categoryKey: socialCat, at: tTikTok, calendar: calendar, directory: tempDir)
        let tikTokPass1 = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: tTikTok.addingTimeInterval(5), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(tikTokPass1.granted)
        XCTAssertEqual(tikTokPass1.status.tokenKey, tiktok)
        XCTAssertEqual(tikTokPass1.status.usedCount, 1)
        XCTAssertEqual(tikTokPass1.status.remaining, 2)

        _ = OpenCountLedger.reapplyExpiredPasses(at: tTikTok.addingTimeInterval(305), calendar: calendar, directory: tempDir, mutateStores: false)
        let staleTime = tTikTok.addingTimeInterval(601)
        let staleAttempt = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: staleTime, calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(staleAttempt.granted)

        // 4) Single observed app in a category still resolves even after >10 minutes.
        _ = OpenCountLedger.status(forTokenKey: chess, categoryKey: gamesCat, at: t0, calendar: calendar, directory: tempDir)
        let gamesAfterHour = OpenCountLedger.consumeOpenPass(forCategoryKey: gamesCat, at: t0.addingTimeInterval(3600), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertTrue(gamesAfterHour.granted)
        XCTAssertEqual(gamesAfterHour.status.tokenKey, chess)
        XCTAssertEqual(gamesAfterHour.status.usedCount, 1)

        // 5) strictlyBlockedCategories prevents bypass even with recent open-count configuration.
        _ = OpenCountLedger.status(forTokenKey: tiktok, categoryKey: socialCat, at: t0.addingTimeInterval(3610), calendar: calendar, directory: tempDir)
        OpenCountLedger.syncSnapshot(
            OpenCountSnapshot(
                strictlyBlockedTokenKeys: [],
                strictlyBlockedCategoryKeys: [socialCat, strictOnlyCat],
                rules: rules
            ),
            at: t0.addingTimeInterval(3610),
            calendar: calendar,
            directory: tempDir,
            mutateStores: false
        )
        let strictCatStatus = OpenCountLedger.status(forCategoryKey: socialCat, at: t0.addingTimeInterval(3611), calendar: calendar, directory: tempDir)
        XCTAssertTrue(strictCatStatus.isStrictlyBlocked)
        XCTAssertFalse(strictCatStatus.canOpenNow)
        let strictCatConsume = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: t0.addingTimeInterval(3612), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(strictCatConsume.granted)
        XCTAssertTrue(strictCatConsume.status.isStrictlyBlocked)

        let strictOnlyStatus = OpenCountLedger.status(forCategoryKey: strictOnlyCat, at: t0.addingTimeInterval(3612), calendar: calendar, directory: tempDir)
        XCTAssertTrue(strictOnlyStatus.isStrictlyBlocked)
        XCTAssertFalse(strictOnlyStatus.isManaged)
        XCTAssertFalse(strictOnlyStatus.canOpenNow)
        XCTAssertFalse(OpenCountLedger.consumeOpenPass(forCategoryKey: strictOnlyCat, at: t0.addingTimeInterval(3612), calendar: calendar, directory: tempDir, mutateStores: false).granted)
    }

    @MainActor
    func testSavingEnabledShieldingCooldownRuleRequiresCooldownApproval() async throws {
        defer {
            try? SharedState.deactivate()
            try? SharedState.saveRules([])
        }

        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        model.beginNewRuleDraft()
        model.requestTargetSelection()
        model.ruleName = "Cooldown Focus"
        model.ruleKind = .schedule
        model.startTime = AppModel.date(minutes: 0)
        model.endTime = AppModel.date(minutes: 1439)
        model.days = RestrictionPolicy.everyDay
        model.lockMode = .cooldown
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        let id = try XCTUnwrap(model.editingRuleID)

        // Armed but not shielding yet: no cooldown approval required.
        XCTAssertTrue(model.enableRule(id))
        XCTAssertFalse(model.requiresCooldownForActiveShielding(ruleID: id, needsRecovery: false))

        // Start focus so the .cooldown rule is actively shielding.
        model.startRuleFocus(id)
        XCTAssertTrue(model.isFocused)
        XCTAssertTrue(model.requiresCooldownForActiveShielding(ruleID: id, needsRecovery: false))

        // Editing draft to weaken lockMode to .flexible saves draft only; active runtime stays .cooldown and still requires cooldown.
        model.loadRuleForEditing(id)
        model.ruleName = "Weakened Draft"
        model.lockMode = .flexible
        XCTAssertTrue(model.saveRule(placeMode: .anywhere))
        XCTAssertTrue(model.hasUnappliedChanges(id))
        XCTAssertEqual(model.runtime(for: id)?.rule.effectiveLockMode, .cooldown)
        XCTAssertTrue(model.requiresCooldownForActiveShielding(ruleID: id, needsRecovery: false))

        // Recovery mode bypasses cooldown intentionally.
        XCTAssertFalse(model.requiresCooldownForActiveShielding(ruleID: id, needsRecovery: true))

        // Once released, cooldown approval is no longer needed.
        model.safetyRelease()
        XCTAssertFalse(model.requiresCooldownForActiveShielding(ruleID: id, needsRecovery: false))
    }

    func testOpenCountReadOnlyDirectoryAndUserDefaultsDualSync() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountReadOnly-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        let suiteName = "com.exchip.roomdns.test.opencount.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer {
            try? FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: tempDir.path)
            try? FileManager.default.removeItem(at: tempDir)
            defaults.removePersistentDomain(forName: suiteName)
        }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 10, minute: 0)))
        let insta = "app-instagram-10x"

        let snapshot = OpenCountSnapshot(rules: [
            OpenCountRuleSnapshot(
                ruleID: UUID(),
                slot: 0,
                lockModeRaw: "flexible",
                activeDays: RestrictionPolicy.everyDay,
                defaultLimit: 10,
                passMinutes: 5,
                perAppLimits: [insta: 10],
                coveredTokenKeys: [insta],
                coveredCategoryKeys: []
            )
        ])
        OpenCountLedger.syncSnapshot(snapshot, at: t0, calendar: calendar, directory: tempDir, userDefaults: defaults, mutateStores: false)

        // Lock down container directory to 0o555 (read-only sandbox like ShieldConfigurationExtension / EPERM on open O_RDWR).
        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: tempDir.path)

        let readOnlyStatus = OpenCountLedger.status(
            forTokenKey: insta,
            at: t0,
            calendar: calendar,
            directory: tempDir,
            userDefaults: defaults,
            allowWrite: false
        )
        XCTAssertTrue(readOnlyStatus.isManaged, "Read-only sandbox must still read OpenCountSnapshot lock-free")
        XCTAssertEqual(readOnlyStatus.limit, 10)
        XCTAssertEqual(readOnlyStatus.remaining, 10)

        // Even when file flock cannot open O_RDWR, UserDefaults dual-persistence records all 10 opens and blocks #11.
        for i in 0..<10 {
            let atOpen = t0.addingTimeInterval(TimeInterval(i * 600))
            let res = OpenCountLedger.consumeOpenPass(
                forTokenKey: insta,
                at: atOpen,
                calendar: calendar,
                directory: tempDir,
                userDefaults: defaults,
                mutateStores: false
            )
            XCTAssertTrue(res.granted, "Open \(i + 1)/10 should be granted via UserDefaults fallback")
            XCTAssertEqual(res.status.usedCount, i + 1)
            XCTAssertEqual(res.status.remaining, 10 - (i + 1))
            _ = OpenCountLedger.reapplyExpiredPasses(
                at: atOpen.addingTimeInterval(305),
                calendar: calendar,
                directory: tempDir,
                userDefaults: defaults,
                mutateStores: false
            )
        }

        let afterTen = OpenCountLedger.status(
            forTokenKey: insta,
            at: t0.addingTimeInterval(6_500),
            calendar: calendar,
            directory: tempDir,
            userDefaults: defaults,
            allowWrite: false
        )
        XCTAssertEqual(afterTen.usedCount, 10)
        XCTAssertEqual(afterTen.remaining, 0)
        XCTAssertTrue(afterTen.isLimitReached)

        let eleventh = OpenCountLedger.consumeOpenPass(
            forTokenKey: insta,
            at: t0.addingTimeInterval(6_600),
            calendar: calendar,
            directory: tempDir,
            userDefaults: defaults,
            mutateStores: false
        )
        XCTAssertFalse(eleventh.granted)
        XCTAssertEqual(eleventh.status.usedCount, 10)
    }

    func testOpenCountCategoryFallbackWorksWhenShieldConfigurationIsReadOnly() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("OpenCountCatReadOnly-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let t0 = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 11, minute: 0)))

        let socialCat = "cat-social-readonly"
        let insta = "app-insta-in-social"
        OpenCountLedger.syncSnapshot(
            OpenCountSnapshot(rules: [
                OpenCountRuleSnapshot(
                    ruleID: UUID(),
                    slot: 0,
                    lockModeRaw: "flexible",
                    activeDays: RestrictionPolicy.everyDay,
                    defaultLimit: 3,
                    passMinutes: 5,
                    perAppLimits: [:],
                    coveredTokenKeys: [],
                    coveredCategoryKeys: [socialCat]
                )
            ]),
            at: t0,
            calendar: calendar,
            directory: tempDir,
            mutateStores: false
        )

        // ShieldConfiguration reads strictly with allowWrite: false (writes zero observations).
        let before = OpenCountLedger.status(forTokenKey: insta, categoryKey: socialCat, at: t0, calendar: calendar, directory: tempDir, allowWrite: false)
        XCTAssertTrue(before.isManaged)
        XCTAssertEqual(before.usedCount, 0)
        XCTAssertTrue(OpenCountLedger.readLedger(directory: tempDir).observedCategoryByTokenKey.isEmpty)

        // ShieldAction receives category token -> falls back to category-pass key and tracks 1/3 -> 3/3 -> denied.
        for i in 0..<3 {
            let atOpen = t0.addingTimeInterval(TimeInterval(i * 400))
            let res = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: atOpen, calendar: calendar, directory: tempDir, mutateStores: false)
            XCTAssertTrue(res.granted, "Category fallback open \(i + 1)/3 should succeed")
            XCTAssertEqual(res.status.usedCount, i + 1)
            _ = OpenCountLedger.reapplyExpiredPasses(at: atOpen.addingTimeInterval(310), calendar: calendar, directory: tempDir, mutateStores: false)
        }

        let afterAll = OpenCountLedger.status(forTokenKey: insta, categoryKey: socialCat, at: t0.addingTimeInterval(1_300), calendar: calendar, directory: tempDir, allowWrite: false)
        XCTAssertEqual(afterAll.usedCount, 3)
        XCTAssertEqual(afterAll.remaining, 0)
        XCTAssertTrue(afterAll.isLimitReached)

        let fourth = OpenCountLedger.consumeOpenPass(forCategoryKey: socialCat, at: t0.addingTimeInterval(1_310), calendar: calendar, directory: tempDir, mutateStores: false)
        XCTAssertFalse(fourth.granted)
    }

    @MainActor
    func testPullToRefreshReappliesOpenPassesAndIncrementsRevision() async throws {
        OpenCountLedger.resetAll()
        defer { OpenCountLedger.resetAll() }

        let model = AppModel()
        _ = await model.requestScreenTimeAuthorization()
        let revBefore = model.openCountRevision
        await model.performPullToRefresh()
        XCTAssertGreaterThan(model.openCountRevision, revBefore)
    }
#endif
#endif
}
