import Combine
import CoreLocation
import DeviceActivity
import FamilyControls
import FirebaseAnalytics
import FirebaseCore
import Foundation
import SwiftUI
import UIKit
import UserNotifications

func roomString(_ key: String, _ arguments: CVarArg...) -> String {
    let format = Bundle.main.localizedString(forKey: key, value: key, table: nil)
    return String(format: format, locale: .current, arguments: arguments)
}

@MainActor
enum RoomHaptics {
    static func selection() {
        let generator = UISelectionFeedbackGenerator()
        generator.selectionChanged()
    }

    static func focusStarted() {
        let generator = UIImpactFeedbackGenerator(style: .medium)
        generator.impactOccurred()
    }

    static func success() {
        let generator = UINotificationFeedbackGenerator()
        generator.notificationOccurred(.success)
    }

    static func warning() {
        let generator = UINotificationFeedbackGenerator()
        generator.notificationOccurred(.warning)
    }
}

@MainActor
final class AppModel: NSObject, ObservableObject {
    static let shared = AppModel()
    @Published var selection: FamilyActivitySelection
    @Published var startTime: Date
    @Published var endTime: Date
    @Published var days: Int
    @Published var ruleName: String
    @Published private(set) var rules: [FocusRule]
    @Published private(set) var activeRuleID: UUID?
    @Published private(set) var editingRuleID: UUID?
    @Published private(set) var draftHasPlace: Bool
    @Published private(set) var draftPlaceCoordinate: CLLocationCoordinate2D?
    @Published private(set) var isCheckingPlace = false
    @Published var lockMode: FocusLockMode = .deepLock
    @Published var preventAppRemoval = false
    @Published var isPickerPresented = false
    @Published private(set) var screenTimeStatus = AuthorizationCenter.shared.authorizationStatus
    @Published private(set) var locationStatus = CLAuthorizationStatus.notDetermined
    @Published private(set) var hasPreciseLocation = false
    @Published private(set) var isFocused = false
    @Published var quickSelection = QuickFocus.selection { didSet { QuickFocus.selection = quickSelection } }
    @Published var quickLockMode = QuickFocus.lockMode { didSet { QuickFocus.lockMode = quickLockMode } }
    @Published var isQuickPickerPresented = false
    @Published private(set) var quickStartedAt = QuickFocus.startedAt
    @Published private(set) var quickEndsAt = QuickFocus.endsAt
    @Published private(set) var focusStats = FocusStatsStore.snapshot()
    @Published private(set) var placeMonitoringNeedsAttention = false
    @Published private(set) var notificationStatus: UNAuthorizationStatus = .notDetermined
    @Published private(set) var zoneNotificationsEnabled = SharedState.defaults.bool(forKey: RestrictionNotifications.enabledKey)
#if targetEnvironment(simulator)
    @Published private var simulatorScreenTimeAuthorized: Bool
    @Published private var simulatorSelectionCount: Int
    @Published private var simulatorQuickCount = 0
#endif
    @Published private(set) var errorMessage: String?
    @Published private(set) var message = "" {
        didSet { errorMessage = nil }
    }

    func clearError() {
        errorMessage = nil
    }

    private func reportError(_ text: String) {
        message = text
        errorMessage = text
    }

    private let locationManager = CLLocationManager()
    private var locationServiceSession: CLServiceSession?
    private var locationDiagnosticTask: Task<Void, Never>?
    private var placeMonitor: CLMonitor?
    private var monitoredPlaceIdentifier: String?
    private var placeMonitorTask: Task<Void, Never>?
    private var scheduleRefreshTask: Task<Void, Never>?
    private var lockRetryTask: Task<Void, Never>?
    private var quickEndTask: Task<Void, Never>?
    private var screenTimeStatusCancellable: AnyCancellable?
    private var locationCheckGeneration: UUID?
    private var pendingStartGeneration: UUID?
    private var retriedArrivalSample = false
    private var retriedPlaceCapture = false
    private var locationCheckTask: Task<Void, Never>?
    private var monitorDiagnosticActive = false
    private var locationAutomationReady = false
    private var openingPlaceMonitor = false
    private var pendingPlaceReplacement = false
    private var awaitingPlaceAuthorization = false
    private var captureCurrentLocation = false
    private var requestedAlwaysThisRun = false

    override init() {
        let state = SharedState.runtime
        let savedRules = SharedState.rules
        let active = state.rule
        selection = active?.selection ?? FamilyActivitySelection()
        startTime = Self.date(minutes: active?.startMinutes ?? 540)
        endTime = Self.date(minutes: active?.endMinutes ?? 1080)
        days = active?.activeDays ?? RestrictionPolicy.everyDay
        ruleName = active?.name ?? roomString("My time")
        rules = savedRules
        activeRuleID = active?.id
        editingRuleID = active?.id
        draftHasPlace = active?.hasPlace ?? false
        draftPlaceCoordinate = active.flatMap { rule in
            rule.hasPlace ? CLLocationCoordinate2D(latitude: rule.placeLatitude, longitude: rule.placeLongitude) : nil
        }
        lockMode = active?.effectiveLockMode ?? .deepLock
        preventAppRemoval = active?.preventAppRemoval == true
#if targetEnvironment(simulator)
        simulatorScreenTimeAuthorized = state.enabled || !savedRules.isEmpty
        simulatorSelectionCount = active?.targetCount ?? 0
#endif
        super.init()

        UNUserNotificationCenter.current().delegate = RestrictionNotifications.shared
        locationManager.delegate = self
        locationManager.desiredAccuracy = kCLLocationAccuracyBest
        locationStatus = locationManager.authorizationStatus
        hasPreciseLocation = locationManager.accuracyAuthorization == .fullAccuracy
        screenTimeStatusCancellable = AuthorizationCenter.shared.$authorizationStatus
            .receive(on: DispatchQueue.main)
            .sink { [weak self] status in
                guard let self, self.screenTimeStatus != status else { return }
                self.screenTimeStatus = status
                self.refresh()
            }
        refresh()
    }

    deinit {
        locationManager.delegate = nil
        screenTimeStatusCancellable?.cancel()
        locationDiagnosticTask?.cancel()
        locationServiceSession?.invalidate()
        placeMonitorTask?.cancel()
        scheduleRefreshTask?.cancel()
        lockRetryTask?.cancel()
        quickEndTask?.cancel()
        locationCheckTask?.cancel()
    }

    var screenTimeAuthorized: Bool {
#if targetEnvironment(simulator)
        if simulatorScreenTimeAuthorized { return true }
#endif
        if screenTimeStatus == .approved { return true }
        if #available(iOS 26.4, *), screenTimeStatus == .approvedWithDataAccess { return true }
        return false
    }

    var selectionCount: Int {
        let actualCount = selection.applicationTokens.count
            + selection.categoryTokens.count
            + selection.webDomainTokens.count
#if targetEnvironment(simulator)
        return actualCount == 0 ? simulatorSelectionCount : actualCount
#else
        return actualCount
#endif
    }

    var activeRule: FocusRule? { SharedState.appliedRule }

    var activeSessionLockMode: FocusLockMode? {
        if quickEndsAt != nil { return QuickFocus.lockMode }
        if isFocused { return activeRule?.effectiveLockMode }
        return nil
    }

    var isActiveDeepLock: Bool {
        activeSessionLockMode == .deepLock
            && screenTimeAuthorized
            && !SharedState.rulesStorageError
            && !placeMonitoringNeedsAttention
    }

    var activeCooldownSeconds: Int {
        activeSessionLockMode == .cooldown ? FocusLockMode.cooldownSeconds : 0
    }

    func isRuleLocked(_ id: UUID) -> Bool {
        isFocused
            && activeRuleID == id
            && activeRule?.effectiveLockMode == .deepLock
            && screenTimeAuthorized
            && !SharedState.rulesStorageError
            && !placeMonitoringNeedsAttention
    }

    var activeRuleSessionInterval: (start: Date, end: Date)? {
        guard isFocused,
              let rule = activeRule,
              let occurrence = SharedState.runtime.placeFocusOccurrenceStart,
              let end = RestrictionPolicy.nextScheduleEnd(after: occurrence, endMinutes: rule.endMinutes)
        else { return nil }
        return (occurrence, end)
    }

    func hasUnappliedChanges(_ id: UUID) -> Bool {
        guard let saved = rules.first(where: { $0.id == id }), let applied = activeRule, applied.id == id else { return false }
        return saved.name != applied.name || saved.startMinutes != applied.startMinutes
            || saved.endMinutes != applied.endMinutes || saved.activeDays != applied.activeDays
            || saved.placeMode != applied.placeMode
            || saved.hasPlace != applied.hasPlace || saved.placeLatitude != applied.placeLatitude
            || saved.placeLongitude != applied.placeLongitude
            || saved.selection.applicationTokens != applied.selection.applicationTokens
            || saved.selection.categoryTokens != applied.selection.categoryTokens
            || saved.selection.webDomainTokens != applied.selection.webDomainTokens
            || saved.targetCount != applied.targetCount
            || (saved.preventAppRemoval == true) != (applied.preventAppRemoval == true)
            || saved.effectiveLockMode != applied.effectiveLockMode
    }

    var currentStatusDetail: String? {
        let state = SharedState.runtime
        guard state.enabled, !state.recoveryPaused, let rule = state.rule else { return nil }
        if let until = state.safetyReleaseUntil, until > .now {
            return rule.placeMode != .nfc
                ? roomString("Until %@", until.formatted(date: .abbreviated, time: .shortened))
                : nil
        }
        if !RestrictionPolicy.isScheduleActive(at: .now, rule: rule) {
            guard let next = RestrictionPolicy.nextScheduleStart(after: .now, rule: rule) else { return nil }
            let time = next.formatted(date: .omitted, time: .shortened)
            return Calendar.current.isDateInToday(next)
                ? roomString("Starts at %@", time)
                : roomString("Starts %@ at %@", next.formatted(.dateTime.weekday(.wide)), time)
        }
        return isFocused
            ? roomString("Until %@", Self.date(minutes: rule.endMinutes).formatted(date: .omitted, time: .shortened))
            : nil
    }

    var safetyReleaseDescription: String? {
        var lines: [String] = []
        if !SharedState.ruleEnabled || !SharedState.scheduleActive || !screenTimeAuthorized
            || placeMonitoringNeedsAttention || SharedState.rulesStorageError {
            lines.append(roomString("Rules will pause until you activate them again."))
        }
        if activeRule?.preventAppRemoval == true {
            lines.append(roomString("This also removes this rule’s app deletion restriction."))
        }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }

    var unlockSessionID: String? {
        let state = SharedState.runtime
        guard isFocused, state.enabled, !state.recoveryPaused, let rule = state.rule,
              let occurrence = RestrictionPolicy.scheduleOccurrenceStart(
                at: .now, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes, days: rule.activeDays)
        else { return nil }
        return RestrictionPolicy.unlockSessionID(generation: state.generation, occurrenceStart: occurrence)
    }

    func requestTargetSelection() {
#if targetEnvironment(simulator)
        simulatorSelectionCount = 3
        message = roomString("Selected three demo items for Simulator.")
#else
        isPickerPresented = true
#endif
    }

    var placeConfigured: Bool { draftHasPlace }
    var hasRequiredLocationPermission: Bool {
        locationStatus == .authorizedAlways && hasPreciseLocation
    }
    var gpsPlaceReady: Bool {
#if targetEnvironment(simulator)
        placeConfigured
#else
        placeConfigured && hasRequiredLocationPermission
#endif
    }
    var gpsNeedsSettings: Bool {
#if targetEnvironment(simulator)
        false
#else
        let authorized = locationStatus == .authorizedWhenInUse || locationStatus == .authorizedAlways
        return locationStatus == .denied
            || locationStatus == .restricted
            || (authorized && !hasPreciseLocation)
            || (placeConfigured && locationStatus == .authorizedWhenInUse && requestedAlwaysThisRun)
#endif
    }

    var screenTimeStatusText: String {
        switch screenTimeStatus {
        case .approved: return roomString("Approved")
        case .denied: return roomString("Approval needed")
        case .notDetermined: return roomString("Not connected yet")
        default: return screenTimeAuthorized ? roomString("Approved") : roomString("Check status")
        }
    }

    var currentStatusTitle: String {
        if SharedState.rulesStorageError { return roomString("Check your rules") }
        let state = SharedState.runtime
        if !screenTimeAuthorized { return roomString("Setup needed") }
        // A paused runtime with no applied rule is just an empty home, not a user pause.
        if state.recoveryPaused && state.rule != nil { return roomString("Paused") }
        if isFocused { return roomString("In focus") }
        if state.safetyReleaseUntil.map({ $0 > Date.now }) ?? false { return roomString("Access restored") }
        if !state.enabled { return rules.isEmpty ? roomString("Create your first rule") : roomString("Ready when you are") }
        let placeMode = state.rule?.placeMode ?? .gps
        if placeMode == .gps && placeMonitoringNeedsAttention { return roomString("Check Location Settings") }
        let scheduleActive = state.rule.map { RestrictionPolicy.isScheduleActive(at: .now, rule: $0) } ?? false
        if !scheduleActive { return roomString("Scheduled") }
        if placeMode == .gps && !state.insidePlace { return roomString("Check your location") }
        return roomString("Ready")
    }

    func requestScreenTimeAuthorization() async -> Bool {
#if targetEnvironment(simulator)
        simulatorScreenTimeAuthorized = true
        message = roomString("Screen Time isn't available in Simulator, but you can preview the onboarding flow.")
        return true
#else
        do {
            try await AuthorizationCenter.shared.requestAuthorization(for: .individual)
            message = roomString("Screen Time is connected.")
        } catch {
            reportError(Self.localizedScreenTimeError(error))
        }
        refresh()
        return screenTimeAuthorized
#endif
    }

    var notificationStatusText: String {
        guard zoneNotificationsEnabled else { return roomString("Off") }
        switch notificationStatus {
        case .authorized, .provisional, .ephemeral: return roomString("On")
        case .denied: return roomString("Allow in Settings")
        case .notDetermined: return roomString("Permission needed")
        @unknown default: return roomString("Check notification settings")
        }
    }

    func refreshNotificationSettings() async {
        notificationStatus = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }

    /// Shared permission request. Trial opt-in must not turn on zone event notifications.
    static func requestNotificationAuthorization() async throws -> Bool {
        let center = UNUserNotificationCenter.current()
        let status = await center.notificationSettings().authorizationStatus
        switch status {
        case .authorized, .provisional, .ephemeral: return true
        case .denied: return false
        case .notDetermined: return try await center.requestAuthorization(options: [.alert, .sound])
        @unknown default: return false
        }
    }

    func setZoneNotificationsEnabled(_ enabled: Bool) async {
        zoneNotificationsEnabled = enabled
        SharedState.defaults.set(enabled, forKey: RestrictionNotifications.enabledKey)
        if enabled {
            do {
                _ = try await Self.requestNotificationAuthorization()
            } catch { reportError(roomString("Couldn't enable notifications. Check Notification Settings and try again.")) }
        } else {
            await clearDeliveredZoneNotifications()
        }
        await refreshNotificationSettings()
    }

    private func clearDeliveredZoneNotifications() async {
        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests()
        center.removePendingNotificationRequests(withIdentifiers: pending.map(\.identifier).filter { $0.hasPrefix("roomdns.event.") })
        let delivered = await center.deliveredNotifications()
        center.removeDeliveredNotifications(withIdentifiers: delivered.map(\.request.identifier).filter { $0.hasPrefix("roomdns.event.") })
    }

    func requestCurrentPlace() {
        cancelArrivalCheck()
        awaitingPlaceAuthorization = true
        captureCurrentLocation = true
        retriedPlaceCapture = false
        message = roomString("Checking your current location.")

        switch locationManager.authorizationStatus {
        case .notDetermined:
            locationManager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse:
            requestAlwaysIfNeeded()
            locationManager.requestLocation()
        case .authorizedAlways:
            ensureAlwaysLocationSession()
            locationManager.requestLocation()
        case .denied, .restricted:
            awaitingPlaceAuthorization = false
            captureCurrentLocation = false
            reportError(roomString("Choose Always in Location Settings so Offzone can notice when you arrive and leave."))
        @unknown default:
            awaitingPlaceAuthorization = false
            captureCurrentLocation = false
            reportError(roomString("Couldn't check Location access."))
        }
        refresh()
    }

    func selectPlace(_ coordinate: CLLocationCoordinate2D) {
        guard CLLocationCoordinate2DIsValid(coordinate) else { return }
        cancelPlaceLookup()
        draftPlaceCoordinate = coordinate
        draftHasPlace = true
        message = roomString("Place selected. Save this rule, then activate it from Home.")
    }

    func requestPlaceAuthorization() {
        awaitingPlaceAuthorization = true
        captureCurrentLocation = false

        switch locationManager.authorizationStatus {
        case .notDetermined:
            locationManager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse:
            requestAlwaysIfNeeded()
        case .authorizedAlways:
            awaitingPlaceAuthorization = false
            ensureAlwaysLocationSession()
        case .denied, .restricted:
            awaitingPlaceAuthorization = false
            reportError(roomString("Choose Always in Location Settings so Offzone can notice when you arrive and leave."))
        @unknown default:
            awaitingPlaceAuthorization = false
            reportError(roomString("Couldn't check Location access."))
        }
        refresh()
    }

    @discardableResult
    func saveRule(placeMode: PlaceMode) -> Bool {
        guard selectionCount > 0 else {
            reportError(roomString("Choose at least one app, category, or website."))
            return false
        }
        guard placeMode == .anywhere || (placeMode == .gps && draftHasPlace) else {
            reportError(roomString("Choose a place before saving this rule."))
            return false
        }
        let start = Self.minutes(from: startTime)
        let end = Self.minutes(from: endTime)
        guard RestrictionPolicy.intervalMinutes(start: start, end: end) >= 15 else {
            reportError(roomString("Choose a schedule of at least 15 minutes."))
            return false
        }
        guard (1...RestrictionPolicy.everyDay).contains(days) else {
            reportError(roomString("Choose at least one day."))
            return false
        }
        let name = ruleName.trimmingCharacters(in: .whitespacesAndNewlines)
        let rule = FocusRule(
            id: editingRuleID ?? UUID(), name: name.isEmpty ? roomString("My time") : name,
            selection: selection, targetCount: selectionCount,
            startMinutes: start, endMinutes: end, placeMode: placeMode,
            hasPlace: placeMode == .gps && draftHasPlace,
            placeLatitude: draftPlaceCoordinate?.latitude ?? 0,
            placeLongitude: draftPlaceCoordinate?.longitude ?? 0,
            nfcConfigured: false,
            preventAppRemoval: preventAppRemoval,
            days: days,
            lockMode: lockMode)
        do {
            var updated = try SharedState.readRules()
            if let index = updated.firstIndex(where: { $0.id == rule.id }) { updated[index] = rule }
            else { updated.append(rule) }
            try SharedState.saveRules(updated)
            rules = updated
            editingRuleID = rule.id
            ruleName = rule.name
            RoomHaptics.success()
            message = roomString("Saved. Activate the rule to apply it. Your current session has not changed.")
            return true
        } catch {
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not save the rule. Please try again."))
            return false
        }
    }

    @discardableResult
    func deleteRule(_ id: UUID) -> Bool {
        if isRuleLocked(id) {
            RoomHaptics.warning()
            reportError(roomString("lock_mode_active_edit_blocked"))
            return false
        }
        do {
            let updated = try SharedState.readRules().filter { $0.id != id }
            if activeRuleID == id {
                cancelArrivalCheck()
                try SharedState.deactivate()
                DeviceActivityCenter().stopMonitoring([.roomDNS])
                stopLocationAutomation(forceCleanup: true)
                Task { [weak self] in await self?.clearDeliveredZoneNotifications() }
            }
            try SharedState.saveRules(updated)
            rules = updated
            if editingRuleID == id { beginNewRuleDraft() }
            refresh()
            message = roomString("Rule deleted. No other rule was activated.")
            return true
        } catch {
            SharedState.clearRestrictions()
            refresh()
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not delete the rule. Please try again."))
            return false
        }
    }

    func resetRuleDraft() {
        cancelArrivalCheck()
        clearError()
        guard let activeRule else { beginNewRuleDraft(); return }
        loadDraft(activeRule)
        message = roomString("Choose a place and schedule, then start focus when you arrive.")
        refresh()
    }

    func beginNewRuleDraft() {
        cancelArrivalCheck()
        cancelPlaceLookup()
        clearError()
        let activeRule = rules.first { $0.id == activeRuleID }
        editingRuleID = nil
        ruleName = roomString("New focus")
        selection = activeRule?.selection ?? FamilyActivitySelection()
        startTime = Self.date(minutes: activeRule?.startMinutes ?? 9 * 60)
        endTime = Self.date(minutes: activeRule?.endMinutes ?? 18 * 60)
        days = activeRule?.activeDays ?? RestrictionPolicy.everyDay
        draftHasPlace = false
        draftPlaceCoordinate = nil
        lockMode = .deepLock
        preventAppRemoval = false
#if targetEnvironment(simulator)
        simulatorSelectionCount = activeRule?.targetCount ?? 0
#endif
    }

    func loadRuleForEditing(_ id: UUID) {
        cancelArrivalCheck()
        clearError()
        guard let rule = rules.first(where: { $0.id == id }) else { return }
        loadDraft(rule)
    }

    @discardableResult
    func activateRule(_ id: UUID) -> Bool {
        guard let rule = rules.first(where: { $0.id == id }) else { return false }
        guard rule.placeMode == .anywhere || (rule.placeMode == .gps && rule.hasPlace) else {
            reportError(roomString("Choose a place for this saved rule before activating it."))
            return false
        }
        screenTimeStatus = AuthorizationCenter.shared.authorizationStatus
        guard screenTimeAuthorized else {
            reportError(roomString("Allow Screen Time before activating this rule."))
            return false
        }
#if !targetEnvironment(simulator)
        guard rule.placeMode != .gps || (rule.hasPlace
            && locationManager.authorizationStatus == .authorizedAlways
            && locationManager.accuracyAuthorization == .fullAccuracy) else {
            reportError(roomString("GPS rules need Always and Precise Location permissions."))
            return false
        }
#endif
        let previous: RuntimeState
        do { previous = try SharedState.readRuntime(); _ = try SharedState.readRules() }
        catch {
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not activate the rule. Check Screen Time and try again."))
            return false
        }
        do {
            try registerSchedule(for: rule)
            cancelArrivalCheck()
            try SharedState.activate(rule)
            loadDraft(rule)
            refresh()
            if rule.placeMode == .gps {
                startPlaceMonitoring(replacingSavedCondition: true)
                checkPlaceArrival()
                message = roomString("Rule ready. Check your location, then tap Start focus.")
            } else {
                message = roomString("Rule ready. Tap Start focus when you are ready.")
            }
            // Successful rule activation, not proof that a focus session completed.
            if FirebaseApp.app() != nil { Analytics.logEvent("rule_activated", parameters: nil) }
            return true
        } catch {
            // Restore the previous OS schedule if publishing the new configuration failed.
            var restored = true
            if previous.enabled, let oldRule = previous.rule {
                do { try registerSchedule(for: oldRule) }
                catch { restored = false }
            } else { DeviceActivityCenter().stopMonitoring([.roomDNS]) }
            if restored { refresh() }
            else {
                try? SharedState.restoreAccess(pause: true)
                SharedState.clearRestrictions()
                isFocused = false
            }
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not activate the rule. Check Screen Time and try again."))
            return false
        }
    }

    /// Arms the saved rule when finishing Pro purchase if no rule is currently active.
    @discardableResult
    func autoArmSavedRuleIfNeeded() -> Bool {
        guard !SharedState.ruleEnabled else { return false }
        guard let rule = rules.first(where: { $0.id == editingRuleID }) ?? rules.first else { return false }
        screenTimeStatus = AuthorizationCenter.shared.authorizationStatus
        guard screenTimeAuthorized else { return false }
        guard rule.placeMode == .anywhere || (rule.placeMode == .gps && rule.hasPlace) else { return false }
#if !targetEnvironment(simulator)
        if rule.placeMode == .gps {
            guard locationManager.authorizationStatus == .authorizedAlways,
                  locationManager.accuracyAuthorization == .fullAccuracy else { return false }
        }
#endif
        return activateRule(rule.id)
    }

    private func registerSchedule(for rule: FocusRule) throws {
#if !targetEnvironment(simulator)
        // Leave calendar/timeZone unset so repeating schedules follow local time across timezone travel.
        let start = DateComponents(hour: rule.startMinutes / 60, minute: rule.startMinutes % 60)
        let end = DateComponents(hour: rule.endMinutes / 60, minute: rule.endMinutes % 60)
        try DeviceActivityCenter().startMonitoring(.roomDNS, during: DeviceActivitySchedule(
            intervalStart: start, intervalEnd: end, repeats: true))
#endif
    }

    private func ensureScheduleRegistered(for rule: FocusRule) {
#if !targetEnvironment(simulator)
        let existing = DeviceActivityCenter().schedule(for: .roomDNS)
        let expectedStartHour = rule.startMinutes / 60
        let expectedStartMinute = rule.startMinutes % 60
        let expectedEndHour = rule.endMinutes / 60
        let expectedEndMinute = rule.endMinutes % 60
        let matches = existing?.intervalStart.hour == expectedStartHour
            && existing?.intervalStart.minute == expectedStartMinute
            && existing?.intervalEnd.hour == expectedEndHour
            && existing?.intervalEnd.minute == expectedEndMinute
            && existing?.intervalStart.timeZone == nil
            && existing?.intervalEnd.timeZone == nil
            && existing?.repeats == true
        if !matches {
            try? registerSchedule(for: rule)
        }
#endif
    }

    private func loadDraft(_ rule: FocusRule) {
        cancelPlaceLookup()
        editingRuleID = rule.id
        ruleName = rule.name
        selection = rule.selection
        startTime = Self.date(minutes: rule.startMinutes)
        endTime = Self.date(minutes: rule.endMinutes)
        days = rule.activeDays
        draftHasPlace = rule.hasPlace
        draftPlaceCoordinate = rule.hasPlace
            ? CLLocationCoordinate2D(latitude: rule.placeLatitude, longitude: rule.placeLongitude)
            : nil
        lockMode = rule.effectiveLockMode
        preventAppRemoval = rule.preventAppRemoval == true
#if targetEnvironment(simulator)
        simulatorSelectionCount = rule.targetCount
#endif
    }

    private func cancelPlaceLookup() {
        awaitingPlaceAuthorization = false
        captureCurrentLocation = false
    }

    var canStartPlaceFocus: Bool {
        let state = SharedState.runtime
        let scheduleActive = state.rule.map { RestrictionPolicy.isScheduleActive(at: .now, rule: $0) } ?? false
        return Self.canRequestPlaceFocus(state: state, isChecking: isCheckingPlace,
            isFocused: isFocused || quickEndsAt != nil, screenTimeAuthorized: screenTimeAuthorized,
            monitoringNeedsAttention: placeMonitoringNeedsAttention, scheduleActive: scheduleActive)
    }

    static func canRequestPlaceFocus(state: RuntimeState, isChecking: Bool, isFocused: Bool,
                                    screenTimeAuthorized: Bool, monitoringNeedsAttention: Bool,
                                    scheduleActive: Bool) -> Bool {
        !isChecking && !isFocused && screenTimeAuthorized && !monitoringNeedsAttention && scheduleActive
            && state.enabled && !state.recoveryPaused
            && (state.rule?.placeMode == .anywhere || (state.rule?.placeMode == .gps && state.rule?.hasPlace == true))
    }

    var placeArrivalText: String? {
        let state = SharedState.runtime
        if isCheckingPlace { return roomString("Checking your location…") }
        guard state.enabled, !state.recoveryPaused, state.rule?.placeMode == .gps, !isFocused else {
            return nil
        }
        if placeMonitoringNeedsAttention { return roomString("Check Always and Precise Location in Settings.") }
        guard SharedState.scheduleActive else { return nil }
        guard let observed = state.placeObservedAt,
              (0...30).contains(Date.now.timeIntervalSince(observed)) else {
            return nil
        }
        return state.insidePlace
            ? roomString("You are near your saved place. Tap Start focus when you are ready.")
            : roomString("Move closer to your saved place, then check your location again.")
    }

    func checkPlaceArrival() {
        requestArrivalCheck(startFocus: false)
    }

    var quickSelectionCount: Int {
        let count = quickSelection.applicationTokens.count + quickSelection.categoryTokens.count
            + quickSelection.webDomainTokens.count
#if targetEnvironment(simulator)
        return count == 0 ? simulatorQuickCount : count
#else
        return count
#endif
    }

    func requestQuickSelection() {
#if targetEnvironment(simulator)
        simulatorQuickCount = 3
        message = roomString("Selected three demo items for Simulator.")
#else
        isQuickPickerPresented = true
#endif
    }

    // One session at a time: Quick focus cannot start over a rule session, and a rule cannot start over it.
    @discardableResult
    func startQuickFocus(minutes: Int, lockMode: FocusLockMode? = nil) -> Bool {
        guard QuickFocus.durations.contains(minutes), quickEndsAt == nil else { return false }
        cancelArrivalCheck()
        screenTimeStatus = AuthorizationCenter.shared.authorizationStatus
        guard screenTimeAuthorized else {
            reportError(roomString("Allow Screen Time before starting Quick focus."))
            return false
        }
        guard quickSelectionCount > 0 else {
            reportError(roomString("Choose at least one app, category, or website."))
            return false
        }
        guard !isFocused else {
            reportError(roomString("End your current focus before starting Quick focus."))
            return false
        }
        let resolvedLockMode = lockMode ?? quickLockMode
        quickLockMode = resolvedLockMode
        let now = Date.now
        let end = now.addingTimeInterval(TimeInterval(minutes * 60))
#if !targetEnvironment(simulator)
        // Without an OS-owned end, never shield: the app may not be running when time is up.
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        do {
            try DeviceActivityCenter().startMonitoring(.quickFocus, during: DeviceActivitySchedule(
                intervalStart: utc.dateComponents(parts, from: now),
                intervalEnd: utc.dateComponents(parts, from: end), repeats: false))
        } catch {
            reportError(roomString("Could not start Quick focus. Check Screen Time and try again."))
            return false
        }
#endif
        QuickFocus.begin(quickSelection, until: end, lockMode: resolvedLockMode, startedAt: now)
        RoomHaptics.focusStarted()
        refresh()
        let endText = end.formatted(date: .omitted, time: .shortened)
        message = resolvedLockMode == .deepLock
            ? roomString("quick_focus_deep_lock_started", endText)
            : roomString("Quick focus is on until %@.", endText)
        return true
    }

    func endQuickFocus() {
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.quickFocus])
#endif
        QuickFocus.finish(completed: false)
        refresh()
        message = roomString("Restrictions cleared. Check that your apps open.")
    }

    private func refreshQuickFocus() {
        QuickFocus.reconcile()
        quickStartedAt = QuickFocus.startedAt
        quickEndsAt = QuickFocus.endsAt
        quickEndTask?.cancel()
        guard let end = quickEndsAt else { return }
        quickEndTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(max(0, end.timeIntervalSinceNow) + 0.25))
            guard !Task.isCancelled else { return }
            self?.refresh()
        }
    }

    func startPlaceFocus() {
        let state = SharedState.runtime
        if state.rule?.placeMode == .anywhere { startTimeOnlyFocus(state); return }
        requestArrivalCheck(startFocus: true)
    }

    // Time-only rules never read Location: the schedule and the explicit tap are the whole condition.
    private func startTimeOnlyFocus(_ state: RuntimeState) {
        guard quickEndsAt == nil else {
            reportError(roomString("End Quick focus before starting this rule."))
            return
        }
        guard state.enabled, !state.recoveryPaused, screenTimeAuthorized else {
            reportError(roomString("Allow Screen Time before activating this rule."))
            return
        }
        do {
            try SharedState.startPlaceFocus(generation: state.generation)
            RoomHaptics.focusStarted()
            if FirebaseApp.app() != nil {
                Analytics.logEvent("focus_started", parameters: nil)
            }
            message = state.rule?.effectiveLockMode == .deepLock
                ? roomString("focus_deep_lock_started")
                : roomString("Focus started. You can restore access at any time.")
        } catch {
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not start focus. Please try again."))
        }
        refresh()
    }

    private func requestArrivalCheck(startFocus: Bool) {
        guard !isCheckingPlace else { return }
        if startFocus && quickEndsAt != nil {
            reportError(roomString("End Quick focus before starting this rule."))
            return
        }
        let state = SharedState.runtime
        guard state.enabled, !state.recoveryPaused,
              let rule = state.rule, rule.placeMode == .gps, rule.hasPlace else {
            reportError(roomString("Activate a place rule to begin."))
            return
        }
        guard screenTimeAuthorized else {
            reportError(roomString("Allow Screen Time before activating this rule."))
            return
        }
        guard locationManager.authorizationStatus == .authorizedAlways,
              locationManager.accuracyAuthorization == .fullAccuracy else {
            failOpenLocation(roomString("Check Always and Precise Location in Settings."))
            return
        }
        cancelPlaceLookup()
        locationCheckGeneration = state.generation
        pendingStartGeneration = startFocus ? state.generation : nil
        retriedArrivalSample = false
        isCheckingPlace = true
        locationManager.requestLocation()
        locationCheckTask?.cancel()
        locationCheckTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(15))
            guard !Task.isCancelled, let self, self.isCheckingPlace else { return }
            self.cancelArrivalCheck()
            self.reportTransientLocationFailure(roomString("Location could not be confirmed. Check again near a window or outside."))
        }
    }

    private func cancelArrivalCheck() {
        locationCheckTask?.cancel()
        locationCheckTask = nil
        locationCheckGeneration = nil
        pendingStartGeneration = nil
        isCheckingPlace = false
    }

    private func updatePlaceArrival(_ location: CLLocation) {
        guard let generation = locationCheckGeneration else { return }
        let shouldStart = pendingStartGeneration == generation
        let state = SharedState.runtime
        guard state.generation == generation, state.enabled, !state.recoveryPaused,
              let rule = state.rule, rule.placeMode == .gps else { cancelArrivalCheck(); return }
        guard locationManager.accuracyAuthorization == .fullAccuracy,
              locationManager.authorizationStatus == .authorizedAlways else {
            cancelArrivalCheck()
            failOpenLocation(roomString("Check Always and Precise Location in Settings."))
            return
        }
        let now = Date.now
        let sampleDate = location.timestamp > now && location.timestamp.timeIntervalSince(now) <= 2 ? now : location.timestamp
        let center = CLLocation(latitude: rule.placeLatitude, longitude: rule.placeLongitude)
        guard let inside = RestrictionPolicy.placePresence(
            distance: location.distance(from: center), horizontalAccuracy: location.horizontalAccuracy,
            sampleDate: sampleDate, now: now, wasInside: state.insidePlace) else {
            if !retriedArrivalSample {
                retriedArrivalSample = true
                locationManager.requestLocation()
                return
            }
            cancelArrivalCheck()
            reportTransientLocationFailure(roomString("Location could not be confirmed. Check again near a window or outside."))
            return
        }
        cancelArrivalCheck()
        monitorDiagnosticActive = false
        placeMonitoringNeedsAttention = false
        SharedState.setInsidePlace(inside, generation: generation, confirmed: true, observedAt: sampleDate)
        if shouldStart && quickEndsAt == nil {
            do {
                try SharedState.startPlaceFocus(generation: generation)
                RoomHaptics.focusStarted()
                if FirebaseApp.app() != nil {
                    Analytics.logEvent("focus_started", parameters: nil)
                }
                message = rule.effectiveLockMode == .deepLock
                    ? roomString("focus_deep_lock_started")
                    : roomString("Focus started. You can restore access at any time.")
            } catch {
                reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not start focus. Please try again."))
            }
        }
        refresh()
    }

    func safetyRelease(forcePause: Bool = false) {
        cancelArrivalCheck()
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.quickFocus])
#endif
        QuickFocus.finish(completed: false)
        quickStartedAt = nil
        quickEndsAt = nil
        let pause = forcePause || !SharedState.ruleEnabled || !SharedState.scheduleActive || !screenTimeAuthorized
            || placeMonitoringNeedsAttention || SharedState.rulesStorageError
        if pause {
#if !targetEnvironment(simulator)
            DeviceActivityCenter().stopMonitoring([.roomDNS])
#endif
            stopLocationAutomation(forceCleanup: true)
        }
        do {
            try SharedState.restoreAccess(pause: pause)
            refresh()
            message = roomString("Restrictions cleared. Check that your apps open.")
        } catch {
            SharedState.markEmergencyCleared(pause: pause)
            isFocused = false
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Access was cleared, but recovery could not be saved. Try restoring access again."))
        }
    }

    func pauseAutomationWhenAccessExpired() {
        guard !isFocused, quickEndsAt == nil, SharedState.ruleEnabled else { return }
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.roomDNS])
#endif
        stopLocationAutomation(forceCleanup: true)
        try? SharedState.restoreAccess(pause: true)
        refresh()
    }

    func release(usingUnlockPass sessionID: String) -> Bool {
        cancelArrivalCheck()
        do {
            guard try SharedState.restoreAccess(usingUnlockPass: sessionID) else {
                refresh()
                reportError(roomString("That pass was linked to an earlier session. This session is still active."))
                return false
            }
            refresh()
            message = roomString("Restrictions cleared. Check that your apps open.")
            return true
        } catch {
            SharedState.clearRestrictions()
            isFocused = false
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Access was cleared, but recovery could not be saved. Try restoring access again."))
            return false
        }
    }

    func refresh() {
        Task { [weak self] in await self?.refreshNotificationSettings() }
        refreshQuickFocus()
        screenTimeStatus = AuthorizationCenter.shared.authorizationStatus
        locationStatus = locationManager.authorizationStatus
        hasPreciseLocation = locationManager.accuracyAuthorization == .fullAccuracy
        let state: RuntimeState
        do {
            state = try SharedState.readRuntime()
            _ = try SharedState.readRules()
        } catch SharedState.StorageError.unavailable {
            // Transient cross-process lock contention (e.g. DeviceActivityMonitor at boundary): retry shortly without pausing.
            lockRetryTask?.cancel()
            lockRetryTask = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled else { return }
                self?.refresh()
            }
            return
        } catch {
#if !targetEnvironment(simulator)
            DeviceActivityCenter().stopMonitoring([.roomDNS])
#endif
            try? SharedState.restoreAccess(pause: true)
            SharedState.clearRestrictions()
            isFocused = false
            reportError(roomString("Saved data needs attention. Originals are kept and restrictions are cleared."))
            return
        }
        activeRuleID = state.rule?.id
        synchronizeLocationAutomation()
        if screenTimeAuthorized {
            if state.enabled, !state.recoveryPaused, let rule = state.rule {
                ensureScheduleRegistered(for: rule)
            }
            SharedState.reconcileRestrictions()
        } else if screenTimeStatus == .denied {
            // Only pause/clear on confirmed revocation, not transient cold-launch .notDetermined before XPC settles.
#if !targetEnvironment(simulator)
            DeviceActivityCenter().stopMonitoring([.roomDNS, .quickFocus])
#endif
            QuickFocus.finish(completed: false)
            quickStartedAt = nil
            quickEndsAt = nil
            stopLocationAutomation(forceCleanup: true)
            try? SharedState.restoreAccess(pause: true)
            SharedState.clearAllRestrictions()
        }
        let current = SharedState.runtime
#if targetEnvironment(simulator)
        let scheduleActive = current.rule.map { RestrictionPolicy.isScheduleActive(at: .now, rule: $0) } ?? false
        isFocused = screenTimeAuthorized && RestrictionPolicy.shouldShield(
            ruleEnabled: current.enabled && !current.recoveryPaused,
            hasSelection: (current.rule?.targetCount ?? 0) > 0,
            scheduleActive: scheduleActive, placeMode: current.rule?.placeMode ?? .gps,
            insidePlace: current.insidePlace, placeFocusConfirmed: current.placeFocusConfirmed(at: .now),
            safetyReleased: current.safetyReleaseUntil.map { $0 > Date.now } ?? false)
#else
        isFocused = screenTimeAuthorized && current.shouldShield(at: .now)
#endif
        focusStats = FocusStatsStore.snapshot()
        armScheduleBoundaryRefresh()
    }

    private func requestAlwaysIfNeeded() {
        guard !requestedAlwaysThisRun else { return }
        requestedAlwaysThisRun = true
        locationManager.requestAlwaysAuthorization()
    }

    private func handleAuthorizationChange(_ status: CLAuthorizationStatus) {
        locationStatus = status
        hasPreciseLocation = locationManager.accuracyAuthorization == .fullAccuracy
        guard awaitingPlaceAuthorization else {
            refresh()
            return
        }

        switch status {
        case .authorizedWhenInUse:
            requestAlwaysIfNeeded()
            if captureCurrentLocation { locationManager.requestLocation() }
        case .authorizedAlways:
            awaitingPlaceAuthorization = false
            ensureAlwaysLocationSession()
            if captureCurrentLocation { locationManager.requestLocation() }
        case .denied, .restricted:
            awaitingPlaceAuthorization = false
            captureCurrentLocation = false
            reportError(roomString("Location access is off, so automatic place detection can't start."))
        case .notDetermined:
            break
        @unknown default:
            awaitingPlaceAuthorization = false
            captureCurrentLocation = false
        }
        refresh()
    }

    private func savePlace(_ location: CLLocation) {
        let now = Date.now
        let sampleDate = location.timestamp > now && location.timestamp.timeIntervalSince(now) <= 2 ? now : location.timestamp
        guard locationManager.accuracyAuthorization == .fullAccuracy else {
            awaitingPlaceAuthorization = false
            captureCurrentLocation = false
            reportError(roomString("Turn on Precise Location before activating this rule. Uncertain location will not start restrictions."))
            refresh()
            return
        }
        guard CLLocationCoordinate2DIsValid(location.coordinate),
              (0...30).contains(now.timeIntervalSince(sampleDate)),
              location.horizontalAccuracy >= 0, location.horizontalAccuracy <= 100 else {
            if !retriedPlaceCapture {
                retriedPlaceCapture = true
                locationManager.requestLocation()
                return
            }
            awaitingPlaceAuthorization = false
            captureCurrentLocation = false
            reportError(roomString("The location reading isn't accurate enough. Try again near a window or outside."))
            return
        }
        awaitingPlaceAuthorization = false
        captureCurrentLocation = false

        draftPlaceCoordinate = location.coordinate
        draftHasPlace = true
        message = roomString("Place selected. Adjust the pin if needed. Location detection is approximate.")
        refresh()
    }

    private func startPlaceMonitoring(replacingSavedCondition: Bool = false) {
        guard SharedState.ruleEnabled, SharedState.hasPlace,
              locationManager.authorizationStatus == .authorizedAlways,
              locationManager.accuracyAuthorization == .fullAccuracy
        else { return }

        pendingPlaceReplacement = pendingPlaceReplacement || replacingSavedCondition
        if placeMonitor != nil && monitoredPlaceIdentifier == SharedState.placeIdentifier && !pendingPlaceReplacement { return }
        guard !openingPlaceMonitor else { return }
        openingPlaceMonitor = true
        Task { [weak self] in
            await self?.configurePlaceMonitor()
        }
    }

    private static var sharedPlaceMonitor: CLMonitor?
    private static var sharedPlaceMonitorTask: Task<CLMonitor, Never>?

    private static func obtainPlaceMonitor() async -> CLMonitor {
        if let existing = sharedPlaceMonitor { return existing }
        if let task = sharedPlaceMonitorTask { return await task.value }
        let task = Task<CLMonitor, Never> { @MainActor in
            let monitor = await CLMonitor("RoomDNSPlaces")
            sharedPlaceMonitor = monitor
            sharedPlaceMonitorTask = nil
            return monitor
        }
        sharedPlaceMonitorTask = task
        return await task.value
    }

    private func configurePlaceMonitor() async {
        let generation = SharedState.runtime.generation
        let identifier = "place-" + generation.uuidString
        let monitor = await Self.obtainPlaceMonitor()
        placeMonitor = monitor
        guard SharedState.runtime.generation == generation, SharedState.ruleEnabled else {
            openingPlaceMonitor = false
            startPlaceMonitoring(replacingSavedCondition: true)
            return
        }
        if placeMonitorTask == nil { listenForPlaceEvents(from: monitor) }
        pendingPlaceReplacement = false
        let existing = await monitor.identifiers
        for old in existing where old != identifier {
            await monitor.remove(old)
        }
        guard SharedState.runtime.generation == generation, SharedState.ruleEnabled else {
            openingPlaceMonitor = false
            startPlaceMonitoring(replacingSavedCondition: true)
            return
        }
        if !existing.contains(identifier) || monitoredPlaceIdentifier != identifier {
            guard let rule = SharedState.appliedRule else {
                openingPlaceMonitor = false
                return
            }
            await monitor.add(CLMonitor.CircularGeographicCondition(
                center: CLLocationCoordinate2D(latitude: rule.placeLatitude, longitude: rule.placeLongitude),
                radius: 200), identifier: identifier)
        }
        guard SharedState.runtime.generation == generation, SharedState.ruleEnabled else {
            await monitor.remove(identifier)
            openingPlaceMonitor = false
            startPlaceMonitoring(replacingSavedCondition: true)
            return
        }
        monitoredPlaceIdentifier = identifier
        if let record = await monitor.record(for: identifier) { handlePlaceEvent(record.lastEvent) }
        openingPlaceMonitor = false
        if pendingPlaceReplacement { startPlaceMonitoring(replacingSavedCondition: true) }
    }

    private func listenForPlaceEvents(from monitor: CLMonitor) {
        placeMonitorTask = Task { [weak self] in
            do {
                for try await event in await monitor.events {
                    guard !Task.isCancelled else { return }
                    self?.handlePlaceEvent(event)
                }
            } catch is CancellationError {
                return
            } catch {
                self?.placeMonitor = nil
                self?.placeMonitorTask = nil
                self?.openingPlaceMonitor = false
                self?.failOpenLocation(roomString("Place detection stopped, so the location-based shield is open."))
            }
        }
    }

    private func handlePlaceEvent(_ event: CLMonitor.Event) {
        let state = SharedState.runtime
        guard state.rule?.placeMode == .gps, state.enabled, !state.recoveryPaused,
              event.identifier == "place-" + state.generation.uuidString else { return }
        if event.authorizationRequestInProgress {
            failOpenLocation(roomString("Waiting for your Location choice."))
            return
        }
        let unavailable = event.authorizationDenied
            || event.authorizationDeniedGlobally
            || event.authorizationRestricted
            || event.insufficientlyInUse
            || event.accuracyLimited
            || event.conditionUnsupported
            || event.conditionLimitExceeded
            || event.persistenceUnavailable
            || event.serviceSessionRequired
        guard !unavailable else {
            failOpenLocation(roomString("Automatic place detection is unavailable, so the location-based shield is open."))
            return
        }

        switch event.state {
        case .satisfied, .unsatisfied:
            // Region events wake a fresh location check; they do not prove precise presence.
            monitorDiagnosticActive = false
            checkPlaceArrival()
        case .unknown:
            checkPlaceArrival()
            message = roomString("Checking your focus place.")
        case .unmonitored:
            failOpenLocation(roomString("Place detection stopped, so the location-based shield is open."))
            return
        @unknown default:
            failOpenLocation(roomString("Offzone can't confirm the place, so the location-based shield is open."))
            return
        }
        refresh()
    }

    private func synchronizeLocationAutomation() {
#if targetEnvironment(simulator)
        // Simulator location may be injected through Xcode; never fabricate an arrival.
        placeMonitoringNeedsAttention = false
#else
        guard SharedState.ruleEnabled, SharedState.hasPlace, SharedState.placeMode == .gps else {
            stopLocationAutomation()
            placeMonitoringNeedsAttention = false
            SharedState.setInsidePlace(false)
            return
        }
        let permissionReady = locationStatus == .authorizedAlways
            && locationManager.accuracyAuthorization == .fullAccuracy
        let recovered = permissionReady && !locationAutomationReady
        locationAutomationReady = permissionReady
        guard permissionReady else {
            placeMonitoringNeedsAttention = true
            SharedState.setInsidePlace(false)
            return
        }

        placeMonitoringNeedsAttention = monitorDiagnosticActive
        ensureAlwaysLocationSession()
        startPlaceMonitoring(replacingSavedCondition: recovered && placeMonitor != nil)
#endif
    }

    private func stopLocationAutomation(forceCleanup: Bool = false) {
        cancelArrivalCheck()
        let wasRunning = locationAutomationReady
            || locationServiceSession != nil
            || placeMonitorTask != nil
        locationAutomationReady = false
        locationDiagnosticTask?.cancel()
        locationDiagnosticTask = nil
        locationServiceSession?.invalidate()
        locationServiceSession = nil
        placeMonitorTask?.cancel()
        placeMonitorTask = nil
        let oldIdentifier = monitoredPlaceIdentifier
        monitoredPlaceIdentifier = nil
        if wasRunning, let placeMonitor, let oldIdentifier {
            Task { await placeMonitor.remove(oldIdentifier) }
        } else if forceCleanup {
#if !targetEnvironment(simulator)
            Task {
                let monitor = await Self.obtainPlaceMonitor()
                for id in await monitor.identifiers {
                    await monitor.remove(id)
                }
            }
#endif
        }
    }

    private func ensureAlwaysLocationSession() {
        guard locationServiceSession == nil else { return }
        let session = CLServiceSession(authorization: .always)
        locationServiceSession = session
        locationDiagnosticTask = Task { [weak self] in
            do {
                for try await diagnostic in session.diagnostics {
                    guard !Task.isCancelled else { return }
                    if diagnostic.authorizationRequestInProgress {
                        self?.failOpenLocation(roomString("Waiting for your Location choice."))
                    } else if diagnostic.authorizationDenied
                        || diagnostic.authorizationDeniedGlobally
                        || diagnostic.authorizationRestricted
                        || diagnostic.insufficientlyInUse
                        || diagnostic.fullAccuracyDenied
                        || diagnostic.alwaysAuthorizationDenied
                        || diagnostic.serviceSessionRequired {
                        self?.failOpenLocation(roomString("Offzone can't confirm Location access, so the shield is open."))
                    } else {
                        self?.monitorDiagnosticActive = false
                        self?.placeMonitoringNeedsAttention = false
                        self?.startPlaceMonitoring(replacingSavedCondition: true)
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                self?.failOpenLocation(roomString("Offzone can't confirm Location Services, so the shield is open."))
            }
        }
    }

    private func reportTransientLocationFailure(_ reason: String) {
        cancelArrivalCheck()
        // Transient indoor GPS timeouts/coarse fixes must not wedge the app in "Check Location Settings".
        reportError(reason)
        refresh()
    }

    private func failOpenLocation(_ reason: String) {
        cancelArrivalCheck()
        monitorDiagnosticActive = true
        placeMonitoringNeedsAttention = true
        SharedState.setInsidePlace(false)
        SharedState.reconcileRestrictions()
        isFocused = false
        reportError(reason)
    }

    private func armScheduleBoundaryRefresh() {
        scheduleRefreshTask?.cancel()
        guard SharedState.ruleEnabled,
              let schedule = DeviceActivityCenter().schedule(for: .roomDNS),
              let interval = schedule.nextInterval
        else { return }

        let boundary = interval.contains(.now) ? interval.end : interval.start
        let delay = max(0, boundary.timeIntervalSinceNow) + 0.25
        scheduleRefreshTask = Task { [weak self] in
            do {
                try await Task.sleep(for: .seconds(delay))
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            self?.refresh()
        }
    }

    static func minutes(from date: Date) -> Int {
        let components = Calendar.current.dateComponents([.hour, .minute], from: date)
        return (components.hour ?? 0) * 60 + (components.minute ?? 0)
    }

    static func date(minutes: Int) -> Date {
        RestrictionPolicy.wallClockDate(minutes: minutes, onDay: .now) ?? .now
    }
}

extension AppModel: CLLocationManagerDelegate {
    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor [weak self] in
            self?.handleAuthorizationChange(status)
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let location = locations.last else { return }
        Task { @MainActor [weak self] in
            guard let self else { return }
            if self.captureCurrentLocation { self.savePlace(location) }
            else { self.updatePlaceArrival(location) }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor [weak self] in
            guard let self else { return }
            if self.isCheckingPlace {
                self.cancelArrivalCheck()
                self.reportTransientLocationFailure(roomString("Location could not be confirmed. Check again near a window or outside."))
            } else if self.captureCurrentLocation {
                self.cancelPlaceLookup()
                self.reportError(Self.localizedLocationError(error))
                self.refresh()
            }
        }
    }
}

private extension AppModel {
    static func localizedScreenTimeError(_ error: Error) -> String {
        guard let fcError = error as? FamilyControlsError else {
            return roomString("Couldn't connect Screen Time. Please try again.")
        }
        switch fcError {
        case .authorizationCanceled:
            return roomString("Screen Time access is needed to block apps.")
        case .restricted:
            return roomString("Screen Time can't be enabled on this device because of device restrictions.")
        case .networkError:
            return roomString("Screen Time couldn't connect. Check your internet connection and try again.")
        default:
            return roomString("Couldn't connect Screen Time. Please try again.")
        }
    }

    static func localizedLocationError(_ error: Error) -> String {
        if let clError = error as? CLError, clError.code == .denied {
            return roomString("Choose Always in Location Settings so Offzone can notice when you arrive and leave.")
        }
        return roomString("Couldn't get your current location. Move near a window or try again.")
    }

    static func localizedStorageOrActionError(_ error: Error, fallbackKey: String) -> String {
        if error is SharedState.StorageError {
            return error.localizedDescription
        }
        return roomString(fallbackKey)
    }
}
