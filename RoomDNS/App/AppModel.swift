import Combine
import CoreLocation
import DeviceActivity
import FamilyControls
import FirebaseAnalytics
import FirebaseCore
import Foundation
import ManagedSettings
import SwiftUI
import UIKit
import UserNotifications

func roomString(_ key: String, _ arguments: CVarArg...) -> String {
    let format = Bundle.main.localizedString(forKey: key, value: key, table: nil)
    return String(format: format, locale: .current, arguments: arguments)
}

@MainActor
enum RoomHaptics {
    private static let selectionGenerator = UISelectionFeedbackGenerator()
    private static let impactGenerator = UIImpactFeedbackGenerator(style: .medium)
    private static let lightImpactGenerator = UIImpactFeedbackGenerator(style: .light)
    private static let notificationGenerator = UINotificationFeedbackGenerator()

    static func prepare() {
        selectionGenerator.prepare()
        impactGenerator.prepare()
        lightImpactGenerator.prepare()
        notificationGenerator.prepare()
    }

    static func selection() {
        selectionGenerator.prepare()
        selectionGenerator.selectionChanged()
        selectionGenerator.prepare()
    }

    static func lightImpact() {
        lightImpactGenerator.prepare()
        lightImpactGenerator.impactOccurred()
        lightImpactGenerator.prepare()
    }

    static func focusStarted() {
        impactGenerator.prepare()
        impactGenerator.impactOccurred()
        impactGenerator.prepare()
    }

    static func success() {
        notificationGenerator.prepare()
        notificationGenerator.notificationOccurred(.success)
        notificationGenerator.prepare()
    }

    static func warning() {
        notificationGenerator.prepare()
        notificationGenerator.notificationOccurred(.warning)
        notificationGenerator.prepare()
    }
}

@MainActor
final class AppModel: NSObject, ObservableObject {
    static let shared = AppModel()
    let roomHabitat = RoomHabitatStore()
    @Published var selection: FamilyActivitySelection
    @Published var startTime: Date
    @Published var endTime: Date
    @Published var days: Int
    @Published var ruleName: String
    @Published var ruleKind: RuleKind = .schedule
    @Published var dailyLimitMinutes: Int = 30
    @Published var dailyOpenLimit: Int = 3
    @Published var openPassMinutes: Int = 5
    @Published var perAppOpenLimits: [String: Int] = [:]
    @Published var autoStart: Bool = false
    @Published private(set) var draftTemplateID: String? = nil
    @Published private(set) var rules: [FocusRule]
    @Published private(set) var activeRuntimes: [AppliedRuleRuntime] = []
    @Published private(set) var enabledRuleIDs: Set<UUID> = []
    @Published private(set) var planLimitPausedRuleIDs: Set<UUID> = SharedState.planLimitPausedRuleIDs
    @Published private(set) var activeRuleID: UUID?
    @Published private(set) var editingRuleID: UUID?
    @Published private(set) var draftHasPlace: Bool
    @Published private(set) var draftPlaceCoordinate: CLLocationCoordinate2D?
    @Published private(set) var isCheckingPlace = false
    @Published var lockMode: FocusLockMode = .flexible
    @Published var preventAppRemoval = false
    @Published var isPickerPresented = false
    @Published private(set) var screenTimeStatus = AuthorizationCenter.shared.authorizationStatus
    @Published private(set) var locationStatus = CLAuthorizationStatus.notDetermined
    @Published private(set) var hasPreciseLocation = false
    @Published private(set) var isFocused = false
    @Published private(set) var openCountRevision: Int = 0
    @Published var quickSelection = QuickFocus.selection { didSet { QuickFocus.selection = quickSelection } }
    @Published var quickLockMode = QuickFocus.lockMode { didSet { QuickFocus.lockMode = quickLockMode } }
    @Published var isQuickPickerPresented = false
    @Published private(set) var quickStartedAt = QuickFocus.startedAt
    @Published private(set) var quickEndsAt = QuickFocus.endsAt
#if DEBUG && targetEnvironment(simulator)
    @Published private(set) var debugPreviewDisplayEndTime: Date?
    @Published private(set) var debugPreviewOpenLimitNames: [String: String] = [:]
#endif
    @Published private(set) var intervalState: QuickFocus.IntervalState? = QuickFocus.intervalState
    @Published private(set) var focusStats = FocusStatsStore.snapshot()
    @Published private(set) var insightsSnapshot = FocusStatsStore.insightsSnapshot()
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
    private var monitoredPlaceIdentifiers: Set<String> = []
    private var placeMonitorTask: Task<Void, Never>?
    private var scheduleRefreshTask: Task<Void, Never>?
    private var lockRetryTask: Task<Void, Never>?
    private var lockRetryCount = 0
    private var isRunningPendingDowngrade = false
    private var quickEndTask: Task<Void, Never>?
    private var screenTimeStatusCancellable: AnyCancellable?
    private var locationCheckGenerations: [UUID: UUID] = [:]
    private var pendingStartRuleID: UUID?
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
        let active = state.effectiveRules.first?.rule ?? state.rule
        selection = active?.selection ?? FamilyActivitySelection()
        startTime = Self.date(minutes: active?.startMinutes ?? 540)
        endTime = Self.date(minutes: active?.endMinutes ?? 1080)
        days = active?.activeDays ?? RestrictionPolicy.everyDay
        ruleName = active?.name ?? roomString("My time")
        ruleKind = active?.effectiveKind ?? .schedule
        dailyLimitMinutes = active?.effectiveDailyLimitMinutes ?? 30
        dailyOpenLimit = active?.effectiveDailyOpenLimit ?? 3
        openPassMinutes = active?.effectiveOpenPassMinutes ?? 5
        perAppOpenLimits = active?.perAppOpenLimits ?? [:]
        autoStart = active?.isAutoStart ?? false
        draftTemplateID = active?.templateID
        rules = savedRules
        activeRuntimes = state.effectiveRules
        enabledRuleIDs = Set(state.effectiveRules.map(\.rule.id))
        activeRuleID = active?.id
        editingRuleID = active?.id
        draftHasPlace = active?.hasPlace ?? false
        draftPlaceCoordinate = active.flatMap { rule in
            rule.hasPlace ? CLLocationCoordinate2D(latitude: rule.placeLatitude, longitude: rule.placeLongitude) : nil
        }
        lockMode = active?.effectiveLockMode ?? .flexible
        preventAppRemoval = active?.preventAppRemoval == true
#if targetEnvironment(simulator)
        let previewAuthorized = ProcessInfo.processInfo.arguments.contains("-offzonePreviewAuthorized")
        simulatorScreenTimeAuthorized = previewAuthorized || !state.effectiveRules.isEmpty || state.enabled || !savedRules.isEmpty
        simulatorSelectionCount = active?.targetCount ?? 0
#endif
        super.init()

        RoomHaptics.prepare()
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

    var activeRule: FocusRule? { activeRuntimes.first?.rule ?? SharedState.appliedRule }

    func isRuntimeEntryShielding(_ entry: AppliedRuleRuntime, at now: Date = .now) -> Bool {
        if entry.rule.effectiveKind == .openLimit {
            guard entry.isOpenLimitActive(at: now),
                  !(entry.safetyReleaseUntil.map { $0 > now } ?? false) else {
                return false
            }
#if targetEnvironment(simulator)
            let hasSelection = entry.rule.targetCount > 0
#else
            let hasSelection = entry.hasTokens
#endif
            return hasSelection && isOpenLimitRuleAtLimit(entry.rule, at: now)
        }
#if targetEnvironment(simulator)
        return entry.shouldShield(at: now, hasSelection: entry.rule.targetCount > 0)
#else
        return entry.shouldShield(at: now)
#endif
    }

    var shieldingRuntimes: [AppliedRuleRuntime] {
        guard screenTimeAuthorized else { return [] }
        return activeRuntimes.filter { isRuntimeEntryShielding($0) }
    }

    var activeSessionLockMode: FocusLockMode? {
        var modes: [FocusLockMode] = []
        if let intervalState {
            modes.append(intervalState.lockMode)
        } else if quickEndsAt != nil {
            modes.append(QuickFocus.lockMode)
        }
        modes.append(contentsOf: shieldingRuntimes.map(\.rule.effectiveLockMode))
        return modes.max { $0.precedenceRank < $1.precedenceRank }
    }

    var isActiveDeepLock: Bool {
        guard screenTimeAuthorized, !SharedState.rulesStorageError else { return false }
        if intervalState?.lockMode == .deepLock { return true }
        if quickEndsAt != nil && QuickFocus.lockMode == .deepLock { return true }
        return shieldingRuntimes.contains {
            $0.rule.effectiveLockMode == .deepLock && ($0.rule.placeMode != .gps || !placeMonitoringNeedsAttention)
        }
    }

    var activeCooldownSeconds: Int {
        activeSessionLockMode == .cooldown ? FocusLockMode.cooldownSeconds : 0
    }

    func requiresCooldownForActiveShielding(ruleID: UUID, needsRecovery: Bool, at now: Date = .now) -> Bool {
        guard !needsRecovery, let entry = runtime(for: ruleID) else { return false }
        return isRuntimeEntryShielding(entry, at: now)
            && entry.rule.effectiveLockMode == .cooldown
    }

    func isRuleLocked(_ id: UUID) -> Bool {
        guard screenTimeAuthorized, !SharedState.rulesStorageError,
              let entry = activeRuntimes.first(where: { $0.rule.id == id }) else {
            return false
        }
        guard entry.rule.effectiveLockMode == .deepLock, isRuntimeEntryShielding(entry) else {
            return false
        }
        if entry.rule.placeMode == .gps && placeMonitoringNeedsAttention {
            return false
        }
        return true
    }

    var hasLockedRule: Bool {
        rules.contains { isRuleLocked($0.id) }
    }

    struct OpenLimitAppItem: Identifiable, Equatable {
        let id: String
        let token: ApplicationToken?
        var categoryToken: ActivityCategoryToken? = nil
        let displayName: String?
        let usedCount: Int
        let limit: Int
        let nextResetAt: Date?

        var isLocked: Bool { usedCount >= limit }
    }

    func openLimitTrackedTokenKeys(for rule: FocusRule) -> Set<String> {
        var keys = Set(rule.selection.applicationTokens.compactMap { token -> String? in
            let key = OpenCountLedger.canonicalTokenKey(for: token)
            return key.isEmpty ? nil : key
        })
        if let perApp = rule.perAppOpenLimits {
            keys.formUnion(perApp.keys.filter { !$0.isEmpty })
        }
        keys.formUnion(
            OpenCountLedger.observedTokenKeys(
                forRuleID: rule.id,
                categoryTokens: rule.selection.categoryTokens
            )
        )
        if keys.isEmpty && !rule.selection.categoryTokens.isEmpty {
            for cat in rule.selection.categoryTokens {
                let catKey = OpenCountLedger.canonicalCategoryKey(for: cat)
                if !catKey.isEmpty {
                    keys.insert(OpenCountLedger.categoryPassKey(forCategoryKey: catKey))
                }
            }
        }
        return keys
    }

    func openLimitAppBreakdown(for rule: FocusRule, at now: Date = .now) -> [OpenLimitAppItem] {
        guard rule.effectiveKind == .openLimit else { return [] }
        let keys = openLimitTrackedTokenKeys(for: rule)
        guard !keys.isEmpty else { return [] }

        var tokenByKey: [String: ApplicationToken] = [:]
        for token in rule.selection.applicationTokens {
            let key = OpenCountLedger.canonicalTokenKey(for: token)
            if !key.isEmpty {
                tokenByKey[key] = token
            }
        }
        var categoryByPassKey: [String: ActivityCategoryToken] = [:]
        for cat in rule.selection.categoryTokens {
            let catKey = OpenCountLedger.canonicalCategoryKey(for: cat)
            if !catKey.isEmpty {
                categoryByPassKey[OpenCountLedger.categoryPassKey(forCategoryKey: catKey)] = cat
            }
        }

        var items: [OpenLimitAppItem] = []
        for key in keys.sorted() {
            let token = tokenByKey[key] ?? OpenCountLedger.decodeApplicationToken(from: key)
            let categoryToken = categoryByPassKey[key] ?? OpenCountLedger.categoryKey(fromCategoryPassKey: key).flatMap {
                OpenCountLedger.decodeCategoryToken(from: $0)
            }
            let previewName: String?
#if DEBUG && targetEnvironment(simulator)
            previewName = debugPreviewOpenLimitNames[key]
#else
            previewName = nil
#endif
            guard token != nil || categoryToken != nil || previewName != nil else { continue }
            let status = OpenCountLedger.status(forTokenKey: key, at: now, allowWrite: false)
            let limit = rule.openLimit(for: key)
            items.append(OpenLimitAppItem(
                id: key,
                token: token,
                categoryToken: categoryToken,
                displayName: previewName,
                usedCount: status.usedCount,
                limit: limit,
                nextResetAt: status.nextResetAt
            ))
        }
        return items.sorted { lhs, rhs in
            if lhs.isLocked != rhs.isLocked { return lhs.isLocked && !rhs.isLocked }
            if lhs.usedCount != rhs.usedCount { return lhs.usedCount > rhs.usedCount }
            return (lhs.displayName ?? lhs.id) < (rhs.displayName ?? rhs.id)
        }
    }

    func isOpenLimitRuleAtLimit(_ rule: FocusRule, at now: Date = .now) -> Bool {
        guard rule.effectiveKind == .openLimit else { return false }
        let keys = openLimitTrackedTokenKeys(for: rule)
        return OpenCountLedger.hasReachedLimit(
            tokenKeys: keys,
            perAppLimits: rule.perAppOpenLimits,
            defaultLimit: rule.effectiveDailyOpenLimit,
            at: now
        )
    }

    func draftOpenLimit(for tokenKey: String) -> Int {
        OpenCountLedger.clampLimit(perAppOpenLimits[tokenKey] ?? dailyOpenLimit)
    }

    func setDraftOpenLimit(_ value: Int, for tokenKey: String) {
        let clamped = OpenCountLedger.clampLimit(value)
        if clamped == OpenCountLedger.clampLimit(dailyOpenLimit) {
            perAppOpenLimits.removeValue(forKey: tokenKey)
        } else {
            perAppOpenLimits[tokenKey] = clamped
        }
    }

    func openLimitCardSummary(for rule: FocusRule, at now: Date = .now) -> String {
        let keys = openLimitTrackedTokenKeys(for: rule)
        let defaultLimit = rule.effectiveDailyOpenLimit
        guard !keys.isEmpty else {
            return roomString("rule_open_limit_used_summary", defaultLimit, 0)
        }

        var maxUsed = 0
        var maxUsedLimit = defaultLimit
        var maxRatio = 0.0
        var lockedUsed = 0
        var lockedLimit = defaultLimit
        var earliestLockedReset: Date?

        for key in keys {
            let status = OpenCountLedger.status(forTokenKey: key, at: now, allowWrite: false)
            let limit = rule.openLimit(for: key)
            if status.usedCount >= limit {
                let reset = status.nextResetAt ?? now.addingTimeInterval(OpenCountLedger.rollingWindowSeconds)
                if earliestLockedReset == nil || reset < earliestLockedReset! {
                    earliestLockedReset = reset
                    lockedUsed = status.usedCount
                    lockedLimit = limit
                }
            } else if status.usedCount > 0 {
                let ratio = Double(status.usedCount) / Double(limit)
                if ratio > maxRatio || (ratio == maxRatio && status.usedCount > maxUsed) {
                    maxRatio = ratio
                    maxUsed = status.usedCount
                    maxUsedLimit = limit
                }
            }
        }

        if let reset = earliestLockedReset {
            let duration = OpenCountLedger.formattedDuration(
                seconds: max(60, reset.timeIntervalSince(now)),
                hmFormat: Bundle.main.localizedString(
                    forKey: "open_limit_duration_hm",
                    value: "open_limit_duration_hm",
                    table: nil
                ),
                mFormat: Bundle.main.localizedString(
                    forKey: "open_limit_duration_m",
                    value: "open_limit_duration_m",
                    table: nil
                )
            )
            return roomString("rule_open_limit_locked_summary", lockedUsed, lockedLimit, duration)
        }
        return roomString("rule_open_limit_used_summary", maxUsedLimit, maxUsed)
    }

    var activeRuleSessionInterval: (start: Date, end: Date)? {
        guard let primary = primaryShieldingRuntime, primary.rule.effectiveKind == .schedule else {
            return nil
        }
        let start = primary.focusOccurrenceStart
            ?? RestrictionPolicy.scheduleOccurrenceStart(
                at: .now, startMinutes: primary.rule.startMinutes, endMinutes: primary.rule.endMinutes,
                days: primary.rule.activeDays
            )
        if let start, let end = RestrictionPolicy.nextScheduleEnd(after: start, endMinutes: primary.rule.endMinutes) {
            return (start, end)
        }
        return nil
    }

    var primaryShieldingRuntime: AppliedRuleRuntime? {
        shieldingRuntimes.max { lhs, rhs in
            if lhs.rule.effectiveLockMode.precedenceRank != rhs.rule.effectiveLockMode.precedenceRank {
                return lhs.rule.effectiveLockMode.precedenceRank < rhs.rule.effectiveLockMode.precedenceRank
            }
            return lhs.slot > rhs.slot
        }
    }

    var dailyLimitRules: [FocusRule] {
        rules.filter { $0.effectiveKind == .dailyLimit }
    }

    func runtime(for ruleID: UUID) -> AppliedRuleRuntime? {
        activeRuntimes.first { $0.rule.id == ruleID }
    }

    func hasUnappliedChanges(_ id: UUID) -> Bool {
        guard let saved = rules.first(where: { $0.id == id }),
              let applied = runtime(for: id)?.rule ?? (activeRule?.id == id ? activeRule : nil) else {
            return false
        }
        return saved.name != applied.name
            || saved.startMinutes != applied.startMinutes
            || saved.endMinutes != applied.endMinutes
            || saved.activeDays != applied.activeDays
            || saved.placeMode != applied.placeMode
            || saved.hasPlace != applied.hasPlace
            || saved.placeLatitude != applied.placeLatitude
            || saved.placeLongitude != applied.placeLongitude
            || saved.selection.applicationTokens != applied.selection.applicationTokens
            || saved.selection.categoryTokens != applied.selection.categoryTokens
            || saved.selection.webDomainTokens != applied.selection.webDomainTokens
            || saved.targetCount != applied.targetCount
            || (saved.preventAppRemoval == true) != (applied.preventAppRemoval == true)
            || saved.effectiveLockMode != applied.effectiveLockMode
            || saved.effectiveKind != applied.effectiveKind
            || (saved.effectiveKind == .dailyLimit && saved.effectiveDailyLimitMinutes != applied.effectiveDailyLimitMinutes)
            || (saved.effectiveKind == .openLimit && (
                saved.effectiveDailyOpenLimit != applied.effectiveDailyOpenLimit
                || saved.effectiveOpenPassMinutes != applied.effectiveOpenPassMinutes
                || (saved.perAppOpenLimits ?? [:]) != (applied.perAppOpenLimits ?? [:])
            ))
            || saved.isAutoStart != applied.isAutoStart
    }

    var currentStatusDetail: String? {
        if let interval = intervalState, interval.phase == .rest {
            return roomString("Until %@", interval.phaseEndsAt.formatted(date: .omitted, time: .shortened))
        }
        let state = SharedState.runtime
        guard let primary = primaryShieldingRuntime ?? activeRuntimes.first else {
            guard state.enabled, !state.recoveryPaused, let rule = state.rule else { return nil }
            if let until = state.safetyReleaseUntil, until > .now {
                return rule.placeMode != .nfc
                    ? roomString("Until %@", until.formatted(date: .abbreviated, time: .shortened))
                    : nil
            }
            return nil
        }
        let rule = primary.rule
        if let until = primary.safetyReleaseUntil, until > .now {
            return rule.placeMode != .nfc
                ? roomString("Until %@", until.formatted(date: .abbreviated, time: .shortened))
                : nil
        }
        if rule.effectiveKind == .openLimit {
            return openLimitCardSummary(for: rule)
        }
        if rule.effectiveKind == .dailyLimit {
            if isRuntimeEntryShielding(primary) {
                return roomString("rule_limit_reached_today")
            }
            return roomString("rule_limit_under", rule.effectiveDailyLimitMinutes)
        }
        if !RestrictionPolicy.isScheduleActive(at: .now, rule: rule) {
            guard let next = RestrictionPolicy.nextScheduleStart(after: .now, rule: rule) else { return nil }
            let time = next.formatted(date: .omitted, time: .shortened)
            return Calendar.current.isDateInToday(next)
                ? roomString("Starts at %@", time)
                : roomString("Starts %@ at %@", next.formatted(.dateTime.weekday(.wide)), time)
        }
        return isRuntimeEntryShielding(primary)
            ? roomString("Until %@", Self.date(minutes: rule.endMinutes).formatted(date: .omitted, time: .shortened))
            : nil
    }

    private var hasAnyActiveScheduledOrReachedRule: Bool {
        let now = Date.now
        return activeRuntimes.contains {
            RestrictionPolicy.isScheduleActive(at: now, rule: $0.rule)
                || $0.isDailyLimitReached(at: now)
                || ($0.isOpenLimitActive(at: now) && isOpenLimitRuleAtLimit($0.rule, at: now))
        }
    }

    var safetyReleaseDescription: String? {
        var lines: [String] = []
        let hasActiveRules = !activeRuntimes.isEmpty || SharedState.ruleEnabled
        if !hasActiveRules || !hasAnyActiveScheduledOrReachedRule || !screenTimeAuthorized
            || placeMonitoringNeedsAttention || SharedState.rulesStorageError {
            lines.append(roomString("Rules will pause until you activate them again."))
        }
        if activeRuntimes.contains(where: { $0.rule.preventAppRemoval == true }) || activeRule?.preventAppRemoval == true {
            lines.append(roomString("This also removes this rule’s app deletion restriction."))
        }
        return lines.isEmpty ? nil : lines.joined(separator: "\n")
    }

    var unlockSessionID: String? {
        let state = SharedState.runtime
        guard let entry = shieldingRuntimes.first(where: { $0.rule.effectiveKind == .schedule }),
              let occurrence = RestrictionPolicy.scheduleOccurrenceStart(
                at: .now, startMinutes: entry.rule.startMinutes, endMinutes: entry.rule.endMinutes,
                days: entry.rule.activeDays)
        else {
            guard isFocused, state.enabled, !state.recoveryPaused, let rule = state.rule,
                  let occurrence = RestrictionPolicy.scheduleOccurrenceStart(
                    at: .now, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes, days: rule.activeDays)
            else { return nil }
            return RestrictionPolicy.unlockSessionID(generation: state.generation, occurrenceStart: occurrence)
        }
        return RestrictionPolicy.unlockSessionID(generation: entry.generation, occurrenceStart: occurrence)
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
        if let interval = intervalState {
            if interval.phase == .rest {
                return "\(roomString("interval_phase_break")) · \(roomString("interval_round_status", interval.currentRound, interval.totalRounds))"
            }
            return "\(roomString("In focus")) · \(roomString("interval_round_status", interval.currentRound, interval.totalRounds))"
        }
        if quickEndsAt != nil { return roomString("In focus") }
        if state.recoveryPaused && state.rule != nil && activeRuntimes.isEmpty { return roomString("Paused") }
        if isFocused { return roomString("In focus") }
        if let primary = activeRuntimes.first, primary.safetyReleaseUntil.map({ $0 > Date.now }) ?? false {
            return roomString("Access restored")
        }
        if state.safetyReleaseUntil.map({ $0 > Date.now }) ?? false { return roomString("Access restored") }
        if activeRuntimes.isEmpty { return rules.isEmpty ? roomString("Create your first rule") : roomString("Ready when you are") }
        let hasGPS = activeRuntimes.contains { $0.rule.placeMode == .gps }
        if hasGPS && placeMonitoringNeedsAttention { return roomString("Check Location Settings") }
        if let first = activeRuntimes.first {
            if first.rule.effectiveKind == .dailyLimit || first.rule.effectiveKind == .openLimit {
                return roomString("Ready")
            }
            let scheduleActive = RestrictionPolicy.isScheduleActive(at: .now, rule: first.rule)
            if !scheduleActive { return roomString("Scheduled") }
            if first.rule.placeMode == .gps && !first.insidePlace { return roomString("Check your location") }
        }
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
            await clearIntervalNotifications()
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

    private func clearIntervalNotifications() async {
        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests()
        center.removePendingNotificationRequests(withIdentifiers: pending.map(\.identifier).filter { $0.hasPrefix("offzone.interval.") })
        let delivered = await center.deliveredNotifications()
        center.removeDeliveredNotifications(withIdentifiers: delivered.map(\.request.identifier).filter { $0.hasPrefix("offzone.interval.") })
    }

    private func scheduleIntervalNotifications(for state: QuickFocus.IntervalState) {
        guard zoneNotificationsEnabled else { return }
        Task {
            let center = UNUserNotificationCenter.current()
            await clearIntervalNotifications()
            let settings = await center.notificationSettings().authorizationStatus
            guard settings == .authorized || settings == .provisional || settings == .ephemeral else { return }
            let now = Date.now
            if state.phase == .focus {
                let focusDelay = state.phaseEndsAt.timeIntervalSince(now)
                if focusDelay > 1 {
                    let content = UNMutableNotificationContent()
                    content.title = roomString(state.currentRound < state.totalRounds ? "interval_phase_break" : "Blocking ended")
                    content.body = state.currentRound < state.totalRounds
                        ? roomString("interval_round_status", state.currentRound, state.totalRounds)
                        : roomString("Blocking ended")
                    content.sound = .default
                    let req = UNNotificationRequest(
                        identifier: "offzone.interval.focus.\(state.cycleID.uuidString).r\(state.currentRound)",
                        content: content,
                        trigger: UNTimeIntervalNotificationTrigger(timeInterval: focusDelay, repeats: false)
                    )
                    try? await center.add(req)
                }
                if state.currentRound < state.totalRounds {
                    let breakEnd = state.phaseEndsAt.addingTimeInterval(TimeInterval(state.preset.breakMinutes * 60))
                    let breakEndDelay = breakEnd.timeIntervalSince(now)
                    if breakEndDelay > 1 {
                        let content = UNMutableNotificationContent()
                        content.title = roomString("Blocking started")
                        content.body = roomString("interval_round_status", state.currentRound + 1, state.totalRounds)
                        content.sound = .default
                        let req = UNNotificationRequest(
                            identifier: "offzone.interval.resume.\(state.cycleID.uuidString).r\(state.currentRound + 1)",
                            content: content,
                            trigger: UNTimeIntervalNotificationTrigger(timeInterval: breakEndDelay, repeats: false)
                        )
                        try? await center.add(req)
                    }
                }
            } else if state.phase == .rest && state.currentRound < state.totalRounds {
                let breakEndDelay = state.phaseEndsAt.timeIntervalSince(now)
                if breakEndDelay > 1 {
                    let content = UNMutableNotificationContent()
                    content.title = roomString("Blocking started")
                    content.body = roomString("interval_round_status", state.currentRound + 1, state.totalRounds)
                    content.sound = .default
                    let req = UNNotificationRequest(
                        identifier: "offzone.interval.resume.\(state.cycleID.uuidString).r\(state.currentRound + 1)",
                        content: content,
                        trigger: UNTimeIntervalNotificationTrigger(timeInterval: breakEndDelay, repeats: false)
                    )
                    try? await center.add(req)
                }
            }
        }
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
    func applyTemplate(_ template: SmartRuleTemplate) -> PlaceMode {
        beginNewRuleDraft()
        ruleName = roomString(template.nameKey)
        ruleKind = template.kind
        startTime = Self.date(minutes: template.startMinutes)
        endTime = Self.date(minutes: template.endMinutes)
        days = template.days
        dailyLimitMinutes = template.dailyLimitMinutes
        dailyOpenLimit = 3
        openPassMinutes = 5
        perAppOpenLimits = [:]
        lockMode = template.lockMode
        preventAppRemoval = false
        autoStart = template.autoStart
        draftTemplateID = template.id.rawValue
        RoomHaptics.selection()
        return template.placeMode
    }

    @discardableResult
    func saveRule(placeMode: PlaceMode) -> Bool {
        if let id = editingRuleID, isRuleLocked(id) {
            RoomHaptics.warning()
            reportError(roomString("lock_mode_active_edit_blocked"))
            return false
        }
        guard selectionCount > 0 else {
            reportError(roomString("Choose at least one app, category, or website."))
            return false
        }
        let resolvedPlaceMode: PlaceMode = ruleKind == .schedule ? placeMode : .anywhere
        guard resolvedPlaceMode == .anywhere || (resolvedPlaceMode == .gps && draftHasPlace) else {
            reportError(roomString("Choose a place before saving this rule."))
            return false
        }
        let start = ruleKind == .schedule ? Self.minutes(from: startTime) : 0
        let end = ruleKind == .schedule ? Self.minutes(from: endTime) : 1439
        if ruleKind == .schedule {
            guard RestrictionPolicy.intervalMinutes(start: start, end: end) >= 15 else {
                reportError(roomString("Choose a schedule of at least 15 minutes."))
                return false
            }
        } else if ruleKind == .dailyLimit {
            guard (5...720).contains(dailyLimitMinutes) else {
                reportError(roomString("rule_daily_limit_range_error"))
                return false
            }
        } else {
            guard (1...50).contains(dailyOpenLimit), (1...60).contains(openPassMinutes) else {
                reportError(roomString("rule_open_limit_range_error"))
                return false
            }
        }
        guard (1...RestrictionPolicy.everyDay).contains(days) else {
            reportError(roomString("Choose at least one day."))
            return false
        }
        let cleanedPerAppLimits: [String: Int]?
        if ruleKind == .openLimit {
            let tokenKeys = Set(selection.applicationTokens.compactMap { token -> String? in
                let key = OpenCountLedger.canonicalTokenKey(for: token)
                return key.isEmpty ? nil : key
            })
            let filtered: [String: Int]
            if !tokenKeys.isEmpty {
                filtered = perAppOpenLimits
                    .filter { tokenKeys.contains($0.key) }
                    .mapValues { OpenCountLedger.clampLimit($0) }
            } else {
                filtered = perAppOpenLimits
                    .filter { !$0.key.isEmpty }
                    .mapValues { OpenCountLedger.clampLimit($0) }
            }
            cleanedPerAppLimits = filtered.isEmpty ? nil : filtered
        } else {
            cleanedPerAppLimits = nil
        }
        let name = ruleName.trimmingCharacters(in: .whitespacesAndNewlines)
        let rule = FocusRule(
            id: editingRuleID ?? UUID(),
            name: name.isEmpty ? roomString("My time") : name,
            selection: selection,
            targetCount: selectionCount,
            startMinutes: start,
            endMinutes: end,
            placeMode: resolvedPlaceMode,
            hasPlace: resolvedPlaceMode == .gps && draftHasPlace,
            placeLatitude: resolvedPlaceMode == .gps ? (draftPlaceCoordinate?.latitude ?? 0) : 0,
            placeLongitude: resolvedPlaceMode == .gps ? (draftPlaceCoordinate?.longitude ?? 0) : 0,
            nfcConfigured: false,
            preventAppRemoval: preventAppRemoval,
            days: days,
            lockMode: lockMode,
            kind: ruleKind,
            dailyLimitMinutes: ruleKind == .dailyLimit ? dailyLimitMinutes : nil,
            autoStart: ruleKind == .schedule && resolvedPlaceMode == .anywhere ? autoStart : false,
            templateID: draftTemplateID,
            dailyOpenLimit: ruleKind == .openLimit ? dailyOpenLimit : nil,
            openPassMinutes: ruleKind == .openLimit ? openPassMinutes : nil,
            perAppOpenLimits: cleanedPerAppLimits
        )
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
            if enabledRuleIDs.contains(id) || activeRuleID == id {
                cancelArrivalCheck()
                if let entry = activeRuntimes.first(where: { $0.rule.id == id }) {
#if !targetEnvironment(simulator)
                    DeviceActivityCenter().stopMonitoring([.ruleSlot(entry.slot), .roomDNS])
#endif
                }
                if activeRuntimes.count <= 1 && activeRuleID == id {
                    try SharedState.deactivate()
#if !targetEnvironment(simulator)
                    DeviceActivityCenter().stopMonitoring([.roomDNS])
#endif
                    stopLocationAutomation(forceCleanup: true)
                    Task { [weak self] in await self?.clearDeliveredZoneNotifications() }
                } else {
                    try SharedState.disableRule(id)
                }
            }
            try SharedState.saveRules(updated)
            rules = updated
            if editingRuleID == id { beginNewRuleDraft() }
            var paused = SharedState.planLimitPausedRuleIDs
            if paused.remove(id) != nil {
                SharedState.planLimitPausedRuleIDs = paused
                planLimitPausedRuleIDs = paused
            }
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
        let templateSource = rules.first { $0.id == activeRuleID }
        editingRuleID = nil
        ruleName = roomString("New focus")
        selection = templateSource?.selection ?? FamilyActivitySelection()
        startTime = Self.date(minutes: templateSource?.startMinutes ?? 9 * 60)
        endTime = Self.date(minutes: templateSource?.endMinutes ?? 18 * 60)
        days = templateSource?.activeDays ?? RestrictionPolicy.everyDay
        ruleKind = .schedule
        dailyLimitMinutes = 30
        dailyOpenLimit = 3
        openPassMinutes = 5
        perAppOpenLimits = [:]
        autoStart = false
        draftTemplateID = nil
        draftHasPlace = false
        draftPlaceCoordinate = nil
        lockMode = .flexible
        preventAppRemoval = false
#if targetEnvironment(simulator)
        simulatorSelectionCount = templateSource?.targetCount ?? 0
#endif
    }

    func loadRuleForEditing(_ id: UUID) {
        cancelArrivalCheck()
        clearError()
        guard let rule = rules.first(where: { $0.id == id }) else { return }
        loadDraft(rule)
    }

    @discardableResult
    func enableRule(_ id: UUID) -> Bool {
        setRuleEnabled(id, enabled: true)
    }

    func reportFreeRuleLimitOnSaveNotice() {
        reportError(roomString("rule_save_free_limit_notice"))
    }

    func reapplyOpenLimitPassesOnForeground(at now: Date = .now) {
        if screenTimeAuthorized {
            _ = OpenCountLedger.reapplyActivePassesOnAppForeground(at: now)
            SharedState.reconcileRestrictions(at: now)
        } else {
            _ = OpenCountLedger.reapplyActivePassesOnAppForeground(at: now, mutateStores: false)
        }
        refresh()
        openCountRevision &+= 1
    }

    /// Re-syncs open-count ledger/passes, Screen Time shields, active rules, insights, and notification authorization
    /// when the user pulls to refresh on Focus, Rules, or Insights.
    func performPullToRefresh(at now: Date = .now) async {
        reapplyOpenLimitPassesOnForeground(at: now)
        await refreshNotificationSettings()
    }

    @discardableResult
    func setRuleEnabled(_ id: UUID, enabled: Bool) -> Bool {
        if !enabled {
            if isRuleLocked(id) {
                RoomHaptics.warning()
                reportError(roomString("lock_mode_active_edit_blocked"))
                return false
            }
            do {
                try SharedState.disableRule(id)
                if let entry = activeRuntimes.first(where: { $0.rule.id == id }) {
#if !targetEnvironment(simulator)
                    DeviceActivityCenter().stopMonitoring([.ruleSlot(entry.slot)])
#endif
                }
                RoomHaptics.selection()
                refresh()
                return true
            } catch {
                reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not activate the rule. Check Screen Time and try again."))
                return false
            }
        }

        var paused = SharedState.planLimitPausedRuleIDs
        if paused.remove(id) != nil {
            SharedState.planLimitPausedRuleIDs = paused
            planLimitPausedRuleIDs = paused
        }
        return applyOrEnableRule(id, replaceAll: false, feedbackSuccess: false)
    }

    @discardableResult
    func applyRuleChanges(_ id: UUID) -> Bool {
        if isRuleLocked(id) {
            RoomHaptics.warning()
            reportError(roomString("lock_mode_active_edit_blocked"))
            return false
        }
        return applyOrEnableRule(id, replaceAll: false, feedbackSuccess: true)
    }

    @discardableResult
    func activateRule(_ id: UUID) -> Bool {
        if isActiveDeepLock {
            RoomHaptics.warning()
            reportError(roomString("lock_mode_active_edit_blocked"))
            return false
        }
        return applyOrEnableRule(id, replaceAll: true, feedbackSuccess: false)
    }

    private func applyOrEnableRule(_ id: UUID, replaceAll: Bool, feedbackSuccess: Bool) -> Bool {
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
            cancelArrivalCheck()
            let entry: AppliedRuleRuntime
            if replaceAll {
                try SharedState.activate(rule)
                entry = SharedState.activeRules.first ?? AppliedRuleRuntime(rule: rule, slot: 0)
            } else {
                entry = try SharedState.enableRule(rule)
            }
            try registerSlotMonitor(for: entry)
            loadDraft(rule)
            refresh()
            if rule.placeMode == .gps {
                startPlaceMonitoring(replacingSavedCondition: true)
                checkPlaceArrival()
                message = roomString("Rule ready. Check your location, then tap Start focus.")
            } else if rule.effectiveKind == .openLimit {
                message = openLimitCardSummary(for: rule)
            } else if rule.effectiveKind == .dailyLimit {
                message = roomString("rule_limit_under", rule.effectiveDailyLimitMinutes)
            } else {
                message = roomString("Rule ready. Tap Start focus when you are ready.")
            }
            if feedbackSuccess {
                RoomHaptics.success()
            } else {
                RoomHaptics.selection()
            }
            // Successful rule activation, not proof that a focus session completed.
            if FirebaseApp.app() != nil { Analytics.logEvent("rule_activated", parameters: nil) }
            return true
        } catch {
            if replaceAll {
                if !previous.effectiveRules.isEmpty {
                    for oldEntry in previous.effectiveRules {
                        try? registerSlotMonitor(for: oldEntry)
                    }
                } else if previous.enabled, let oldRule = previous.rule {
                    try? registerSlotMonitor(for: AppliedRuleRuntime(rule: oldRule, slot: 0))
                } else {
                    stopAllSlotMonitors()
                }
            } else if !previous.effectiveRules.contains(where: { $0.rule.id == id }) {
                try? SharedState.disableRule(id)
            }
            refresh()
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

    private func registerSlotMonitor(for entry: AppliedRuleRuntime) throws {
#if !targetEnvironment(simulator)
        let center = DeviceActivityCenter()
        center.stopMonitoring([.roomDNS])
        let activity = DeviceActivityName.ruleSlot(entry.slot)
        let rule = entry.rule
        if rule.effectiveKind == .openLimit {
            let schedule = DeviceActivitySchedule(
                intervalStart: DateComponents(hour: 0, minute: 0),
                intervalEnd: DateComponents(hour: 23, minute: 59),
                repeats: true
            )
            try center.startMonitoring(activity, during: schedule)
        } else if rule.effectiveKind == .dailyLimit {
            let schedule = DeviceActivitySchedule(
                intervalStart: DateComponents(hour: 0, minute: 0),
                intervalEnd: DateComponents(hour: 23, minute: 59),
                repeats: true
            )
            let limit = rule.effectiveDailyLimitMinutes
            var events: [DeviceActivityEvent.Name: DeviceActivityEvent] = [
                .dailyThreshold(entry.slot): DeviceActivityEvent(
                    applications: rule.selection.applicationTokens,
                    categories: rule.selection.categoryTokens,
                    webDomains: rule.selection.webDomainTokens,
                    threshold: DateComponents(minute: limit),
                    includesPastActivity: true
                )
            ]
            if limit >= 20 {
                for quarter in 1...3 {
                    let milestoneMinutes = max(1, (limit * quarter) / 4)
                    events[.dailyMilestone(entry.slot, quarter)] = DeviceActivityEvent(
                        applications: rule.selection.applicationTokens,
                        categories: rule.selection.categoryTokens,
                        webDomains: rule.selection.webDomainTokens,
                        threshold: DateComponents(minute: milestoneMinutes),
                        includesPastActivity: true
                    )
                }
            }
            try center.startMonitoring(activity, during: schedule, events: events)
        } else {
            // Leave calendar/timeZone unset so repeating schedules follow local time across timezone travel.
            let start = DateComponents(hour: rule.startMinutes / 60, minute: rule.startMinutes % 60)
            let end = DateComponents(hour: rule.endMinutes / 60, minute: rule.endMinutes % 60)
            try center.startMonitoring(activity, during: DeviceActivitySchedule(
                intervalStart: start, intervalEnd: end, repeats: true))
        }
#endif
    }

    private func synchronizeSlotMonitors(for entries: [AppliedRuleRuntime]) {
#if !targetEnvironment(simulator)
        let center = DeviceActivityCenter()
        center.stopMonitoring([.roomDNS])
        let usedSlots = Set(entries.map(\.slot))
        let unusedActivities = (0..<SharedState.maxConcurrentRules)
            .filter { !usedSlots.contains($0) }
            .map { DeviceActivityName.ruleSlot($0) }
        if !unusedActivities.isEmpty {
            center.stopMonitoring(unusedActivities)
        }
        for entry in entries {
            let activity = DeviceActivityName.ruleSlot(entry.slot)
            let existing = center.schedule(for: activity)
            if entry.rule.effectiveKind == .openLimit {
                let matches = existing?.intervalStart.hour == 0
                    && existing?.intervalStart.minute == 0
                    && existing?.intervalEnd.hour == 23
                    && existing?.intervalEnd.minute == 59
                    && existing?.repeats == true
                    && center.events(for: activity).isEmpty
                if !matches {
                    try? registerSlotMonitor(for: entry)
                }
            } else if entry.rule.effectiveKind == .dailyLimit {
                let existingThreshold = center.events(for: activity)[.dailyThreshold(entry.slot)]?.threshold.minute
                let matches = existing?.intervalStart.hour == 0
                    && existing?.intervalStart.minute == 0
                    && existing?.intervalEnd.hour == 23
                    && existing?.intervalEnd.minute == 59
                    && existing?.repeats == true
                    && existingThreshold == entry.rule.effectiveDailyLimitMinutes
                if !matches {
                    try? registerSlotMonitor(for: entry)
                }
            } else {
                let expectedStartHour = entry.rule.startMinutes / 60
                let expectedStartMinute = entry.rule.startMinutes % 60
                let expectedEndHour = entry.rule.endMinutes / 60
                let expectedEndMinute = entry.rule.endMinutes % 60
                let matches = existing?.intervalStart.hour == expectedStartHour
                    && existing?.intervalStart.minute == expectedStartMinute
                    && existing?.intervalEnd.hour == expectedEndHour
                    && existing?.intervalEnd.minute == expectedEndMinute
                    && existing?.intervalStart.timeZone == nil
                    && existing?.intervalEnd.timeZone == nil
                    && existing?.repeats == true
                    && center.events(for: activity).isEmpty
                if !matches {
                    try? registerSlotMonitor(for: entry)
                }
            }
        }
#endif
    }

    private func stopAllSlotMonitors() {
#if !targetEnvironment(simulator)
        let activities = [.roomDNS] + (0..<SharedState.maxConcurrentRules).map { DeviceActivityName.ruleSlot($0) }
        DeviceActivityCenter().stopMonitoring(activities)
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
        ruleKind = rule.effectiveKind
        dailyLimitMinutes = rule.effectiveDailyLimitMinutes
        dailyOpenLimit = rule.effectiveDailyOpenLimit
        openPassMinutes = rule.effectiveOpenPassMinutes
        perAppOpenLimits = rule.perAppOpenLimits ?? [:]
        autoStart = rule.isAutoStart
        draftTemplateID = rule.templateID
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
            isFocused: isFocused || quickEndsAt != nil || intervalState != nil,
            screenTimeAuthorized: screenTimeAuthorized,
            monitoringNeedsAttention: placeMonitoringNeedsAttention, scheduleActive: scheduleActive)
    }

    static func canRequestPlaceFocus(state: RuntimeState, isChecking: Bool, isFocused: Bool,
                                    screenTimeAuthorized: Bool, monitoringNeedsAttention: Bool,
                                    scheduleActive: Bool) -> Bool {
        !isChecking && !isFocused && screenTimeAuthorized && !monitoringNeedsAttention && scheduleActive
            && state.enabled && !state.recoveryPaused
            && (state.rule?.placeMode == .anywhere || (state.rule?.placeMode == .gps && state.rule?.hasPlace == true))
    }

    func canStartRuleFocus(_ entry: AppliedRuleRuntime) -> Bool {
        guard screenTimeAuthorized, !isCheckingPlace, quickEndsAt == nil, intervalState == nil else { return false }
        guard entry.rule.effectiveKind == .schedule, entry.rule.placeMode != .nfc else { return false }
        guard !isRuntimeEntryShielding(entry) else { return false }
        guard RestrictionPolicy.isScheduleActive(at: .now, rule: entry.rule) else { return false }
        if entry.rule.placeMode == .gps {
            return entry.rule.hasPlace && !placeMonitoringNeedsAttention
        }
        return true
    }

    var placeArrivalText: String? {
        let state = SharedState.runtime
        if isCheckingPlace { return roomString("Checking your location…") }
        let liveEntries = state.effectiveRules
        let gpsEntry = liveEntries.first {
            $0.rule.placeMode == .gps && !isRuntimeEntryShielding($0) && RestrictionPolicy.isScheduleActive(at: .now, rule: $0.rule)
        } ?? liveEntries.first { $0.rule.placeMode == .gps && !isRuntimeEntryShielding($0) }
        guard let entry = gpsEntry ?? (state.enabled && !state.recoveryPaused && state.rule?.placeMode == .gps && !isFocused
            ? AppliedRuleRuntime(rule: state.rule!, slot: 0, generation: state.generation, insidePlace: state.insidePlace, confirmedInsidePlace: state.confirmedInsidePlace, placeObservedAt: state.placeObservedAt)
            : nil) else {
            return nil
        }
        if placeMonitoringNeedsAttention { return roomString("Check Always and Precise Location in Settings.") }
        guard RestrictionPolicy.isScheduleActive(at: .now, rule: entry.rule) else { return nil }
        guard let observed = entry.placeObservedAt,
              (0...30).contains(Date.now.timeIntervalSince(observed)) else {
            return nil
        }
        return entry.insidePlace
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

    // One session at a time: Quick/Interval focus cannot start over a rule session, and a rule cannot start over it.
    @discardableResult
    func startQuickFocus(minutes: Int, lockMode: FocusLockMode? = nil) -> Bool {
        guard QuickFocus.durations.contains(minutes), quickEndsAt == nil, intervalState == nil else { return false }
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

    @discardableResult
    func startIntervalFocus(preset: IntervalPreset, rounds: Int, lockMode: FocusLockMode? = nil) -> Bool {
        guard quickEndsAt == nil, intervalState == nil else { return false }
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
        let clampedRounds = min(max(rounds, preset.roundRange.lowerBound), preset.roundRange.upperBound)
        let focusEnd = now.addingTimeInterval(TimeInterval(preset.focusMinutes * 60))

#if !targetEnvironment(simulator)
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        do {
            let center = DeviceActivityCenter()
            try center.startMonitoring(.quickFocus, during: DeviceActivitySchedule(
                intervalStart: utc.dateComponents(parts, from: now),
                intervalEnd: utc.dateComponents(parts, from: focusEnd),
                repeats: false
            ))
            if clampedRounds > 1 {
                let breakEnd = focusEnd.addingTimeInterval(TimeInterval(preset.breakMinutes * 60))
                let resumeEnd = breakEnd.addingTimeInterval(TimeInterval(preset.focusMinutes * 60))
                try center.startMonitoring(.intervalResume, during: DeviceActivitySchedule(
                    intervalStart: utc.dateComponents(parts, from: focusEnd),
                    intervalEnd: utc.dateComponents(parts, from: resumeEnd),
                    repeats: false,
                    warningTime: DateComponents(minute: preset.focusMinutes)
                ))
            }
        } catch {
            DeviceActivityCenter().stopMonitoring([.quickFocus, .intervalResume])
            reportError(roomString("Could not start Quick focus. Check Screen Time and try again."))
            return false
        }
#endif

        let started = QuickFocus.beginInterval(
            quickSelection,
            preset: preset,
            rounds: clampedRounds,
            lockMode: resolvedLockMode,
            now: now
        )
        scheduleIntervalNotifications(for: started)
        RoomHaptics.focusStarted()
        refresh()
        let endText = started.phaseEndsAt.formatted(date: .omitted, time: .shortened)
        message = resolvedLockMode == .deepLock
            ? roomString("quick_focus_deep_lock_started", endText)
            : roomString("Quick focus is on until %@.", endText)
        return true
    }

    func skipIntervalBreak() {
        guard let current = QuickFocus.intervalState, current.phase == .rest else { return }
        let now = Date.now
#if !targetEnvironment(simulator)
        let center = DeviceActivityCenter()
        center.stopMonitoring([.quickFocus, .intervalResume])
        let focusEnd = now.addingTimeInterval(TimeInterval(current.preset.focusMinutes * 60))
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        do {
            try center.startMonitoring(.quickFocus, during: DeviceActivitySchedule(
                intervalStart: utc.dateComponents(parts, from: now),
                intervalEnd: utc.dateComponents(parts, from: focusEnd),
                repeats: false
            ))
            if current.currentRound + 1 < current.totalRounds {
                let breakEnd = focusEnd.addingTimeInterval(TimeInterval(current.preset.breakMinutes * 60))
                let resumeEnd = breakEnd.addingTimeInterval(TimeInterval(current.preset.focusMinutes * 60))
                try center.startMonitoring(.intervalResume, during: DeviceActivitySchedule(
                    intervalStart: utc.dateComponents(parts, from: focusEnd),
                    intervalEnd: utc.dateComponents(parts, from: resumeEnd),
                    repeats: false,
                    warningTime: DateComponents(minute: current.preset.focusMinutes)
                ))
            }
        } catch {
            center.stopMonitoring([.quickFocus, .intervalResume])
            ensureIntervalResumeMonitor(for: current)
            reportError(roomString("Could not start Quick focus. Check Screen Time and try again."))
            return
        }
#endif
        guard let updated = QuickFocus.skipBreak(at: now) else { return }
        scheduleIntervalNotifications(for: updated)
        RoomHaptics.focusStarted()
        refresh()
    }

    func endIntervalCycle() {
        endQuickFocus()
    }

    func endQuickFocus() {
        let hadActiveFocusPhase = quickEndsAt != nil
            && (intervalState == nil || intervalState?.phase == .focus)
        if hadActiveFocusPhase {
            FocusStatsStore.recordEarlyExit()
        }
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.quickFocus, .intervalResume])
#endif
        Task { [weak self] in await self?.clearIntervalNotifications() }
        QuickFocus.finish(completed: false)
        RoomHaptics.selection()
        refresh()
        message = roomString("Restrictions cleared. Check that your apps open.")
    }

    private func refreshQuickFocus() {
        QuickFocus.reconcile()
        quickStartedAt = QuickFocus.startedAt
        quickEndsAt = QuickFocus.endsAt
        intervalState = QuickFocus.intervalState
        if let state = intervalState {
            ensureIntervalResumeMonitor(for: state)
        }
        quickEndTask?.cancel()
        let boundary = intervalState?.phaseEndsAt ?? quickEndsAt
        guard let end = boundary else { return }
        quickEndTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(max(0, end.timeIntervalSinceNow) + 0.25))
            guard !Task.isCancelled else { return }
            self?.refresh()
        }
    }

    private func ensureIntervalResumeMonitor(for state: QuickFocus.IntervalState) {
#if !targetEnvironment(simulator)
        guard screenTimeAuthorized else { return }
        let center = DeviceActivityCenter()
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        if state.phase == .rest, state.currentRound < state.totalRounds {
            if center.schedule(for: .intervalResume) == nil {
                let resumeEnd = state.phaseEndsAt.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
                try? center.startMonitoring(.intervalResume, during: DeviceActivitySchedule(
                    intervalStart: utc.dateComponents(parts, from: state.phaseStartedAt),
                    intervalEnd: utc.dateComponents(parts, from: resumeEnd),
                    repeats: false,
                    warningTime: DateComponents(minute: state.preset.focusMinutes)
                ))
            }
            return
        }
        if state.phase == .focus, state.phaseEndsAt > .now {
            if center.schedule(for: .quickFocus) == nil {
                let start = max(state.phaseStartedAt, Date.now.addingTimeInterval(-60))
                try? center.startMonitoring(.quickFocus, during: DeviceActivitySchedule(
                    intervalStart: utc.dateComponents(parts, from: start),
                    intervalEnd: utc.dateComponents(parts, from: state.phaseEndsAt),
                    repeats: false
                ))
            }
            if state.currentRound < state.totalRounds, center.schedule(for: .intervalResume) == nil {
                let breakEnd = state.phaseEndsAt.addingTimeInterval(TimeInterval(state.preset.breakMinutes * 60))
                let resumeEnd = breakEnd.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
                try? center.startMonitoring(.intervalResume, during: DeviceActivitySchedule(
                    intervalStart: utc.dateComponents(parts, from: state.phaseEndsAt),
                    intervalEnd: utc.dateComponents(parts, from: resumeEnd),
                    repeats: false,
                    warningTime: DateComponents(minute: state.preset.focusMinutes)
                ))
            }
        }
#endif
    }

    func startPlaceFocus() {
        let state = SharedState.runtime
        let scheduleEntries = state.effectiveRules.filter { $0.rule.effectiveKind == .schedule }
        if let startable = scheduleEntries.first(where: { canStartRuleFocus($0) }) ?? scheduleEntries.first {
            startRuleFocus(startable.rule.id)
            return
        }
        if state.rule?.placeMode == .anywhere { startTimeOnlyFocus(ruleID: state.rule?.id, generation: state.generation, state: state); return }
        requestArrivalCheck(startFocus: true, targetRuleID: state.rule?.id)
    }

    func startRuleFocus(_ ruleID: UUID) {
        guard quickEndsAt == nil && intervalState == nil else {
            reportError(roomString("End Quick focus before starting this rule."))
            return
        }
        let state = SharedState.runtime
        guard let entry = state.effectiveRules.first(where: { $0.rule.id == ruleID }) else { return }
        if entry.rule.placeMode == .anywhere {
            startTimeOnlyFocus(ruleID: entry.rule.id, generation: entry.generation, state: state)
        } else {
            requestArrivalCheck(startFocus: true, targetRuleID: entry.rule.id)
        }
    }

    func pauseRuleFocus(_ ruleID: UUID) {
        if isRuleLocked(ruleID) {
            RoomHaptics.warning()
            reportError(roomString("lock_mode_active_edit_blocked"))
            return
        }
        let wasShielding = activeRuntimes.first(where: { $0.rule.id == ruleID }).map { isRuntimeEntryShielding($0) } ?? false
        do {
            try SharedState.pauseRuleFocus(ruleID)
            if wasShielding {
                FocusStatsStore.recordEarlyExit()
            }
            RoomHaptics.selection()
            refresh()
            message = roomString("Restrictions cleared. Check that your apps open.")
        } catch {
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Access was cleared, but recovery could not be saved. Try restoring access again."))
        }
    }

    // Time-only rules never read Location: the schedule and the explicit tap are the whole condition.
    private func startTimeOnlyFocus(ruleID: UUID?, generation: UUID, state: RuntimeState) {
        guard quickEndsAt == nil, intervalState == nil else {
            reportError(roomString("End Quick focus before starting this rule."))
            return
        }
        guard state.enabled, !state.recoveryPaused, screenTimeAuthorized else {
            reportError(roomString("Allow Screen Time before activating this rule."))
            return
        }
        do {
            if let ruleID {
                try SharedState.startFocus(for: ruleID)
            } else {
                try SharedState.startPlaceFocus(generation: generation)
            }
            RoomHaptics.focusStarted()
            if FirebaseApp.app() != nil {
                Analytics.logEvent("focus_started", parameters: nil)
            }
            let resolvedMode = activeRuntimes.first(where: { $0.rule.id == ruleID })?.rule.effectiveLockMode
                ?? state.rule?.effectiveLockMode
            message = resolvedMode == .deepLock
                ? roomString("focus_deep_lock_started")
                : roomString("Focus started. You can restore access at any time.")
        } catch {
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not start focus. Please try again."))
        }
        refresh()
    }

    private func requestArrivalCheck(startFocus: Bool, targetRuleID: UUID? = nil) {
        guard !isCheckingPlace else { return }
        if startFocus && (quickEndsAt != nil || intervalState != nil) {
            reportError(roomString("End Quick focus before starting this rule."))
            return
        }
        let state = SharedState.runtime
        let gpsEntries = state.effectiveRules.filter { $0.rule.placeMode == .gps && $0.rule.hasPlace }
        let targetEntry = targetRuleID.flatMap { id in gpsEntries.first(where: { $0.rule.id == id }) } ?? gpsEntries.first
        guard !gpsEntries.isEmpty, targetEntry != nil else {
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
        locationCheckGenerations = Dictionary(uniqueKeysWithValues: gpsEntries.map { ($0.rule.id, $0.generation) })
        pendingStartRuleID = startFocus ? targetEntry?.rule.id : nil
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
        locationCheckGenerations = [:]
        pendingStartRuleID = nil
        isCheckingPlace = false
    }

    private func updatePlaceArrival(_ location: CLLocation) {
        guard !locationCheckGenerations.isEmpty else { return }
        let startRuleID = pendingStartRuleID
        let checkedGenerations = locationCheckGenerations
        let state = SharedState.runtime
        let gpsEntries = state.effectiveRules.filter { $0.rule.placeMode == .gps }
        guard !gpsEntries.isEmpty else { cancelArrivalCheck(); return }
        guard locationManager.accuracyAuthorization == .fullAccuracy,
              locationManager.authorizationStatus == .authorizedAlways else {
            cancelArrivalCheck()
            failOpenLocation(roomString("Check Always and Precise Location in Settings."))
            return
        }
        let now = Date.now
        let sampleDate = location.timestamp > now && location.timestamp.timeIntervalSince(now) <= 2 ? now : location.timestamp

        var results: [(AppliedRuleRuntime, Bool)] = []
        for entry in gpsEntries {
            guard checkedGenerations[entry.rule.id] == entry.generation else { continue }
            let center = CLLocation(latitude: entry.rule.placeLatitude, longitude: entry.rule.placeLongitude)
            guard let inside = RestrictionPolicy.placePresence(
                distance: location.distance(from: center),
                horizontalAccuracy: location.horizontalAccuracy,
                sampleDate: sampleDate,
                now: now,
                wasInside: entry.insidePlace
            ) else {
                if !retriedArrivalSample {
                    retriedArrivalSample = true
                    locationManager.requestLocation()
                    return
                }
                cancelArrivalCheck()
                reportTransientLocationFailure(roomString("Location could not be confirmed. Check again near a window or outside."))
                return
            }
            results.append((entry, inside))
        }

        cancelArrivalCheck()
        monitorDiagnosticActive = false
        placeMonitoringNeedsAttention = false
        for (entry, inside) in results {
            SharedState.setInsidePlace(inside, ruleID: entry.rule.id, generation: entry.generation, confirmed: true, observedAt: sampleDate)
        }
        if let startRuleID, quickEndsAt == nil, intervalState == nil,
           let target = results.first(where: { $0.0.rule.id == startRuleID })?.0 {
            do {
                try SharedState.startFocus(for: target.rule.id)
                RoomHaptics.focusStarted()
                if FirebaseApp.app() != nil {
                    Analytics.logEvent("focus_started", parameters: nil)
                }
                message = target.rule.effectiveLockMode == .deepLock
                    ? roomString("focus_deep_lock_started")
                    : roomString("Focus started. You can restore access at any time.")
            } catch {
                reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Could not start focus. Please try again."))
            }
        }
        refresh()
    }

    func safetyRelease(forcePause: Bool = false) {
        let wasManualActiveExit = !forcePause
            && screenTimeAuthorized
            && !SharedState.rulesStorageError
            && !placeMonitoringNeedsAttention
            && (isFocused || quickEndsAt != nil || intervalState?.phase == .focus)

        cancelArrivalCheck()
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.quickFocus, .intervalResume])
#endif
        Task { [weak self] in await self?.clearIntervalNotifications() }
        QuickFocus.finish(completed: false)
        quickStartedAt = nil
        quickEndsAt = nil
        intervalState = nil
        let liveRules = SharedState.activeRules
        let anyRuleActiveNow = liveRules.contains {
            ($0.rule.effectiveKind == .schedule
                && RestrictionPolicy.isScheduleActive(at: .now, rule: $0.rule)
                && ($0.focusOccurrenceStart != nil || $0.rule.isAutoStart || $0.insidePlace))
                || $0.isDailyLimitReached(at: .now)
                || $0.isOpenLimitActive(at: .now)
        }
        let pause = forcePause || liveRules.isEmpty || !anyRuleActiveNow || !screenTimeAuthorized
            || placeMonitoringNeedsAttention || SharedState.rulesStorageError
        if pause {
            stopAllSlotMonitors()
            stopLocationAutomation(forceCleanup: true)
        }
        do {
            try SharedState.restoreAccess(pause: pause)
            if wasManualActiveExit {
                FocusStatsStore.recordEarlyExit()
            }
            RoomHaptics.selection()
            refresh()
            message = roomString("Restrictions cleared. Check that your apps open.")
        } catch {
            SharedState.markEmergencyCleared(pause: pause)
            isFocused = false
            reportError(Self.localizedStorageOrActionError(error, fallbackKey: "Access was cleared, but recovery could not be saved. Try restoring access again."))
        }
    }

    func pauseAutomationWhenAccessExpired() {
        if isFocused || quickEndsAt != nil || intervalState != nil {
            SharedState.pendingPlanDowngrade = true
            return
        }
        SharedState.pendingPlanDowngrade = false
        guard SharedState.ruleEnabled else { return }
        // Preserve up to 1 Free Forever rule (Flexible, Anywhere); mark excess/Pro rules as paused by plan limit so Pro restores them.
        let runtimes = SharedState.activeRules
        var keptFreeRuleID: UUID?
        var pausedIDs = SharedState.planLimitPausedRuleIDs
        for entry in runtimes {
            let eligibleForFree = entry.rule.effectiveLockMode == .flexible && entry.rule.placeMode != .gps
            if eligibleForFree && keptFreeRuleID == nil {
                keptFreeRuleID = entry.rule.id
                pausedIDs.remove(entry.rule.id)
                continue
            }
#if !targetEnvironment(simulator)
            DeviceActivityCenter().stopMonitoring([.ruleSlot(entry.slot)])
#endif
            pausedIDs.insert(entry.rule.id)
            try? SharedState.disableRule(entry.rule.id)
        }
        SharedState.planLimitPausedRuleIDs = pausedIDs
        planLimitPausedRuleIDs = pausedIDs
        if keptFreeRuleID == nil {
            stopAllSlotMonitors()
            stopLocationAutomation(forceCleanup: true)
            try? SharedState.restoreAccess(pause: true)
        }
        refresh()
    }

    @discardableResult
    func restorePlanLimitPausedRules() -> Bool {
        SharedState.pendingPlanDowngrade = false
        let pausedIDs = SharedState.planLimitPausedRuleIDs
        guard !pausedIDs.isEmpty else { return false }
        var remaining = pausedIDs
        var restoredAny = false
        for id in pausedIDs {
            guard rules.contains(where: { $0.id == id }) else {
                remaining.remove(id)
                continue
            }
            if applyOrEnableRule(id, replaceAll: false, feedbackSuccess: false) {
                remaining.remove(id)
                restoredAny = true
            }
        }
        SharedState.planLimitPausedRuleIDs = remaining
        planLimitPausedRuleIDs = remaining
        refresh()
        return restoredAny
    }

#if DEBUG && targetEnvironment(simulator)
    func startDebugActiveFocusPreview() {
        simulatorScreenTimeAuthorized = true
        simulatorQuickCount = 4
        let now = Date.now
        let end = now.addingTimeInterval(24 * 60 + 18)
        debugPreviewDisplayEndTime = Calendar.current.date(bySettingHour: 10, minute: 5, second: 0, of: now) ?? end
        QuickFocus.begin(FamilyActivitySelection(), until: end, lockMode: .deepLock, startedAt: now.addingTimeInterval(-42))
        quickLockMode = .deepLock
        refresh()
    }

    func startDebugCooldownShieldingPreview() {
        simulatorScreenTimeAuthorized = true
        simulatorSelectionCount = 1
        try? SharedState.deactivate()
        let nowMin = Self.minutes(from: .now)
        let startMin = (nowMin + 1440 - 60) % 1440
        let endMin = (nowMin + 120) % 1440
        let rule = FocusRule(
            id: UUID(uuidString: "33333333-3333-3333-3333-333333333333") ?? UUID(),
            name: "Cooldown Focus",
            selection: FamilyActivitySelection(),
            targetCount: 1,
            startMinutes: startMin,
            endMinutes: endMin,
            placeMode: .anywhere,
            hasPlace: false,
            placeLatitude: 0,
            placeLongitude: 0,
            nfcConfigured: false,
            preventAppRemoval: false,
            days: RestrictionPolicy.everyDay,
            lockMode: .cooldown,
            kind: .schedule,
            dailyLimitMinutes: nil,
            autoStart: false,
            templateID: nil
        )
        try? SharedState.saveRules([rule])
        rules = [rule]
        _ = try? SharedState.enableRule(rule)
        try? SharedState.startFocus(for: rule.id)
        refresh()
    }

    func startDebugOpenLimitPreview(locked: Bool) {
        simulatorScreenTimeAuthorized = true
        simulatorSelectionCount = 2
        OpenCountLedger.resetAll()
        try? SharedState.deactivate()

        let instaKey = "preview.instagram"
        let youtubeKey = "preview.youtube"
        debugPreviewOpenLimitNames = [
            instaKey: "Instagram",
            youtubeKey: "YouTube"
        ]

        let instaRule = FocusRule(
            id: UUID(uuidString: "11111111-1111-1111-1111-111111111111") ?? UUID(),
            name: "Instagram",
            selection: FamilyActivitySelection(),
            targetCount: 1,
            startMinutes: 0,
            endMinutes: 1439,
            placeMode: .anywhere,
            hasPlace: false,
            placeLatitude: 0,
            placeLongitude: 0,
            nfcConfigured: false,
            preventAppRemoval: false,
            days: RestrictionPolicy.everyDay,
            lockMode: locked ? .deepLock : .cooldown,
            kind: .openLimit,
            dailyLimitMinutes: nil,
            autoStart: false,
            templateID: nil,
            dailyOpenLimit: 3,
            openPassMinutes: 5,
            perAppOpenLimits: [instaKey: 3]
        )

        let youtubeRule = FocusRule(
            id: UUID(uuidString: "22222222-2222-2222-2222-222222222222") ?? UUID(),
            name: "YouTube",
            selection: FamilyActivitySelection(),
            targetCount: 1,
            startMinutes: 0,
            endMinutes: 1439,
            placeMode: .anywhere,
            hasPlace: false,
            placeLatitude: 0,
            placeLongitude: 0,
            nfcConfigured: false,
            preventAppRemoval: false,
            days: RestrictionPolicy.everyDay,
            lockMode: .flexible,
            kind: .openLimit,
            dailyLimitMinutes: nil,
            autoStart: false,
            templateID: nil,
            dailyOpenLimit: 5,
            openPassMinutes: 5,
            perAppOpenLimits: [youtubeKey: 5]
        )

        try? SharedState.saveRules([instaRule, youtubeRule])
        rules = [instaRule, youtubeRule]
        _ = try? SharedState.enableRule(instaRule)
        _ = try? SharedState.enableRule(youtubeRule)

        let now = Date.now
        let snapshot = OpenCountSnapshot(
            rules: [
                OpenCountRuleSnapshot(
                    ruleID: instaRule.id,
                    slot: 0,
                    lockModeRaw: instaRule.effectiveLockMode.rawValue,
                    activeDays: instaRule.activeDays,
                    defaultLimit: 3,
                    passMinutes: 5,
                    perAppLimits: [instaKey: 3],
                    coveredTokenKeys: [instaKey],
                    coveredCategoryKeys: []
                ),
                OpenCountRuleSnapshot(
                    ruleID: youtubeRule.id,
                    slot: 1,
                    lockModeRaw: youtubeRule.effectiveLockMode.rawValue,
                    activeDays: youtubeRule.activeDays,
                    defaultLimit: 5,
                    passMinutes: 5,
                    perAppLimits: [youtubeKey: 5],
                    coveredTokenKeys: [youtubeKey],
                    coveredCategoryKeys: []
                )
            ]
        )
        OpenCountLedger.syncSnapshot(snapshot, at: now, mutateStores: false)

        let instaOpens = locked ? 3 : 1
        for i in 0..<instaOpens {
            let t = now.addingTimeInterval(TimeInterval(-4800 + i * 1200))
            _ = OpenCountLedger.consumeOpenPass(forTokenKey: instaKey, at: t, mutateStores: false)
            _ = OpenCountLedger.reapplyActivePassesOnAppForeground(at: t.addingTimeInterval(60), mutateStores: false)
        }
        let youtubeOpens = locked ? 1 : 2
        for i in 0..<youtubeOpens {
            let t = now.addingTimeInterval(TimeInterval(-1800 + i * 600))
            _ = OpenCountLedger.consumeOpenPass(forTokenKey: youtubeKey, at: t, mutateStores: false)
            _ = OpenCountLedger.reapplyActivePassesOnAppForeground(at: t.addingTimeInterval(60), mutateStores: false)
        }

        refresh()
    }
#endif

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
            // Transient cross-process lock contention (e.g. DeviceActivityMonitor at boundary): bounded retry without pausing.
            guard lockRetryCount < 5 else {
                lockRetryCount = 0
                reportError(SharedState.StorageError.unavailable.localizedDescription)
                return
            }
            lockRetryCount += 1
            lockRetryTask?.cancel()
            lockRetryTask = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled else { return }
                self?.refresh()
            }
            return
        } catch {
            lockRetryCount = 0
            stopAllSlotMonitors()
            try? SharedState.restoreAccess(pause: true)
            SharedState.clearRestrictions()
            isFocused = false
            activeRuntimes = []
            enabledRuleIDs = []
            activeRuleID = nil
            reportError(roomString("Saved data needs attention. Originals are kept and restrictions are cleared."))
            return
        }
        lockRetryCount = 0
        activeRuntimes = state.effectiveRules
        enabledRuleIDs = Set(state.effectiveRules.map(\.rule.id))
        activeRuleID = state.effectiveRules.first?.rule.id ?? state.rule?.id
        synchronizeLocationAutomation()
        if screenTimeAuthorized {
            synchronizeSlotMonitors(for: state.effectiveRules)
            SharedState.reconcileRestrictions()
        } else if screenTimeStatus == .denied {
            // Only pause/clear on confirmed revocation, not transient cold-launch .notDetermined before XPC settles.
            stopAllSlotMonitors()
#if !targetEnvironment(simulator)
            DeviceActivityCenter().stopMonitoring([.quickFocus, .intervalResume])
#endif
            Task { [weak self] in await self?.clearIntervalNotifications() }
            QuickFocus.finish(completed: false)
            quickStartedAt = nil
            quickEndsAt = nil
            intervalState = nil
            stopLocationAutomation(forceCleanup: true)
            try? SharedState.restoreAccess(pause: true)
            SharedState.clearAllRestrictions()
        }
        let current = SharedState.runtime
        activeRuntimes = current.effectiveRules
        enabledRuleIDs = Set(current.effectiveRules.map(\.rule.id))
        activeRuleID = current.effectiveRules.first?.rule.id ?? current.rule?.id
        isFocused = screenTimeAuthorized && activeRuntimes.contains { isRuntimeEntryShielding($0) }
        planLimitPausedRuleIDs = SharedState.planLimitPausedRuleIDs
        focusStats = FocusStatsStore.snapshot()
        insightsSnapshot = FocusStatsStore.insightsSnapshot()
        openCountRevision &+= 1
        if SharedState.pendingPlanDowngrade, !isRunningPendingDowngrade,
           !isFocused, quickEndsAt == nil, intervalState == nil {
            isRunningPendingDowngrade = true
            defer { isRunningPendingDowngrade = false }
            pauseAutomationWhenAccessExpired()
            return
        }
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
        let gpsEntries = activeRuntimes.filter { $0.rule.placeMode == .gps && $0.rule.hasPlace }
        guard !gpsEntries.isEmpty,
              locationManager.authorizationStatus == .authorizedAlways,
              locationManager.accuracyAuthorization == .fullAccuracy
        else { return }

        let targetIDs = Set(gpsEntries.map { "place-" + $0.generation.uuidString })
        pendingPlaceReplacement = pendingPlaceReplacement || replacingSavedCondition
        if placeMonitor != nil && monitoredPlaceIdentifiers == targetIDs && !pendingPlaceReplacement { return }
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
        let gpsEntries = SharedState.activeRules.filter { $0.rule.placeMode == .gps && $0.rule.hasPlace }
        let expected = Dictionary(uniqueKeysWithValues: gpsEntries.map { ("place-" + $0.generation.uuidString, $0) })
        let expectedIDs = Set(expected.keys)
        let monitor = await Self.obtainPlaceMonitor()
        placeMonitor = monitor
        guard !expected.isEmpty else {
            openingPlaceMonitor = false
            return
        }
        if placeMonitorTask == nil { listenForPlaceEvents(from: monitor) }
        pendingPlaceReplacement = false
        let existing = await monitor.identifiers
        for old in existing where !expectedIDs.contains(old) {
            await monitor.remove(old)
        }
        for (identifier, entry) in expected {
            if !existing.contains(identifier) || !monitoredPlaceIdentifiers.contains(identifier) {
                await monitor.add(CLMonitor.CircularGeographicCondition(
                    center: CLLocationCoordinate2D(latitude: entry.rule.placeLatitude, longitude: entry.rule.placeLongitude),
                    radius: 200), identifier: identifier)
            }
        }
        monitoredPlaceIdentifiers = expectedIDs
        for identifier in expectedIDs {
            if let record = await monitor.record(for: identifier) { handlePlaceEvent(record.lastEvent) }
        }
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
        let activeIDs = Set(SharedState.activeRules.filter { $0.rule.placeMode == .gps }.map { "place-" + $0.generation.uuidString })
        guard activeIDs.contains(event.identifier) else { return }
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
        let hasGPSRules = activeRuntimes.contains { $0.rule.placeMode == .gps && $0.rule.hasPlace }
        guard hasGPSRules else {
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
        let oldIdentifiers = monitoredPlaceIdentifiers
        monitoredPlaceIdentifiers = []
        if wasRunning, let placeMonitor, !oldIdentifiers.isEmpty {
            Task {
                for id in oldIdentifiers {
                    await placeMonitor.remove(id)
                }
            }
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
        guard !activeRuntimes.isEmpty else { return }
        let now = Date.now
        var nextBoundary: Date?
        for entry in activeRuntimes {
            if entry.rule.effectiveKind == .dailyLimit {
                if let midnight = RestrictionPolicy.nextMidnight(after: now) {
                    nextBoundary = min(nextBoundary ?? midnight, midnight)
                }
            } else if entry.rule.effectiveKind == .openLimit {
                for key in openLimitTrackedTokenKeys(for: entry.rule) {
                    let status = OpenCountLedger.status(forTokenKey: key, at: now)
                    if let reset = status.nextResetAt, reset > now {
                        nextBoundary = min(nextBoundary ?? reset, reset)
                    }
                    if let expiry = status.activePassExpiresAt, expiry > now {
                        nextBoundary = min(nextBoundary ?? expiry, expiry)
                    }
                }
                if let midnight = RestrictionPolicy.nextMidnight(after: now) {
                    nextBoundary = min(nextBoundary ?? midnight, midnight)
                }
            } else {
                if RestrictionPolicy.isScheduleActive(at: now, rule: entry.rule),
                   let end = RestrictionPolicy.nextScheduleEnd(after: now, endMinutes: entry.rule.endMinutes) {
                    nextBoundary = min(nextBoundary ?? end, end)
                } else if let start = RestrictionPolicy.nextScheduleStart(after: now, rule: entry.rule) {
                    nextBoundary = min(nextBoundary ?? start, start)
                }
            }
        }
        guard let boundary = nextBoundary else { return }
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
