import Darwin
import CryptoKit
import DeviceActivity
import FamilyControls
import Foundation
import ManagedSettings
import UserNotifications

extension DeviceActivityName {
    static let roomDNS = Self("roomdns.daily-focus")
    static let quickFocus = Self("roomdns.quick-focus")
    static let intervalResume = Self("offzone.interval-resume")

    static func ruleSlot(_ slot: Int) -> Self {
        Self("offzone.rule.\(slot)")
    }

    static func slot(for activity: DeviceActivityName) -> Int? {
        let prefix = "offzone.rule."
        guard activity.rawValue.hasPrefix(prefix),
              let slot = Int(activity.rawValue.dropFirst(prefix.count)),
              (0..<SharedState.maxConcurrentRules).contains(slot) else {
            return nil
        }
        return slot
    }
}

extension ManagedSettingsStore.Name {
    static let roomDNS = Self("roomdns.focus")
    static let quickFocus = Self("roomdns.quick-focus")

    static func ruleSlot(_ slot: Int) -> Self {
        Self("offzone.slot.\(slot)")
    }
}

extension DeviceActivityEvent.Name {
    static func dailyThreshold(_ slot: Int) -> Self {
        Self("offzone.daily.threshold.\(slot)")
    }

    static func dailyMilestone(_ slot: Int, _ quarter: Int) -> Self {
        Self("offzone.daily.milestone.\(slot).\(quarter)")
    }

    static func parseDailyEvent(_ name: DeviceActivityEvent.Name) -> (slot: Int, quarter: Int?)? {
        let thresholdPrefix = "offzone.daily.threshold."
        if name.rawValue.hasPrefix(thresholdPrefix),
           let slot = Int(name.rawValue.dropFirst(thresholdPrefix.count)),
           (0..<SharedState.maxConcurrentRules).contains(slot) {
            return (slot, nil)
        }
        let milestonePrefix = "offzone.daily.milestone."
        if name.rawValue.hasPrefix(milestonePrefix) {
            let parts = name.rawValue.dropFirst(milestonePrefix.count).split(separator: ".")
            if parts.count == 2,
               let slot = Int(parts[0]),
               let quarter = Int(parts[1]),
               (0..<SharedState.maxConcurrentRules).contains(slot),
               (1...3).contains(quarter) {
                return (slot, quarter)
            }
        }
        return nil
    }
}

enum FocusLockMode: String, Codable, CaseIterable, Identifiable {
    case deepLock
    case cooldown
    case flexible

    var id: String { rawValue }
    static let cooldownSeconds = 45

    var enforcesAppRemovalLock: Bool { self == .deepLock }
    var allowsEarlyExit: Bool { self != .deepLock }

    var precedenceRank: Int {
        switch self {
        case .flexible: 0
        case .cooldown: 1
        case .deepLock: 2
        }
    }
}

enum RuleKind: String, Codable, CaseIterable {
    case schedule
    case dailyLimit
    case openLimit
}

enum SmartTemplateID: String, Codable, CaseIterable, Identifiable {
    case deepWork
    case sleepShield
    case socialLimit
    case studyZone

    var id: String { rawValue }
}

struct SmartRuleTemplate: Identifiable, Equatable {
    let id: SmartTemplateID
    let nameKey: String
    let kind: RuleKind
    let startMinutes: Int
    let endMinutes: Int
    let dailyLimitMinutes: Int
    let days: Int
    let placeMode: PlaceMode
    let lockMode: FocusLockMode
    let autoStart: Bool
    let symbol: String

    static let all: [SmartRuleTemplate] = [
        .init(
            id: .deepWork,
            nameKey: "template_deep_work",
            kind: .schedule,
            startMinutes: 9 * 60,
            endMinutes: 12 * 60,
            dailyLimitMinutes: 30,
            days: RestrictionPolicy.weekdays,
            placeMode: .anywhere,
            lockMode: .deepLock,
            autoStart: false,
            symbol: "desktopcomputer"
        ),
        .init(
            id: .sleepShield,
            nameKey: "template_sleep_shield",
            kind: .schedule,
            startMinutes: 23 * 60,
            endMinutes: 7 * 60,
            dailyLimitMinutes: 30,
            days: RestrictionPolicy.everyDay,
            placeMode: .anywhere,
            lockMode: .cooldown,
            autoStart: true,
            symbol: "moon.stars.fill"
        ),
        .init(
            id: .socialLimit,
            nameKey: "template_social_limit",
            kind: .dailyLimit,
            startMinutes: 0,
            endMinutes: 23 * 60 + 59,
            dailyLimitMinutes: 30,
            days: RestrictionPolicy.everyDay,
            placeMode: .anywhere,
            lockMode: .cooldown,
            autoStart: false,
            symbol: "hourglass"
        ),
        .init(
            id: .studyZone,
            nameKey: "template_study_zone",
            kind: .schedule,
            startMinutes: 9 * 60,
            endMinutes: 21 * 60,
            dailyLimitMinutes: 30,
            days: RestrictionPolicy.everyDay,
            placeMode: .gps,
            lockMode: .deepLock,
            autoStart: false,
            symbol: "location.fill"
        ),
    ]

    static func template(for id: SmartTemplateID) -> SmartRuleTemplate {
        all.first { $0.id == id } ?? all[0]
    }
}

enum IntervalPreset: String, Codable, CaseIterable, Identifiable {
    case pomo25
    case pomo50
    case pomo90

    var id: String { rawValue }

    var focusMinutes: Int {
        switch self {
        case .pomo25: 25
        case .pomo50: 50
        case .pomo90: 90
        }
    }

    var breakMinutes: Int {
        switch self {
        case .pomo25: 5
        case .pomo50: 10
        case .pomo90: 15
        }
    }

    var defaultRounds: Int {
        switch self {
        case .pomo25: 4
        case .pomo50: 2
        case .pomo90: 2
        }
    }

    var maxRounds: Int {
        switch self {
        case .pomo25: 6
        case .pomo50: 4
        case .pomo90: 3
        }
    }

    var roundRange: ClosedRange<Int> { 1...maxRounds }
}

enum IntervalPhase: String, Codable {
    case focus
    case rest
}

struct FocusStatsSnapshot: Equatable {
    let todayMinutes: Int
    let totalMinutes: Int
    let completedSessions: Int
    let streakDays: Int
}

struct DailyFocusPoint: Equatable, Identifiable {
    let dayKey: String
    let date: Date
    let shortWeekday: String
    let minutes: Int
    let sessions: Int

    var id: String { dayKey }
}

struct FocusInsightsSnapshot: Equatable {
    let todayMinutes: Int
    let weekMinutes: Int
    let totalMinutes: Int
    let completedSessions: Int
    let earlyExitCount: Int
    let streakDays: Int
    let completionRatePercent: Int?
    let last7Days: [DailyFocusPoint]
}

enum FocusStatsStore {
    private static let dailyMinutesKey = "focusStats.dailyMinutes"
    private static let dailySessionsKey = "focusStats.dailySessions"
    private static let totalSessionsKey = "focusStats.totalSessions"
    private static let earlyExitsKey = "focusStats.earlyExits"
    private static let recordedKeysKey = "focusStats.recordedSessionKeys"

    static func dayKey(for date: Date, calendar: Calendar = .current) -> String {
        let c = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    static func recordCompletedSession(
        sessionKey: String,
        minutes: Int,
        endedAt: Date = .now,
        calendar: Calendar = .current,
        defaults: UserDefaults = SharedState.defaults
    ) {
        let clamped = min(max(minutes, 0), 24 * 60)
        guard clamped > 0, !sessionKey.isEmpty else { return }
        var recorded = defaults.stringArray(forKey: recordedKeysKey) ?? []
        guard !recorded.contains(sessionKey) else { return }
        recorded.append(sessionKey)
        if recorded.count > 96 { recorded = Array(recorded.suffix(96)) }
        defaults.set(recorded, forKey: recordedKeysKey)

        let key = dayKey(for: endedAt, calendar: calendar)
        var daily = (defaults.dictionary(forKey: dailyMinutesKey) as? [String: Int]) ?? [:]
        daily[key, default: 0] += clamped
        defaults.set(daily, forKey: dailyMinutesKey)

        var dailySessions = (defaults.dictionary(forKey: dailySessionsKey) as? [String: Int]) ?? [:]
        dailySessions[key, default: 0] += 1
        defaults.set(dailySessions, forKey: dailySessionsKey)

        defaults.set(defaults.integer(forKey: totalSessionsKey) + 1, forKey: totalSessionsKey)
    }

    static func recordEarlyExit(defaults: UserDefaults = SharedState.defaults) {
        defaults.set(max(0, defaults.integer(forKey: earlyExitsKey)) + 1, forKey: earlyExitsKey)
    }

    static func snapshot(
        at now: Date = .now,
        calendar: Calendar = .current,
        defaults: UserDefaults = SharedState.defaults
    ) -> FocusStatsSnapshot {
        let daily = (defaults.dictionary(forKey: dailyMinutesKey) as? [String: Int]) ?? [:]
        let todayStart = calendar.startOfDay(for: now)
        let todayKey = dayKey(for: todayStart, calendar: calendar)
        let todayMinutes = max(0, daily[todayKey] ?? 0)
        let totalMinutes = daily.values.reduce(0) { $0 + max(0, $1) }
        let completedSessions = max(0, defaults.integer(forKey: totalSessionsKey))

        var streak = 0
        var cursor: Date?
        if todayMinutes > 0 {
            cursor = todayStart
        } else if let yesterday = calendar.date(byAdding: .day, value: -1, to: todayStart),
                  (daily[dayKey(for: yesterday, calendar: calendar)] ?? 0) > 0 {
            cursor = yesterday
        }
        while let day = cursor, (daily[dayKey(for: day, calendar: calendar)] ?? 0) > 0 {
            streak += 1
            cursor = calendar.date(byAdding: .day, value: -1, to: day)
        }

        return FocusStatsSnapshot(
            todayMinutes: todayMinutes,
            totalMinutes: totalMinutes,
            completedSessions: completedSessions,
            streakDays: streak
        )
    }

    static func recentSummary(
        days: Int = 14,
        at now: Date = .now,
        calendar: Calendar = .current,
        defaults: UserDefaults = SharedState.defaults
    ) -> (minutes: Int, sessions: Int) {
        let clampedDays = max(1, days)
        let daily = (defaults.dictionary(forKey: dailyMinutesKey) as? [String: Int]) ?? [:]
        let dailySessions = (defaults.dictionary(forKey: dailySessionsKey) as? [String: Int]) ?? [:]
        let todayStart = calendar.startOfDay(for: now)
        var minutes = 0
        var sessions = 0
        for offset in (-(clampedDays - 1))...0 {
            guard let day = calendar.date(byAdding: .day, value: offset, to: todayStart) else { continue }
            let key = dayKey(for: day, calendar: calendar)
            minutes += max(0, daily[key] ?? 0)
            sessions += max(0, dailySessions[key] ?? 0)
        }
        return (minutes, sessions)
    }

    static func insightsSnapshot(
        at now: Date = .now,
        calendar: Calendar = .current,
        defaults: UserDefaults = SharedState.defaults
    ) -> FocusInsightsSnapshot {
        let base = snapshot(at: now, calendar: calendar, defaults: defaults)
        let daily = (defaults.dictionary(forKey: dailyMinutesKey) as? [String: Int]) ?? [:]
        let dailySessions = (defaults.dictionary(forKey: dailySessionsKey) as? [String: Int]) ?? [:]
        let todayStart = calendar.startOfDay(for: now)
        let symbols = calendar.shortWeekdaySymbols

        var points: [DailyFocusPoint] = []
        points.reserveCapacity(7)
        for offset in (-6)...0 {
            guard let day = calendar.date(byAdding: .day, value: offset, to: todayStart) else { continue }
            let key = dayKey(for: day, calendar: calendar)
            let weekdayIndex = max(0, min(symbols.count - 1, calendar.component(.weekday, from: day) - 1))
            points.append(DailyFocusPoint(
                dayKey: key,
                date: day,
                shortWeekday: symbols.isEmpty ? "" : symbols[weekdayIndex],
                minutes: max(0, daily[key] ?? 0),
                sessions: max(0, dailySessions[key] ?? 0)
            ))
        }

        let weekMinutes = points.reduce(0) { $0 + $1.minutes }
        let earlyExitCount = max(0, defaults.integer(forKey: earlyExitsKey))
        let attempts = base.completedSessions + earlyExitCount
        let completionRatePercent: Int? = attempts == 0
            ? nil
            : min(100, max(0, Int(round(Double(base.completedSessions) * 100.0 / Double(attempts)))))

        return FocusInsightsSnapshot(
            todayMinutes: base.todayMinutes,
            weekMinutes: weekMinutes,
            totalMinutes: base.totalMinutes,
            completedSessions: base.completedSessions,
            earlyExitCount: earlyExitCount,
            streakDays: base.streakDays,
            completionRatePercent: completionRatePercent,
            last7Days: points
        )
    }
}

// A timed, placeless session (single block or Pomodoro interval cycle) in its own store,
// so rule changes never touch it and it never touches rules.
enum QuickFocus {
    struct IntervalState: Codable, Equatable {
        let cycleID: UUID
        let preset: IntervalPreset
        var currentRound: Int
        let totalRounds: Int
        var phase: IntervalPhase
        var phaseStartedAt: Date
        var phaseEndsAt: Date
        let lockMode: FocusLockMode
    }

    static let durations = [15, 25, 50, 90] // DeviceActivity rejects intervals shorter than 15 minutes.
    private static let startKey = "quickFocus.startedAt"
    private static let endKey = "quickFocus.endsAt"
    private static let selectionKey = "quickFocus.selection"
    private static let lockModeKey = "quickFocus.lockMode"
    private static let intervalStateKey = "quickFocus.intervalState"

    static var startedAt: Date? {
        guard endsAt != nil else { return nil }
        return SharedState.defaults.object(forKey: startKey) as? Date
    }

    static var endsAt: Date? {
        (SharedState.defaults.object(forKey: endKey) as? Date).flatMap { $0 > .now ? $0 : nil }
    }

    static var intervalState: IntervalState? {
        SharedState.defaults.data(forKey: intervalStateKey)
            .flatMap { try? JSONDecoder().decode(IntervalState.self, from: $0) }
    }

    static var lockMode: FocusLockMode {
        get {
            SharedState.defaults.string(forKey: lockModeKey)
                .flatMap(FocusLockMode.init(rawValue:)) ?? .flexible
        }
        set {
            SharedState.defaults.set(newValue.rawValue, forKey: lockModeKey)
        }
    }

    static var selection: FamilyActivitySelection {
        get {
            SharedState.defaults.data(forKey: selectionKey)
                .flatMap { try? JSONDecoder().decode(FamilyActivitySelection.self, from: $0) } ?? FamilyActivitySelection()
        }
        set { SharedState.defaults.set(try? JSONEncoder().encode(newValue), forKey: selectionKey) }
    }

    static func begin(
        _ selection: FamilyActivitySelection,
        until end: Date,
        lockMode: FocusLockMode = QuickFocus.lockMode,
        startedAt: Date = .now
    ) {
        SharedState.defaults.removeObject(forKey: intervalStateKey)
        applyQuickShield(selection, until: end, lockMode: lockMode, startedAt: startedAt)
    }

    @discardableResult
    static func beginInterval(
        _ selection: FamilyActivitySelection,
        preset: IntervalPreset,
        rounds: Int,
        lockMode: FocusLockMode = QuickFocus.lockMode,
        now: Date = .now
    ) -> IntervalState {
        let clampedRounds = min(max(rounds, preset.roundRange.lowerBound), preset.roundRange.upperBound)
        let focusEnd = now.addingTimeInterval(TimeInterval(preset.focusMinutes * 60))
        let state = IntervalState(
            cycleID: UUID(),
            preset: preset,
            currentRound: 1,
            totalRounds: clampedRounds,
            phase: .focus,
            phaseStartedAt: now,
            phaseEndsAt: focusEnd,
            lockMode: lockMode
        )
        saveIntervalState(state)
        applyQuickShield(selection, until: focusEnd, lockMode: lockMode, startedAt: now)
        return state
    }

    @discardableResult
    static func skipBreak(at now: Date = .now) -> IntervalState? {
        guard var state = intervalState,
              state.phase == .rest,
              state.currentRound < state.totalRounds else {
            return nil
        }
        state.currentRound += 1
        state.phase = .focus
        state.phaseStartedAt = now
        state.phaseEndsAt = now.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
        saveIntervalState(state)
        applyQuickShield(selection, until: state.phaseEndsAt, lockMode: state.lockMode, startedAt: now)
        return state
    }

    /// Resumes the next focus round when DeviceActivityMonitor's `.intervalResume` warning fires at break end.
    @discardableResult
    static func resumeIntervalFromExtension(at now: Date = .now) -> IntervalState? {
        guard var state = intervalState else { return nil }
        guard state.phase == .rest else { return state }
        guard state.currentRound < state.totalRounds else {
            finish(completed: false)
            return nil
        }
        let nextFocusEnd = state.phaseEndsAt.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
        // Do not trap the user if the OS wakes hours after the cycle's final window passed.
        guard now < nextFocusEnd, now >= state.phaseEndsAt.addingTimeInterval(-90) else {
            if now >= nextFocusEnd {
                finish(completed: false)
                return nil
            }
            return state
        }
        state.currentRound += 1
        state.phase = .focus
        state.phaseStartedAt = now
        state.phaseEndsAt = nextFocusEnd
        saveIntervalState(state)
        applyQuickShield(selection, until: nextFocusEnd, lockMode: state.lockMode, startedAt: now)
        return state
    }

    static func finish(completed: Bool = false) {
        if completed && intervalState != nil {
            reconcile(at: .now)
            return
        }
        if completed, let rawEnd = SharedState.defaults.object(forKey: endKey) as? Date {
            let rawStart = SharedState.defaults.object(forKey: startKey) as? Date
            let minutes = rawStart.map { max(1, Int(round(rawEnd.timeIntervalSince($0) / 60))) } ?? 15
            FocusStatsStore.recordCompletedSession(
                sessionKey: "quick|\(Int(rawEnd.timeIntervalSince1970))",
                minutes: minutes,
                endedAt: rawEnd
            )
        }
        clearQuickStoreAndKeys(clearInterval: true)
    }

    static func finishFromMonitor(at now: Date = .now) {
        if let state = intervalState {
            // DeviceActivity timer coalescing can invoke intervalDidEnd seconds before phaseEndsAt.
            let adjustedNow = state.phase == .focus && now >= state.phaseEndsAt.addingTimeInterval(-90)
                ? max(now, state.phaseEndsAt)
                : now
            reconcile(at: adjustedNow)
            return
        }
        finish(completed: true)
    }

    /// Clears a session whose end time has passed or advances an interval cycle by wall clock.
    static func reconcile(at now: Date = .now) {
        if var state = intervalState {
            switch state.phase {
            case .focus:
                guard now >= state.phaseEndsAt else { return }
                FocusStatsStore.recordCompletedSession(
                    sessionKey: "interval|\(state.cycleID.uuidString)|r\(state.currentRound)",
                    minutes: state.preset.focusMinutes,
                    endedAt: state.phaseEndsAt
                )
                guard state.currentRound < state.totalRounds else {
                    clearQuickStoreAndKeys(clearInterval: true, at: now)
                    return
                }
                let restStart = state.phaseEndsAt
                let restEnd = restStart.addingTimeInterval(TimeInterval(state.preset.breakMinutes * 60))
                if now < restEnd {
                    state.phase = .rest
                    state.phaseStartedAt = restStart
                    state.phaseEndsAt = restEnd
                    saveIntervalState(state)
                    clearQuickStoreAndKeys(clearInterval: false, at: now)
                    return
                }
                let nextFocusEnd = restEnd.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
                if now < nextFocusEnd {
                    state.currentRound += 1
                    state.phase = .focus
                    state.phaseStartedAt = restEnd
                    state.phaseEndsAt = nextFocusEnd
                    saveIntervalState(state)
                    applyQuickShield(selection, until: nextFocusEnd, lockMode: state.lockMode, startedAt: restEnd)
                    return
                }
                clearQuickStoreAndKeys(clearInterval: true, at: now)
                return

            case .rest:
                guard now >= state.phaseEndsAt else {
                    clearQuickStoreAndKeys(clearInterval: false, at: now)
                    return
                }
                guard state.currentRound < state.totalRounds else {
                    clearQuickStoreAndKeys(clearInterval: true, at: now)
                    return
                }
                let nextFocusStart = state.phaseEndsAt
                let nextFocusEnd = nextFocusStart.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
                if now < nextFocusEnd {
                    state.currentRound += 1
                    state.phase = .focus
                    state.phaseStartedAt = nextFocusStart
                    state.phaseEndsAt = nextFocusEnd
                    saveIntervalState(state)
                    applyQuickShield(selection, until: nextFocusEnd, lockMode: state.lockMode, startedAt: nextFocusStart)
                    return
                }
                clearQuickStoreAndKeys(clearInterval: true, at: now)
                return
            }
        }

        guard let rawEnd = SharedState.defaults.object(forKey: endKey) as? Date else {
            finish(completed: false)
            return
        }
        if rawEnd <= now {
            finish(completed: true)
        }
    }

    private static func saveIntervalState(_ state: IntervalState) {
        SharedState.defaults.set(try? JSONEncoder().encode(state), forKey: intervalStateKey)
    }

    private static func applyQuickShield(
        _ selection: FamilyActivitySelection,
        until end: Date,
        lockMode: FocusLockMode,
        startedAt: Date
    ) {
        SharedState.defaults.set(startedAt, forKey: startKey)
        SharedState.defaults.set(end, forKey: endKey)
        SharedState.defaults.set(lockMode.rawValue, forKey: lockModeKey)
        let store = ManagedSettingsStore(named: .quickFocus)
        store.application.denyAppRemoval = lockMode.enforcesAppRemovalLock ? true : nil
        store.shield.applications = selection.applicationTokens.isEmpty ? nil : selection.applicationTokens
        store.shield.applicationCategories = selection.categoryTokens.isEmpty ? nil : .specific(selection.categoryTokens)
        store.shield.webDomains = selection.webDomainTokens.isEmpty ? nil : selection.webDomainTokens
        store.shield.webDomainCategories = selection.categoryTokens.isEmpty ? nil : .specific(selection.categoryTokens)
        SharedState.syncShieldMetadata(at: startedAt)
    }

    private static func clearQuickStoreAndKeys(clearInterval: Bool, at now: Date = .now) {
        ManagedSettingsStore(named: .quickFocus).clearAllSettings()
        SharedState.defaults.removeObject(forKey: endKey)
        SharedState.defaults.removeObject(forKey: startKey)
        if clearInterval {
            SharedState.defaults.removeObject(forKey: intervalStateKey)
        }
        SharedState.syncShieldMetadata(at: now)
    }
}

enum PlaceMode: String, Codable {
    case gps
    case anywhere // Time only: no place and no Location access.
    case nfc // Decode-only compatibility: old rules remain editable, never active.
}

struct FocusRule: Codable, Identifiable, Equatable {
    let id: UUID
    var name: String
    var selection: FamilyActivitySelection
    var targetCount: Int
    var startMinutes: Int
    var endMinutes: Int
    var placeMode: PlaceMode
    var hasPlace: Bool
    var placeLatitude: Double
    var placeLongitude: Double
    var nfcConfigured: Bool
    var preventAppRemoval: Bool? = nil // Missing in existing rules: opt-in stays off.
    var days: Int? = nil // Missing in existing rules: every day. Same bits as Android, Monday = 1.
    var lockMode: FocusLockMode? = nil // Missing in existing rules: defaults to Mindful Delay (.cooldown).
    // v3.0 trailing optional fields
    var kind: RuleKind? = nil
    var dailyLimitMinutes: Int? = nil
    var autoStart: Bool? = nil
    var templateID: String? = nil
    // v3.1 trailing optional fields (open count limit)
    var dailyOpenLimit: Int? = nil
    var openPassMinutes: Int? = nil
    var perAppOpenLimits: [String: Int]? = nil

    var effectiveKind: RuleKind { kind ?? .schedule }
    var effectiveDailyLimitMinutes: Int { min(max(dailyLimitMinutes ?? 30, 5), 12 * 60) }
    var effectiveDailyOpenLimit: Int { min(max(dailyOpenLimit ?? 3, 1), 50) }
    var effectiveOpenPassMinutes: Int { min(max(openPassMinutes ?? 5, 1), 60) }
    func openLimit(for tokenKey: String) -> Int {
        min(max(perAppOpenLimits?[tokenKey] ?? effectiveDailyOpenLimit, 1), 50)
    }
    var isAutoStart: Bool {
        effectiveKind == .schedule && placeMode == .anywhere && autoStart == true
    }
    var activeDays: Int { days ?? RestrictionPolicy.everyDay }
    var effectiveLockMode: FocusLockMode { lockMode ?? .cooldown }
    var enforcesAppRemoval: Bool { preventAppRemoval == true || effectiveLockMode == .deepLock }

    static func == (lhs: FocusRule, rhs: FocusRule) -> Bool {
        lhs.id == rhs.id
            && lhs.name == rhs.name
            && lhs.selection.applicationTokens == rhs.selection.applicationTokens
            && lhs.selection.categoryTokens == rhs.selection.categoryTokens
            && lhs.selection.webDomainTokens == rhs.selection.webDomainTokens
            && lhs.targetCount == rhs.targetCount
            && lhs.startMinutes == rhs.startMinutes
            && lhs.endMinutes == rhs.endMinutes
            && lhs.placeMode == rhs.placeMode
            && lhs.hasPlace == rhs.hasPlace
            && lhs.placeLatitude == rhs.placeLatitude
            && lhs.placeLongitude == rhs.placeLongitude
            && lhs.nfcConfigured == rhs.nfcConfigured
            && lhs.preventAppRemoval == rhs.preventAppRemoval
            && lhs.days == rhs.days
            && lhs.lockMode == rhs.lockMode
            && lhs.kind == rhs.kind
            && lhs.dailyLimitMinutes == rhs.dailyLimitMinutes
            && lhs.autoStart == rhs.autoStart
            && lhs.templateID == rhs.templateID
            && lhs.dailyOpenLimit == rhs.dailyOpenLimit
            && lhs.openPassMinutes == rhs.openPassMinutes
            && lhs.perAppOpenLimits == rhs.perAppOpenLimits
    }
}

struct AppliedRuleRuntime: Codable, Equatable, Identifiable {
    var id: UUID { rule.id }
    var rule: FocusRule
    var slot: Int
    var generation: UUID = UUID()
    var insidePlace: Bool = false
    var confirmedInsidePlace: Bool? = nil
    var placeObservedAt: Date? = nil
    var focusOccurrenceStart: Date? = nil
    var safetyReleaseUntil: Date? = nil
    var budgetReachedDayKey: String? = nil
    var budgetUsedMinutesToday: Int? = nil
    var budgetDayKey: String? = nil
    var notificationSnapshot: RestrictionNotificationSnapshot? = nil

    var hasTokens: Bool {
        !rule.selection.applicationTokens.isEmpty
            || !rule.selection.categoryTokens.isEmpty
            || !rule.selection.webDomainTokens.isEmpty
    }

    func focusConfirmed(at date: Date, calendar: Calendar = .current) -> Bool {
        guard let focusOccurrenceStart else { return false }
        return focusOccurrenceStart == RestrictionPolicy.scheduleOccurrenceStart(
            at: date, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes,
            days: rule.activeDays, calendar: calendar
        )
    }

    func canStartFocus(at date: Date, calendar: Calendar = .current) -> Bool {
        guard rule.effectiveKind == .schedule, rule.placeMode != .nfc else { return false }
        if rule.placeMode == .anywhere {
            return RestrictionPolicy.isScheduleActive(at: date, rule: rule, calendar: calendar)
        }
        guard rule.placeMode == .gps, rule.hasPlace,
              insidePlace, confirmedInsidePlace == true, let placeObservedAt,
              (0...30).contains(date.timeIntervalSince(placeObservedAt)) else { return false }
        return RestrictionPolicy.isScheduleActive(at: date, rule: rule, calendar: calendar)
    }

    func isDailyLimitReached(at date: Date, calendar: Calendar = .current) -> Bool {
        guard rule.effectiveKind == .dailyLimit else { return false }
        let dayOn = rule.activeDays & RestrictionPolicy.dayBit(date, calendar: calendar) != 0
        return dayOn && budgetReachedDayKey == FocusStatsStore.dayKey(for: date, calendar: calendar)
    }

    func isOpenLimitActive(at date: Date, calendar: Calendar = .current) -> Bool {
        guard rule.effectiveKind == .openLimit else { return false }
        return rule.activeDays & RestrictionPolicy.dayBit(date, calendar: calendar) != 0
    }

    func shouldShield(at date: Date, calendar: Calendar = .current) -> Bool {
        shouldShield(at: date, hasSelection: hasTokens, calendar: calendar)
    }

    func shouldShield(at date: Date, hasSelection: Bool, calendar: Calendar = .current) -> Bool {
        guard hasSelection, rule.placeMode != .nfc else { return false }
        if let until = safetyReleaseUntil, until > date { return false }
        switch rule.effectiveKind {
        case .dailyLimit:
            return isDailyLimitReached(at: date, calendar: calendar)
        case .openLimit:
            return isOpenLimitActive(at: date, calendar: calendar)
        case .schedule:
            let earlyStartActive = rule.isAutoStart
                && focusOccurrenceStart.map({ $0 > date && $0.timeIntervalSince(date) <= 60 }) == true
            let active = RestrictionPolicy.isScheduleActive(at: date, rule: rule, calendar: calendar) || earlyStartActive
            let placeOK = rule.placeMode == .anywhere || (rule.placeMode == .gps && insidePlace)
            let confirmed = focusConfirmed(at: date, calendar: calendar) || rule.isAutoStart
            return active && placeOK && confirmed
        }
    }
}

enum RestrictionPolicy {
    static func shouldShield(
        ruleEnabled: Bool,
        hasSelection: Bool,
        scheduleActive: Bool,
        placeMode: PlaceMode,
        insidePlace: Bool,
        placeFocusConfirmed: Bool,
        safetyReleased: Bool
    ) -> Bool {
        ruleEnabled
            && hasSelection
            && scheduleActive
            && (placeMode == .anywhere || (placeMode == .gps && insidePlace)) && placeFocusConfirmed
            && !safetyReleased
    }

    // A trustworthy fix can keep the previous state in the boundary band, but never invent entry.
    static func placePresence(distance: Double, horizontalAccuracy: Double,
                              sampleDate: Date, now: Date, wasInside: Bool) -> Bool? {
        let age = now.timeIntervalSince(sampleDate)
        guard distance.isFinite, distance >= 0, horizontalAccuracy.isFinite,
              (0...100).contains(horizontalAccuracy), (0...30).contains(age) else { return nil }
        if distance + horizontalAccuracy <= 150 { return true }
        if distance - horizontalAccuracy > 200 { return false }
        return wasInside
    }

    static let everyDay = 0x7F
    static let weekdays = 0x1F

    // Calendar weekday 1 = Sunday; bit 0 = Monday.
    static func dayBit(weekday: Int) -> Int { 1 << ((weekday + 5) % 7) }

    static func dayBit(_ date: Date, calendar: Calendar = .current) -> Int {
        dayBit(weekday: calendar.component(.weekday, from: date))
    }

    // An overnight occurrence belongs to the day it starts.
    static func isScheduleActive(
        at date: Date,
        startMinutes: Int,
        endMinutes: Int,
        days: Int = everyDay,
        calendar: Calendar = .current
    ) -> Bool {
        let components = calendar.dateComponents([.hour, .minute], from: date)
        let current = (components.hour ?? 0) * 60 + (components.minute ?? 0)

        guard startMinutes != endMinutes else { return false }
        let inWindow = startMinutes < endMinutes
            ? current >= startMinutes && current < endMinutes
            : current >= startMinutes || current < endMinutes
        guard inWindow else { return false }
        let carried = startMinutes > endMinutes && current < endMinutes
        let day = carried ? calendar.date(byAdding: .day, value: -1, to: date) ?? date : date
        return days & dayBit(day, calendar: calendar) != 0
    }

    static func isScheduleActive(at date: Date, rule: FocusRule, calendar: Calendar = .current) -> Bool {
        isScheduleActive(at: date, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes,
                         days: rule.activeDays, calendar: calendar)
    }

    static func nextScheduleStart(after date: Date, rule: FocusRule, calendar: Calendar = .current) -> Date? {
        let today = calendar.startOfDay(for: date)
        for offset in 0...7 {
            guard let day = calendar.date(byAdding: .day, value: offset, to: today),
                  rule.activeDays & dayBit(day, calendar: calendar) != 0,
                  let start = wallClockDate(minutes: rule.startMinutes, onDay: day, calendar: calendar),
                  start > date else { continue }
            return start
        }
        return nil
    }

    static func intervalMinutes(start: Int, end: Int) -> Int {
        (end - start + 1_440) % 1_440
    }

    static func nextScheduleEnd(
        after date: Date,
        endMinutes: Int,
        calendar: Calendar = .current
    ) -> Date? {
        calendar.nextDate(
            after: date,
            matching: DateComponents(
                hour: endMinutes / 60,
                minute: endMinutes % 60,
                second: 0
            ),
            matchingPolicy: .nextTimePreservingSmallerComponents
        )
    }

    static func nextMidnight(after date: Date, calendar: Calendar = .current) -> Date? {
        calendar.nextDate(
            after: date,
            matching: DateComponents(hour: 0, minute: 0, second: 0),
            matchingPolicy: .nextTimePreservingSmallerComponents
        )
    }

    static func scheduleOccurrenceStart(
        at date: Date,
        startMinutes: Int,
        endMinutes: Int,
        days: Int = everyDay,
        calendar: Calendar = .current
    ) -> Date? {
        guard isScheduleActive(at: date, startMinutes: startMinutes, endMinutes: endMinutes, days: days,
                               calendar: calendar) else { return nil }
        let minute = calendar.component(.hour, from: date) * 60 + calendar.component(.minute, from: date)
        var day = calendar.startOfDay(for: date)
        if startMinutes > endMinutes, minute < endMinutes {
            guard let previous = calendar.date(byAdding: .day, value: -1, to: day) else { return nil }
            day = previous
        }
        return wallClockDate(minutes: startMinutes, onDay: day, calendar: calendar)
    }

    static func wallClockDate(minutes: Int, onDay day: Date, calendar: Calendar = .current) -> Date? {
        let hour = minutes / 60
        let minute = minutes % 60
        if let exact = calendar.date(bySettingHour: hour, minute: minute, second: 0, of: day) {
            return exact
        }
        let start = calendar.startOfDay(for: day)
        return calendar.nextDate(
            after: start.addingTimeInterval(-1),
            matching: DateComponents(hour: hour, minute: minute, second: 0),
            matchingPolicy: .nextTimePreservingSmallerComponents
        )
    }

    static func unlockSessionID(generation: UUID, occurrenceStart: Date) -> String {
        let value = "v1|\(generation.uuidString.lowercased())|\(Int64(occurrenceStart.timeIntervalSince1970))"
        return SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

// Persisted with the runtime lock so the app and monitor extension share one event checkpoint.
struct RestrictionNotificationSnapshot: Codable, Equatable {
    var ruleID: UUID?
    var ruleName: String
    var generation: UUID
    var insidePlace: Bool?
    var shielding: Bool

    func events(since previous: Self?) -> [RestrictionNotificationEvent] {
        var events: [RestrictionNotificationEvent] = []
        let sameRule = previous?.ruleID == ruleID
        let sameObservation = sameRule && previous?.generation == generation
        if ruleID != nil, let insidePlace {
            if insidePlace && (!sameObservation || previous?.insidePlace != true) {
                events.append(.entered(ruleName))
            } else if !insidePlace && sameObservation && previous?.insidePlace == true {
                events.append(.left(ruleName))
            }
        }
        if let previous, previous.shielding && (!shielding || !sameRule) {
            events.append(.ended(previous.ruleName))
        }
        if shielding && (previous?.shielding != true || !sameRule) {
            events.append(.started(ruleName))
        }
        return events
    }
}

enum RestrictionNotificationEvent: Equatable {
    case entered(String), left(String), started(String), ended(String)

    var title: String {
        switch self {
        case .entered: return "Zone entered"
        case .left: return "Zone left"
        case .started: return "Blocking started"
        case .ended: return "Blocking ended"
        }
    }

    var body: String {
        let key: String
        let name: String
        switch self {
        case .entered(let value): key = "You are inside %@."; name = value
        case .left(let value): key = "You are outside %@."; name = value
        case .started(let value): key = "%@: your selected apps and websites are now blocked."; name = value
        case .ended(let value): key = "%@: this rule is no longer blocking apps or websites."; name = value
        }
        return String(format: Bundle.main.localizedString(forKey: key, value: key, table: nil), name)
    }
}

final class RestrictionNotifications: NSObject, UNUserNotificationCenterDelegate {
    static let shared = RestrictionNotifications()
    static let enabledKey = "zoneNotificationsEnabled"

    static func send(_ events: [RestrictionNotificationEvent], waitForDelivery: Bool = false) {
        guard !events.isEmpty, SharedState.defaults.bool(forKey: enabledKey) else { return }
        let group = waitForDelivery && !Thread.isMainThread ? DispatchGroup() : nil
        for event in events {
            let content = UNMutableNotificationContent()
            content.title = Bundle.main.localizedString(forKey: event.title, value: event.title, table: nil)
            content.body = event.body
            content.sound = .default
            // No app tokens, selected app names, or coordinates enter notification content.
            let request = UNNotificationRequest(identifier: "roomdns.event." + UUID().uuidString,
                                                content: content, trigger: nil)
            group?.enter()
            UNUserNotificationCenter.current().add(request) { error in
                if error != nil { NSLog("Offzone could not enqueue a status notification.") }
                group?.leave()
            }
        }
        _ = group?.wait(timeout: .now() + .milliseconds(400))
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list, .sound])
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        NotificationCenter.default.post(name: .offzoneDidTapStatusNotification, object: nil)
        completionHandler()
    }
}

extension Notification.Name {
    static let offzoneDidTapStatusNotification = Notification.Name("offzone.didTapStatusNotification")
}

// Persisted runtime state: supports v1 legacy single-rule files and v2 multi-rule slot snapshots.
struct RuntimeState: Codable {
    var schemaVersion = 2
    var rule: FocusRule?
    var enabled = false
    var generation = UUID()
    var insidePlace = false
    var nfcActive = false
    var safetyReleaseUntil: Date?
    var recoveryPaused = false
    var confirmedInsidePlace: Bool?
    var notificationSnapshot: RestrictionNotificationSnapshot?
    var placeObservedAt: Date?
    var placeFocusOccurrenceStart: Date?
    var activeRules: [AppliedRuleRuntime]? = nil

    var effectiveRules: [AppliedRuleRuntime] {
        activeRules ?? []
    }

    mutating func normalizeLegacyIfNeeded() {
        if rule?.placeMode == .nfc {
            enabled = false
            nfcActive = false
            placeFocusOccurrenceStart = nil
        }
        if let existing = activeRules {
            activeRules = existing.filter { $0.rule.placeMode != .nfc }
            schemaVersion = 2
            syncLegacyProjection()
            return
        }
        if enabled && !recoveryPaused, let legacyRule = rule, legacyRule.placeMode != .nfc {
            activeRules = [
                AppliedRuleRuntime(
                    rule: legacyRule,
                    slot: 0,
                    generation: generation,
                    insidePlace: insidePlace,
                    confirmedInsidePlace: confirmedInsidePlace,
                    placeObservedAt: placeObservedAt,
                    focusOccurrenceStart: placeFocusOccurrenceStart,
                    safetyReleaseUntil: safetyReleaseUntil,
                    notificationSnapshot: notificationSnapshot
                )
            ]
        } else {
            activeRules = []
        }
        schemaVersion = 2
        syncLegacyProjection()
    }

    mutating func syncLegacyProjection(clearRuleIfEmpty: Bool = false) {
        let list = activeRules ?? []
        if let primary = list.first {
            rule = primary.rule
            enabled = true
            recoveryPaused = false
            generation = primary.generation
            insidePlace = primary.insidePlace
            confirmedInsidePlace = primary.confirmedInsidePlace
            placeObservedAt = primary.placeObservedAt
            placeFocusOccurrenceStart = primary.focusOccurrenceStart
            safetyReleaseUntil = primary.safetyReleaseUntil
            notificationSnapshot = primary.notificationSnapshot
        } else {
            enabled = false
            insidePlace = false
            confirmedInsidePlace = nil
            placeObservedAt = nil
            placeFocusOccurrenceStart = nil
            safetyReleaseUntil = nil
            if clearRuleIfEmpty {
                rule = nil
            }
        }
    }

    func placeFocusConfirmed(at date: Date, calendar: Calendar = .current) -> Bool {
        if let primary = activeRules?.first {
            return primary.focusConfirmed(at: date, calendar: calendar)
        }
        guard let rule, let placeFocusOccurrenceStart else { return false }
        return placeFocusOccurrenceStart == RestrictionPolicy.scheduleOccurrenceStart(
            at: date, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes, days: rule.activeDays,
            calendar: calendar)
    }

    func canStartPlaceFocus(at date: Date, calendar: Calendar = .current) -> Bool {
        if let list = activeRules, !list.isEmpty {
            return list.contains { $0.canStartFocus(at: date, calendar: calendar) }
        }
        guard enabled, !recoveryPaused, let rule else { return false }
        if rule.placeMode == .anywhere {
            return RestrictionPolicy.isScheduleActive(at: date, rule: rule, calendar: calendar)
        }
        guard rule.placeMode == .gps, rule.hasPlace,
              insidePlace, confirmedInsidePlace == true, let placeObservedAt,
              (0...30).contains(date.timeIntervalSince(placeObservedAt)) else { return false }
        return RestrictionPolicy.isScheduleActive(at: date, rule: rule, calendar: calendar)
    }

    func shouldShield(at date: Date) -> Bool {
        guard schemaVersion == 1 || schemaVersion == 2 else { return false }
        if let list = activeRules, !list.isEmpty {
            return list.contains { $0.shouldShield(at: date) }
        }
        guard let rule else { return false }
        return RestrictionPolicy.shouldShield(
            ruleEnabled: enabled && !recoveryPaused,
            hasSelection: !rule.selection.applicationTokens.isEmpty
                || !rule.selection.categoryTokens.isEmpty
                || !rule.selection.webDomainTokens.isEmpty,
            scheduleActive: RestrictionPolicy.isScheduleActive(at: date, rule: rule),
            placeMode: rule.placeMode, insidePlace: insidePlace,
            placeFocusConfirmed: placeFocusConfirmed(at: date) || rule.isAutoStart,
            safetyReleased: safetyReleaseUntil.map { $0 > date } ?? false
        )
    }
}

struct PendingDailyThresholdEvent: Codable, Equatable {
    let slot: Int
    let quarter: Int?
    let occurredAt: Date
}

enum SharedState {
    static let maxConcurrentRules = 10
    static let appGroupIdentifier = "group.com.exchip.roomdns"
    static let defaults = UserDefaults(suiteName: appGroupIdentifier) ?? .standard
    private static let emergencyClearedAtKey = "runtime.emergencyClearedAt"
    private static let emergencyClearedPauseKey = "runtime.emergencyClearedPause"
    static let pendingDailyThresholdEventsKey = "runtime.pendingDailyThresholdEvents"
    private static let planLimitPausedRuleIDsKey = "rules.pausedByPlanLimit"
    private static let pendingPlanDowngradeKey = "rules.pendingPlanDowngrade"

    static var planLimitPausedRuleIDs: Set<UUID> {
        get {
            Set((defaults.stringArray(forKey: planLimitPausedRuleIDsKey) ?? []).compactMap(UUID.init(uuidString:)))
        }
        set {
            if newValue.isEmpty {
                defaults.removeObject(forKey: planLimitPausedRuleIDsKey)
            } else {
                defaults.set(newValue.map(\.uuidString).sorted(), forKey: planLimitPausedRuleIDsKey)
            }
        }
    }

    static var pendingPlanDowngrade: Bool {
        get { defaults.bool(forKey: pendingPlanDowngradeKey) }
        set { defaults.set(newValue, forKey: pendingPlanDowngradeKey) }
    }

    static func enqueuePendingDailyThresholdEvent(_ event: PendingDailyThresholdEvent) {
        var queue = pendingDailyThresholdEvents()
        if !queue.contains(event) {
            queue.append(event)
            if let data = try? JSONEncoder().encode(queue) {
                defaults.set(data, forKey: pendingDailyThresholdEventsKey)
            }
        }
    }

    static func pendingDailyThresholdEvents() -> [PendingDailyThresholdEvent] {
        guard let data = defaults.data(forKey: pendingDailyThresholdEventsKey),
              let events = try? JSONDecoder().decode([PendingDailyThresholdEvent].self, from: data) else {
            return []
        }
        return events
    }

    static func clearPendingDailyThresholdEvents() {
        defaults.removeObject(forKey: pendingDailyThresholdEventsKey)
    }

    enum StorageError: LocalizedError {
        case unavailable, invalidRules, invalidRuntime, placeNotReady, slotLimitReached
        var errorDescription: String? {
            let key: String
            switch self {
            case .placeNotReady: key = "Confirm your location inside the saved place during its schedule, then try again."
            case .unavailable: key = "Shared storage is unavailable. Your rules have not been replaced."
            case .invalidRules: key = "Saved rules could not be read. The original data has been kept."
            case .invalidRuntime: key = "The active rule could not be read. The original data has been kept."
            case .slotLimitReached: key = "rule_limit_slots_full"
            }
            return Bundle.main.localizedString(forKey: key, value: key, table: nil)
        }
    }

    static var runtimeURL: URL? {
#if targetEnvironment(simulator)
        // Unsigned simulator builds have no App Group entitlement. This is a UI/policy sandbox only.
        let directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("RoomDNSSimulator", isDirectory: true)
        do { try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true) }
        catch { return nil }
        return directory.appendingPathComponent("runtime-v1.json")
#else
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupIdentifier)?
            .appendingPathComponent("runtime-v1.json")
#endif
    }

    // ponytail: one short cross-process lock for restriction state; keep growing history out of it.
    private static func accessRuntime<T>(
        write: Bool = false,
        waitForNotifications: Bool = false,
        _ body: (inout RuntimeState) throws -> T
    ) throws -> T {
        guard let url = runtimeURL else { throw StorageError.unavailable }
        let lockURL = url.deletingLastPathComponent().appendingPathComponent("runtime.lock")
        let lockExists = FileManager.default.fileExists(atPath: lockURL.path)
        let descriptor = open(lockURL.path, O_CREAT | O_RDWR, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw StorageError.unavailable }
        if !lockExists {
            do {
                try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: lockURL.path)
            } catch {
                close(descriptor)
                throw error
            }
        }
        var locked = false
        for _ in 0..<20 {
            if flock(descriptor, LOCK_EX | LOCK_NB) == 0 { locked = true; break }
            guard errno == EWOULDBLOCK || errno == EINTR else {
                close(descriptor)
                throw StorageError.unavailable
            }
            usleep(5_000)
        }
        guard locked else {
            close(descriptor)
            throw StorageError.unavailable
        }
        var pendingEvents: [RestrictionNotificationEvent] = []
        let result: T
        do {
            defer {
                flock(descriptor, LOCK_UN)
                close(descriptor)
            }
            let exists = FileManager.default.fileExists(atPath: url.path)
            var state: RuntimeState
            if exists {
                do {
                    state = try JSONDecoder().decode(RuntimeState.self, from: Data(contentsOf: url))
                    guard state.schemaVersion == 1 || state.schemaVersion == 2 else { throw StorageError.invalidRuntime }
                } catch { throw StorageError.invalidRuntime }
            } else {
                state = try legacyRuntime()
            }
            let needsMigrationWrite = exists && state.activeRules == nil
            state.normalizeLegacyIfNeeded()
            let appliedAt = Date.now
            // Honor any emergency restore tombstone written while runtime.lock was contended.
            var consumedEmergencyTombstone = false
            if let emergencyAt = defaults.object(forKey: emergencyClearedAtKey) as? Date {
                let emergencyPause = defaults.bool(forKey: emergencyClearedPauseKey)
                applyEmergencyClear(to: &state, pause: emergencyPause, at: emergencyAt)
                consumedEmergencyTombstone = true
            }
            // Drain any daily threshold events queued while runtime.lock was contended.
            let queuedDailyEvents = pendingDailyThresholdEvents()
            var drainedDailyEvents = false
            if !queuedDailyEvents.isEmpty {
                for event in queuedDailyEvents {
                    applyDailyThresholdEvent(
                        slot: event.slot,
                        quarter: event.quarter,
                        at: event.occurredAt,
                        calendar: .current,
                        to: &state
                    )
                }
                drainedDailyEvents = true
            }
            let previousSnapshots = Dictionary(
                uniqueKeysWithValues: (state.activeRules ?? []).compactMap { entry in
                    entry.notificationSnapshot.map { (entry.rule.id, $0) }
                }
            )
            let previousFallback = state.notificationSnapshot

            result = try body(&state)
            let shouldPersist = write || !exists || consumedEmergencyTombstone || drainedDailyEvents || needsMigrationWrite
            if write || consumedEmergencyTombstone || drainedDailyEvents {
                var list = state.activeRules ?? []
                var seenIDs = Set<UUID>()
                for idx in list.indices {
                    let entry = list[idx]
                    seenIDs.insert(entry.rule.id)
                    let safetyReleasedNow = entry.safetyReleaseUntil.map { $0 > appliedAt } ?? false
                    let snapshot = RestrictionNotificationSnapshot(
                        ruleID: entry.rule.id,
                        ruleName: entry.rule.name,
                        generation: entry.generation,
                        insidePlace: !safetyReleasedNow && entry.rule.placeMode == .gps
                            ? entry.confirmedInsidePlace : nil,
                        shielding: entry.shouldShield(at: appliedAt)
                    )
                    let prev = previousSnapshots[entry.rule.id]
                        ?? (previousFallback?.ruleID == entry.rule.id ? previousFallback : nil)
                    pendingEvents.append(contentsOf: snapshot.events(since: prev))
                    list[idx].notificationSnapshot = snapshot
                }
                for (oldID, oldSnap) in previousSnapshots where !seenIDs.contains(oldID) && oldSnap.shielding {
                    pendingEvents.append(.ended(oldSnap.ruleName))
                }
                if previousSnapshots.isEmpty,
                   let fallback = previousFallback,
                   fallback.shielding,
                   let oldID = fallback.ruleID,
                   !seenIDs.contains(oldID) {
                    pendingEvents.append(.ended(fallback.ruleName))
                }
                state.activeRules = list
                state.syncLegacyProjection(clearRuleIfEmpty: list.isEmpty && !state.recoveryPaused && state.rule?.placeMode != .nfc)
            }
            if shouldPersist {
                try JSONEncoder().encode(state).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                if consumedEmergencyTombstone {
                    defaults.removeObject(forKey: emergencyClearedAtKey)
                    defaults.removeObject(forKey: emergencyClearedPauseKey)
                }
                if drainedDailyEvents {
                    clearPendingDailyThresholdEvents()
                }
            }
            if write || consumedEmergencyTombstone || drainedDailyEvents {
                apply(state, at: appliedAt)
            }
        }
        // Best effort, outside the cross-process file lock so XPC never stalls other readers.
        if !pendingEvents.isEmpty {
            RestrictionNotifications.send(pendingEvents, waitForDelivery: waitForNotifications)
        }
        return result
    }

    private static func applyEmergencyClear(to state: inout RuntimeState, pause: Bool, at now: Date) {
        var list = state.activeRules ?? []
        if pause || list.isEmpty {
            state.activeRules = []
            state.generation = UUID()
            state.nfcActive = false
            state.insidePlace = false
            state.confirmedInsidePlace = nil
            state.placeObservedAt = nil
            state.placeFocusOccurrenceStart = nil
            state.recoveryPaused = true
            state.enabled = false
            state.safetyReleaseUntil = nil
            return
        }
        for idx in list.indices {
            let entry = list[idx]
            let wasActiveDaily = entry.rule.effectiveKind == .dailyLimit && entry.isDailyLimitReached(at: now)
            let wasActiveOpenLimit = entry.rule.effectiveKind == .openLimit && entry.isOpenLimitActive(at: now)
            let wasActiveSchedule = entry.rule.effectiveKind == .schedule
                && RestrictionPolicy.isScheduleActive(at: now, rule: entry.rule)
                && (entry.focusOccurrenceStart != nil || entry.rule.isAutoStart || entry.insidePlace)
            list[idx].generation = UUID()
            list[idx].insidePlace = false
            list[idx].confirmedInsidePlace = nil
            list[idx].placeObservedAt = nil
            list[idx].focusOccurrenceStart = nil
            if wasActiveDaily || wasActiveOpenLimit {
                list[idx].safetyReleaseUntil = RestrictionPolicy.nextMidnight(after: now)
            } else if wasActiveSchedule {
                list[idx].safetyReleaseUntil = RestrictionPolicy.nextScheduleEnd(
                    after: now, endMinutes: entry.rule.endMinutes
                )
            } else {
                list[idx].safetyReleaseUntil = nil
            }
        }
        state.activeRules = list
        state.syncLegacyProjection()
    }

    static func markEmergencyCleared(pause: Bool, at now: Date = .now) {
        defaults.set(now, forKey: emergencyClearedAtKey)
        defaults.set(pause, forKey: emergencyClearedPauseKey)
        clearAllRestrictions()
    }

    static func clearEmergencyTombstone() {
        defaults.removeObject(forKey: emergencyClearedAtKey)
        defaults.removeObject(forKey: emergencyClearedPauseKey)
    }

    static func readRuntime() throws -> RuntimeState { try accessRuntime { $0 } }
    static var runtime: RuntimeState {
        (try? readRuntime()) ?? RuntimeState(recoveryPaused: true)
    }

    static func readRules() throws -> [FocusRule] {
        guard let original = defaults.object(forKey: "rules") else { return [] }
        guard let data = original as? Data else { throw StorageError.invalidRules }
        guard let value = try? JSONDecoder().decode([FocusRule].self, from: data),
              Set(value.map(\.id)).count == value.count,
              value.allSatisfy({
                  let validTiming: Bool
                  switch $0.effectiveKind {
                  case .schedule:
                      validTiming = RestrictionPolicy.intervalMinutes(start: $0.startMinutes, end: $0.endMinutes) >= 15
                  case .dailyLimit:
                      validTiming = (5...720).contains($0.effectiveDailyLimitMinutes)
                  case .openLimit:
                      let limitsOK = ($0.perAppOpenLimits ?? [:]).values.allSatisfy { (1...50).contains($0) }
                      validTiming = (1...50).contains($0.effectiveDailyOpenLimit)
                          && (1...60).contains($0.effectiveOpenPassMinutes)
                          && limitsOK
                  }
                  return (0..<1440).contains($0.startMinutes)
                      && (0..<1440).contains($0.endMinutes)
                      && validTiming
                      && (1...RestrictionPolicy.everyDay).contains($0.activeDays)
              })
        else { throw StorageError.invalidRules }
        return value
    }

    static func saveRules(_ rules: [FocusRule]) throws {
        _ = try readRules() // Never overwrite undecodable original data with an empty collection.
        let data = try JSONEncoder().encode(rules)
        if defaults.data(forKey: "rules.originalBackup") == nil,
           let original = defaults.data(forKey: "rules") {
            defaults.set(original, forKey: "rules.originalBackup")
        }
        defaults.set(data, forKey: "rules")
    }

    static var rules: [FocusRule] { (try? readRules()) ?? [] }
    static var rulesStorageError: Bool { (try? readRules()) == nil }

    private static func legacyRuntime() throws -> RuntimeState {
        var saved = try readRules()
        guard defaults.bool(forKey: "ruleEnabled") else { return RuntimeState() }
        let selection = defaults.data(forKey: "selection")
            .flatMap { try? JSONDecoder().decode(FamilyActivitySelection.self, from: $0) }
        guard let selection else { return RuntimeState(recoveryPaused: true) }
        let rawID = defaults.string(forKey: "activeRuleID")
        let oldID = rawID.flatMap(UUID.init(uuidString:))
        if rawID != nil && !saved.contains(where: { $0.id == oldID }) {
            return RuntimeState(recoveryPaused: true)
        }
        let selected = saved.first { $0.id == oldID } ?? saved.first
        let hasPlace = defaults.bool(forKey: "hasPlace")
        let mode = defaults.string(forKey: "placeMode").flatMap(PlaceMode.init(rawValue:))
            ?? (hasPlace ? .gps : .nfc)
        let rule = FocusRule(
            id: selected?.id ?? UUID(), name: selected?.name ?? "My time",
            selection: selection,
            targetCount: selection.applicationTokens.count + selection.categoryTokens.count + selection.webDomainTokens.count,
            startMinutes: defaults.object(forKey: "scheduleStart") as? Int ?? 540,
            endMinutes: defaults.object(forKey: "scheduleEnd") as? Int ?? 1080,
            placeMode: mode, hasPlace: hasPlace,
            placeLatitude: defaults.double(forKey: "placeLatitude"),
            placeLongitude: defaults.double(forKey: "placeLongitude"),
            nfcConfigured: defaults.object(forKey: "nfcConfigured") as? Bool ?? (mode == .nfc))
        guard (0..<1440).contains(rule.startMinutes), (0..<1440).contains(rule.endMinutes),
              RestrictionPolicy.intervalMinutes(start: rule.startMinutes, end: rule.endMinutes) >= 15
        else { throw StorageError.invalidRuntime }
        // Only the pre-collection format is migrated. An explicit empty collection stays empty.
        if defaults.object(forKey: "rules") == nil {
            saved = [rule]
            try saveRules(saved)
        }
        guard saved.contains(where: { $0.id == rule.id }) else { return RuntimeState(recoveryPaused: true) }
        return RuntimeState(schemaVersion: 1, rule: rule, enabled: mode == .gps, insidePlace: false,
                            nfcActive: false,
                            safetyReleaseUntil: defaults.object(forKey: "safetyReleaseUntil") as? Date)
    }

    static var activeRuleID: UUID? { runtime.rule?.id }
    static var appliedRule: FocusRule? { runtime.rule }
    static var activeRules: [AppliedRuleRuntime] { runtime.effectiveRules }
    static var ruleEnabled: Bool {
        let state = runtime
        return !(state.activeRules ?? []).isEmpty || (state.enabled && !state.recoveryPaused)
    }
    static var placeMode: PlaceMode { runtime.rule?.placeMode ?? .gps }
    static var hasPlace: Bool { runtime.rule?.hasPlace ?? false }
    static var insidePlace: Bool { runtime.insidePlace }
    static var safetyReleaseUntil: Date? { runtime.safetyReleaseUntil }
    static var safetyReleased: Bool {
        let state = runtime
        return state.recoveryPaused || (state.safetyReleaseUntil.map { $0 > Date.now } ?? false)
    }
    static var scheduleActive: Bool {
        guard let rule = runtime.rule else { return false }
        return RestrictionPolicy.isScheduleActive(at: .now, rule: rule)
    }
    static var shouldShield: Bool { runtime.shouldShield(at: .now) }
    static var placeIdentifier: String { "place-" + runtime.generation.uuidString }

    @discardableResult
    static func enableRule(_ rule: FocusRule) throws -> AppliedRuleRuntime {
        try accessRuntime(write: true) { state in
            guard rule.placeMode == .anywhere || (rule.placeMode == .gps && rule.hasPlace) else {
                throw StorageError.placeNotReady
            }
            var list = state.activeRules ?? []
            let todayKey = FocusStatsStore.dayKey(for: .now)
            if let index = list.firstIndex(where: { $0.rule.id == rule.id }) {
                var entry = list[index]
                entry.rule = rule
                entry.generation = UUID()
                entry.insidePlace = false
                entry.confirmedInsidePlace = nil
                entry.placeObservedAt = nil
                entry.focusOccurrenceStart = nil
                entry.safetyReleaseUntil = nil
                if rule.effectiveKind == .dailyLimit {
                    if entry.budgetDayKey != todayKey {
                        entry.budgetDayKey = todayKey
                        entry.budgetUsedMinutesToday = 0
                        entry.budgetReachedDayKey = nil
                    } else if rule.effectiveDailyLimitMinutes > (entry.budgetUsedMinutesToday ?? 0) {
                        entry.budgetReachedDayKey = nil
                    }
                } else {
                    entry.budgetReachedDayKey = nil
                    entry.budgetUsedMinutesToday = nil
                    entry.budgetDayKey = nil
                }
                list[index] = entry
                state.activeRules = list
                state.recoveryPaused = false
                state.syncLegacyProjection()
                return entry
            }

            let usedSlots = Set(list.map(\.slot))
            guard let slot = (0..<maxConcurrentRules).first(where: { !usedSlots.contains($0) }) else {
                throw StorageError.slotLimitReached
            }
            let entry = AppliedRuleRuntime(
                rule: rule,
                slot: slot,
                budgetDayKey: rule.effectiveKind == .dailyLimit ? todayKey : nil
            )
            list.append(entry)
            state.activeRules = list
            state.recoveryPaused = false
            state.syncLegacyProjection()
            return entry
        }
    }

    static func disableRule(_ id: UUID, at now: Date = .now) throws {
        try accessRuntime(write: true) { state in
            var list = state.activeRules ?? []
            if let existing = list.first(where: { $0.rule.id == id }) {
                ManagedSettingsStore(named: .ruleSlot(existing.slot)).clearAllSettings()
            }
            list.removeAll { $0.rule.id == id }
            state.activeRules = list
            if list.isEmpty {
                state.recoveryPaused = false
            }
            state.syncLegacyProjection(clearRuleIfEmpty: true)
        }
    }

    @discardableResult
    static func applyEditedRule(_ rule: FocusRule) throws -> AppliedRuleRuntime {
        try enableRule(rule)
    }

    static func activate(_ rule: FocusRule) throws {
        try accessRuntime(write: true) { state in
            guard rule.placeMode == .anywhere || (rule.placeMode == .gps && rule.hasPlace) else {
                throw StorageError.placeNotReady
            }
            for slot in 1..<maxConcurrentRules {
                ManagedSettingsStore(named: .ruleSlot(slot)).clearAllSettings()
            }
            let entry = AppliedRuleRuntime(
                rule: rule,
                slot: 0,
                budgetDayKey: rule.effectiveKind == .dailyLimit ? FocusStatsStore.dayKey(for: .now) : nil
            )
            state = RuntimeState(
                schemaVersion: 2,
                rule: rule,
                enabled: true,
                generation: entry.generation,
                activeRules: [entry]
            )
            state.syncLegacyProjection()
        }
    }

    static func deactivate() throws {
        try accessRuntime(write: true) { state in
            for slot in 0..<maxConcurrentRules {
                ManagedSettingsStore(named: .ruleSlot(slot)).clearAllSettings()
            }
            ManagedSettingsStore(named: .roomDNS).clearAllSettings()
            state = RuntimeState(schemaVersion: 2, recoveryPaused: true, activeRules: [])
            state.rule = nil
            state.enabled = false
        }
    }

    static func restoreAccess(pause: Bool, at now: Date = .now) throws {
        try accessRuntime(write: true) { state in
            applyEmergencyClear(to: &state, pause: pause, at: now)
        }
        clearEmergencyTombstone()
    }

    static func restoreAccess(usingUnlockPass sessionID: String, at now: Date = .now,
                              calendar: Calendar = .current) throws -> Bool {
        try accessRuntime(write: true) { state in
            var list = state.activeRules ?? []
            for idx in list.indices {
                let entry = list[idx]
                guard entry.safetyReleaseUntil.map({ $0 <= now }) ?? true,
                      entry.rule.placeMode == .anywhere || (entry.rule.placeMode == .gps && entry.insidePlace),
                      entry.focusConfirmed(at: now, calendar: calendar),
                      let occurrence = RestrictionPolicy.scheduleOccurrenceStart(
                        at: now, startMinutes: entry.rule.startMinutes, endMinutes: entry.rule.endMinutes,
                        days: entry.rule.activeDays, calendar: calendar),
                      RestrictionPolicy.unlockSessionID(generation: entry.generation, occurrenceStart: occurrence) == sessionID
                else { continue }
                list[idx].generation = UUID()
                list[idx].insidePlace = false
                list[idx].confirmedInsidePlace = nil
                list[idx].placeObservedAt = nil
                list[idx].focusOccurrenceStart = nil
                list[idx].safetyReleaseUntil = RestrictionPolicy.nextScheduleEnd(
                    after: now, endMinutes: entry.rule.endMinutes, calendar: calendar
                )
                state.activeRules = list
                state.syncLegacyProjection()
                return true
            }
            return false
        }
    }

    static func pauseRuleFocus(_ ruleID: UUID, at now: Date = .now, calendar: Calendar = .current) throws {
        try accessRuntime(write: true) { state in
            var list = state.activeRules ?? []
            guard let index = list.firstIndex(where: { $0.rule.id == ruleID }) else { return }
            list[index].focusOccurrenceStart = nil
            if list[index].rule.effectiveKind == .dailyLimit || list[index].rule.effectiveKind == .openLimit {
                list[index].safetyReleaseUntil = RestrictionPolicy.nextMidnight(after: now, calendar: calendar)
            } else {
                list[index].safetyReleaseUntil = RestrictionPolicy.nextScheduleEnd(
                    after: now, endMinutes: list[index].rule.endMinutes, calendar: calendar
                )
            }
            state.activeRules = list
            state.syncLegacyProjection()
        }
    }

    static func setInsidePlace(
        _ inside: Bool,
        ruleID: UUID? = nil,
        generation: UUID? = nil,
        confirmed: Bool = false,
        observedAt: Date = .now
    ) {
        runExtensionRuntimeWrite(waitForNotifications: false) { state in
            var list = state.activeRules ?? []
            guard !list.isEmpty else { return }
            var changed = false
            for idx in list.indices {
                if let ruleID, list[idx].rule.id != ruleID { continue }
                if let generation, list[idx].generation != generation { continue }
                guard list[idx].rule.placeMode == .gps else { continue }
                list[idx].insidePlace = inside
                if confirmed {
                    list[idx].confirmedInsidePlace = inside
                    list[idx].placeObservedAt = observedAt
                }
                if !inside {
                    list[idx].focusOccurrenceStart = nil
                    if !confirmed {
                        list[idx].placeObservedAt = nil
                    }
                }
                changed = true
            }
            if changed {
                state.activeRules = list
                state.syncLegacyProjection()
            }
        }
    }

    static func startPlaceFocus(generation: UUID, at now: Date = .now,
                                calendar: Calendar = .current) throws {
        try accessRuntime(write: true) { state in
            var list = state.activeRules ?? []
            guard let index = list.firstIndex(where: { $0.generation == generation }),
                  list[index].canStartFocus(at: now, calendar: calendar) else {
                throw StorageError.placeNotReady
            }
            let rule = list[index].rule
            list[index].safetyReleaseUntil = nil // Only a fresh, explicit Start focus can resume after recovery.
            list[index].focusOccurrenceStart = RestrictionPolicy.scheduleOccurrenceStart(
                at: now, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes,
                days: rule.activeDays, calendar: calendar
            )
            state.activeRules = list
            state.syncLegacyProjection()
        }
    }

    static func startFocus(for ruleID: UUID, at now: Date = .now, calendar: Calendar = .current) throws {
        try accessRuntime(write: true) { state in
            var list = state.activeRules ?? []
            guard let index = list.firstIndex(where: { $0.rule.id == ruleID }),
                  list[index].canStartFocus(at: now, calendar: calendar) else {
                throw StorageError.placeNotReady
            }
            let rule = list[index].rule
            list[index].safetyReleaseUntil = nil
            list[index].focusOccurrenceStart = RestrictionPolicy.scheduleOccurrenceStart(
                at: now, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes,
                days: rule.activeDays, calendar: calendar
            )
            state.activeRules = list
            state.syncLegacyProjection()
        }
    }

    /// Transient lock contention or temporary I/O must preserve the last known shield state.
    /// Only genuine data corruption triggers fail-open clearing in extensions.
    static func shouldClearRestrictions(for error: Error) -> Bool {
        if let storageError = error as? StorageError {
            switch storageError {
            case .invalidRuntime, .invalidRules:
                return true
            case .unavailable, .placeNotReady, .slotLimitReached:
                return false
            }
        }
        if error is DecodingError { return true }
        let nsError = error as NSError
        if nsError.domain == NSPOSIXErrorDomain {
            let code = POSIXErrorCode(rawValue: Int32(nsError.code))
            if code == .EWOULDBLOCK || code == .EAGAIN || code == .EBUSY || code == .EINTR {
                return false
            }
        }
        return false
    }

    static func handleExtensionRuntimeError(_ error: Error, clearAction: () -> Void = clearRestrictions) {
        if shouldClearRestrictions(for: error) {
            clearAction()
        }
    }

    @discardableResult
    private static func runExtensionRuntimeWrite(
        waitForNotifications: Bool,
        _ body: (inout RuntimeState) throws -> Void
    ) -> Bool {
        for attempt in 0..<2 {
            do {
                try accessRuntime(write: true, waitForNotifications: waitForNotifications, body)
                return true
            } catch StorageError.unavailable where attempt == 0 {
                usleep(50_000)
            } catch {
                handleExtensionRuntimeError(error)
                return false
            }
        }
        return false
    }

    static func handleDailySlotIntervalStart(slot: Int, at now: Date = .now, calendar: Calendar = .current) {
        runExtensionRuntimeWrite(waitForNotifications: true) { state in
            var list = state.activeRules ?? []
            let todayKey = FocusStatsStore.dayKey(for: now, calendar: calendar)
            if let index = list.firstIndex(where: { $0.slot == slot }),
               list[index].rule.effectiveKind == .dailyLimit {
                // Only reset on a genuine calendar day rollover; mid-day monitor replays must not clear usage or safety release.
                if list[index].budgetDayKey != todayKey {
                    list[index].budgetDayKey = todayKey
                    list[index].budgetUsedMinutesToday = 0
                    list[index].budgetReachedDayKey = nil
                    list[index].safetyReleaseUntil = nil
                }
                state.activeRules = list
                state.syncLegacyProjection()
            }
        }
    }

    private static func applyDailyThresholdEvent(
        slot: Int,
        quarter: Int?,
        at now: Date,
        calendar: Calendar,
        to state: inout RuntimeState
    ) {
        var list = state.activeRules ?? []
        guard let index = list.firstIndex(where: { $0.slot == slot }),
              list[index].rule.effectiveKind == .dailyLimit else { return }
        let todayKey = FocusStatsStore.dayKey(for: now, calendar: calendar)
        if list[index].budgetDayKey != todayKey {
            list[index].budgetUsedMinutesToday = 0
            list[index].budgetReachedDayKey = nil
        }
        list[index].budgetDayKey = todayKey
        let limit = list[index].rule.effectiveDailyLimitMinutes
        let dayOn = list[index].rule.activeDays & RestrictionPolicy.dayBit(now, calendar: calendar) != 0
        guard dayOn else {
            state.activeRules = list
            state.syncLegacyProjection()
            return
        }
        if let quarter {
            let milestoneMinutes = max(1, (limit * quarter) / 4)
            list[index].budgetUsedMinutesToday = max(list[index].budgetUsedMinutesToday ?? 0, milestoneMinutes)
        } else {
            list[index].budgetReachedDayKey = todayKey
            list[index].budgetUsedMinutesToday = limit
        }
        state.activeRules = list
        state.syncLegacyProjection()
    }

    static func handleDailyThresholdEvent(
        slot: Int,
        quarter: Int?,
        at now: Date = .now,
        calendar: Calendar = .current
    ) {
        let applied = runExtensionRuntimeWrite(waitForNotifications: true) { state in
            applyDailyThresholdEvent(slot: slot, quarter: quarter, at: now, calendar: calendar, to: &state)
        }
        if !applied {
            // Preserve non-replayed threshold events in App Group defaults for the next accessRuntime/reconcile drain.
            enqueuePendingDailyThresholdEvent(
                PendingDailyThresholdEvent(slot: slot, quarter: quarter, occurredAt: now)
            )
        }
    }

    static func reconcileRestrictions(
        locationAllowed: Bool? = nil,
        intervalEnded: Bool = false,
        endedSlot: Int? = nil,
        intervalStarted: Bool = false,
        startedSlot: Int? = nil,
        waitForNotifications: Bool = false,
        at now: Date = .now,
        calendar: Calendar = .current
    ) {
        runExtensionRuntimeWrite(waitForNotifications: waitForNotifications) { state in
            let todayKey = FocusStatsStore.dayKey(for: now, calendar: calendar)
            var list = state.activeRules ?? []
            for idx in list.indices {
                if locationAllowed == false, list[idx].rule.placeMode != .anywhere {
                    list[idx].insidePlace = false
                    list[idx].confirmedInsidePlace = nil
                    list[idx].placeObservedAt = nil
                    list[idx].focusOccurrenceStart = nil
                }
                let rule = list[idx].rule
                if rule.effectiveKind == .openLimit {
                    continue
                }
                if rule.effectiveKind == .dailyLimit {
                    if let day = list[idx].budgetDayKey, day != todayKey {
                        list[idx].budgetDayKey = todayKey
                        list[idx].budgetUsedMinutesToday = 0
                        list[idx].budgetReachedDayKey = nil
                        list[idx].safetyReleaseUntil = nil
                    }
                    if let reached = list[idx].budgetReachedDayKey, reached != todayKey {
                        list[idx].budgetReachedDayKey = nil
                        list[idx].safetyReleaseUntil = nil
                    }
                    continue
                }

                let startedSlotMatches = startedSlot == nil || startedSlot == list[idx].slot
                // iOS timer coalescing can fire intervalDidStart up to 60s before the start minute.
                let startingImminently = intervalStarted && startedSlotMatches
                    && RestrictionPolicy.isScheduleActive(at: now.addingTimeInterval(60), rule: rule, calendar: calendar)
                let activeNow = RestrictionPolicy.isScheduleActive(at: now, rule: rule, calendar: calendar)
                if rule.isAutoStart,
                   (activeNow || startingImminently),
                   list[idx].focusOccurrenceStart == nil,
                   !(list[idx].safetyReleaseUntil.map { $0 > now } ?? false) {
                    let effectiveStartAt = activeNow ? now : now.addingTimeInterval(60)
                    list[idx].focusOccurrenceStart = RestrictionPolicy.scheduleOccurrenceStart(
                        at: effectiveStartAt, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes,
                        days: rule.activeDays, calendar: calendar
                    )
                }

                let earlyStartPending = rule.isAutoStart
                    && list[idx].focusOccurrenceStart.map({ $0 > now && $0.timeIntervalSince(now) <= 60 }) == true
                let inactiveNow = !activeNow && !startingImminently && !earlyStartPending
                let slotMatches = endedSlot == nil || endedSlot == list[idx].slot
                // iOS timer coalescing can fire intervalDidEnd seconds before the end minute.
                let endingImminently = intervalEnded && slotMatches
                    && !RestrictionPolicy.isScheduleActive(at: now.addingTimeInterval(60), rule: rule, calendar: calendar)
                if inactiveNow || endingImminently {
                    if let occurrence = list[idx].focusOccurrenceStart,
                       occurrence <= now,
                       !(list[idx].safetyReleaseUntil.map { $0 > now } ?? false) {
                        let scheduled = RestrictionPolicy.intervalMinutes(start: rule.startMinutes, end: rule.endMinutes)
                        let elapsed = max(1, min(scheduled, Int(round(now.timeIntervalSince(occurrence) / 60))))
                        FocusStatsStore.recordCompletedSession(
                            sessionKey: "rule|\(rule.id.uuidString)|\(Int(occurrence.timeIntervalSince1970))",
                            minutes: elapsed,
                            endedAt: now,
                            calendar: calendar
                        )
                    }
                    list[idx].focusOccurrenceStart = nil
                    // Coalesced early intervalDidEnd on an autoStart rule must release the shield for the remaining seconds.
                    if endingImminently && rule.isAutoStart {
                        list[idx].safetyReleaseUntil = RestrictionPolicy.nextScheduleEnd(
                            after: now, endMinutes: rule.endMinutes, calendar: calendar
                        )
                    }
                }
            }
            state.activeRules = list
            state.syncLegacyProjection()
        }
    }

    static let activeLockModeKey = "shield.activeLockMode"
    static let activeSessionEndKey = "shield.activeSessionEnd"
    static let activeKindKey = "shield.activeKind"

    static func setShieldMetadata(lockMode: FocusLockMode?, endsAt: Date?, kind: String? = nil) {
        if let lockMode {
            defaults.set(lockMode.rawValue, forKey: activeLockModeKey)
        } else {
            defaults.removeObject(forKey: activeLockModeKey)
        }
        if let endsAt {
            defaults.set(endsAt, forKey: activeSessionEndKey)
        } else {
            defaults.removeObject(forKey: activeSessionEndKey)
        }
        if let kind {
            defaults.set(kind, forKey: activeKindKey)
        } else {
            defaults.removeObject(forKey: activeKindKey)
        }
    }

    static func strictestShieldMetadata(runtimeState: RuntimeState?, at now: Date = .now, calendar: Calendar = .current) -> (lockMode: FocusLockMode, endsAt: Date?, kind: String)? {
        var candidates: [(lockMode: FocusLockMode, endsAt: Date?, kind: String)] = []
        if let quickEnd = QuickFocus.endsAt {
            candidates.append((QuickFocus.lockMode, quickEnd, "focus"))
        }
        for entry in runtimeState?.effectiveRules ?? [] where entry.shouldShield(at: now, calendar: calendar) {
            if entry.rule.effectiveKind == .openLimit {
                continue
            }
            if entry.rule.effectiveKind == .dailyLimit {
                let end = RestrictionPolicy.nextMidnight(after: now, calendar: calendar)
                candidates.append((entry.rule.effectiveLockMode, end, "dailyLimit"))
            } else {
                let end = RestrictionPolicy.nextScheduleEnd(after: now, endMinutes: entry.rule.endMinutes, calendar: calendar)
                candidates.append((entry.rule.effectiveLockMode, end, "focus"))
            }
        }
        return candidates.max { lhs, rhs in
            if lhs.lockMode.precedenceRank != rhs.lockMode.precedenceRank {
                return lhs.lockMode.precedenceRank < rhs.lockMode.precedenceRank
            }
            // Prefer "focus" if both a focus session and a daily limit tie at the exact same lock strength.
            if (lhs.kind == "dailyLimit") != (rhs.kind == "dailyLimit") {
                return lhs.kind == "dailyLimit"
            }
            return (lhs.endsAt ?? .distantPast) < (rhs.endsAt ?? .distantPast)
        }
    }

    /// Reads the atomically persisted runtime snapshot without acquiring runtime.lock or mutating disk.
    private static func readRuntimeSnapshotForMetadata() -> RuntimeState? {
        guard let url = runtimeURL,
              let data = try? Data(contentsOf: url),
              var decoded = try? JSONDecoder().decode(RuntimeState.self, from: data),
              decoded.schemaVersion == 1 || decoded.schemaVersion == 2 else {
            return nil
        }
        decoded.normalizeLegacyIfNeeded()
        return decoded
    }

    private static func buildOpenCountSnapshot(
        runtimeState: RuntimeState?,
        at now: Date,
        calendar: Calendar
    ) -> OpenCountSnapshot {
        var strictlyBlockedTokenKeys: Set<String> = []
        var strictlyBlockedCategoryKeys: Set<String> = []
        var strictlyBlockedTokens: Set<ApplicationToken> = []
        var strictlyBlockedCategories: Set<ActivityCategoryToken> = []

        if QuickFocus.endsAt != nil {
            let qSel = QuickFocus.selection
            for token in qSel.applicationTokens {
                strictlyBlockedTokens.insert(token)
                let key = OpenCountLedger.tokenKey(for: token)
                if !key.isEmpty { strictlyBlockedTokenKeys.insert(key) }
            }
            for cat in qSel.categoryTokens {
                strictlyBlockedCategories.insert(cat)
                let key = OpenCountLedger.categoryKey(for: cat)
                if !key.isEmpty { strictlyBlockedCategoryKeys.insert(key) }
            }
        }

        var openLimitRuleSnapshots: [OpenCountRuleSnapshot] = []
        for entry in runtimeState?.effectiveRules ?? [] {
            let rule = entry.rule
            if rule.effectiveKind == .openLimit {
#if targetEnvironment(simulator)
                let hasSelection = entry.hasTokens || rule.targetCount > 0
#else
                let hasSelection = entry.hasTokens
#endif
                guard hasSelection,
                      !(entry.safetyReleaseUntil.map { $0 > now } ?? false) else {
                    continue
                }
                var coveredTokenKeys = Set(rule.selection.applicationTokens.compactMap { token -> String? in
                    let key = OpenCountLedger.tokenKey(for: token)
                    return key.isEmpty ? nil : key
                })
#if targetEnvironment(simulator)
                if coveredTokenKeys.isEmpty, let perApp = rule.perAppOpenLimits {
                    coveredTokenKeys.formUnion(perApp.keys.filter { !$0.isEmpty })
                }
#endif
                let coveredCategoryKeys = Set(rule.selection.categoryTokens.compactMap { cat -> String? in
                    let key = OpenCountLedger.categoryKey(for: cat)
                    return key.isEmpty ? nil : key
                })
                openLimitRuleSnapshots.append(OpenCountRuleSnapshot(
                    ruleID: rule.id,
                    slot: entry.slot,
                    lockModeRaw: rule.effectiveLockMode.rawValue,
                    activeDays: rule.activeDays,
                    defaultLimit: rule.effectiveDailyOpenLimit,
                    passMinutes: rule.effectiveOpenPassMinutes,
                    perAppLimits: rule.perAppOpenLimits ?? [:],
                    coveredTokenKeys: coveredTokenKeys,
                    coveredCategoryKeys: coveredCategoryKeys,
                    coveredTokens: rule.selection.applicationTokens,
                    coveredCategories: rule.selection.categoryTokens
                ))
            } else if entry.shouldShield(at: now, calendar: calendar) {
                for token in rule.selection.applicationTokens {
                    strictlyBlockedTokens.insert(token)
                    let key = OpenCountLedger.tokenKey(for: token)
                    if !key.isEmpty { strictlyBlockedTokenKeys.insert(key) }
                }
                for cat in rule.selection.categoryTokens {
                    strictlyBlockedCategories.insert(cat)
                    let key = OpenCountLedger.categoryKey(for: cat)
                    if !key.isEmpty { strictlyBlockedCategoryKeys.insert(key) }
                }
            }
        }

        return OpenCountSnapshot(
            strictlyBlockedTokenKeys: strictlyBlockedTokenKeys,
            strictlyBlockedCategoryKeys: strictlyBlockedCategoryKeys,
            strictlyBlockedTokens: strictlyBlockedTokens,
            strictlyBlockedCategories: strictlyBlockedCategories,
            rules: openLimitRuleSnapshots
        )
    }

    @discardableResult
    static func syncOpenCountSnapshot(
        runtimeState: RuntimeState? = nil,
        at now: Date = .now,
        calendar: Calendar = .current
    ) -> (activePassKeys: Set<String>, strictlyBlockedTokenKeys: Set<String>) {
        let state = runtimeState ?? readRuntimeSnapshotForMetadata()
        let snapshot = buildOpenCountSnapshot(runtimeState: state, at: now, calendar: calendar)
        let activePassKeys = OpenCountLedger.syncSnapshot(snapshot, at: now, calendar: calendar)
        return (activePassKeys, snapshot.strictlyBlockedTokenKeys)
    }

    static func syncShieldMetadata(runtimeState: RuntimeState? = nil, at now: Date = .now) {
        let state = runtimeState ?? readRuntimeSnapshotForMetadata()
        if let resolved = strictestShieldMetadata(runtimeState: state, at: now) {
            setShieldMetadata(lockMode: resolved.lockMode, endsAt: resolved.endsAt, kind: resolved.kind)
        } else {
            setShieldMetadata(lockMode: nil, endsAt: nil, kind: nil)
        }
        _ = syncOpenCountSnapshot(runtimeState: state, at: now)
    }

    static func clearRestrictions() {
        ManagedSettingsStore(named: .roomDNS).clearAllSettings()
        for slot in 0..<maxConcurrentRules {
            ManagedSettingsStore(named: .ruleSlot(slot)).clearAllSettings()
        }
        if QuickFocus.endsAt == nil {
            setShieldMetadata(lockMode: nil, endsAt: nil, kind: nil)
        } else {
            setShieldMetadata(lockMode: QuickFocus.lockMode, endsAt: QuickFocus.endsAt, kind: "focus")
        }
        _ = syncOpenCountSnapshot(runtimeState: RuntimeState(), at: .now)
    }

    static func clearAllRestrictions() {
        ManagedSettingsStore(named: .roomDNS).clearAllSettings()
        for slot in 0..<maxConcurrentRules {
            ManagedSettingsStore(named: .ruleSlot(slot)).clearAllSettings()
        }
        QuickFocus.finish(completed: false)
        setShieldMetadata(lockMode: nil, endsAt: nil, kind: nil)
        _ = syncOpenCountSnapshot(runtimeState: RuntimeState(), at: .now)
    }

    private static func apply(_ state: RuntimeState, at now: Date) {
        ManagedSettingsStore(named: .roomDNS).clearAllSettings()
        let snapshot = buildOpenCountSnapshot(runtimeState: state, at: now, calendar: .current)
        _ = OpenCountLedger.syncSnapshot(snapshot, at: now)
        let bySlot = Dictionary(uniqueKeysWithValues: (state.activeRules ?? []).map { ($0.slot, $0) })
        for slot in 0..<maxConcurrentRules {
            let store = ManagedSettingsStore(named: .ruleSlot(slot))
            guard let entry = bySlot[slot], entry.shouldShield(at: now) else {
                store.clearAllSettings()
                continue
            }
            // Screen Time authorization can be revoked by the device owner. This is not a device lock.
            store.application.denyAppRemoval = entry.rule.enforcesAppRemoval ? true : nil
            let value = entry.rule.selection
            if entry.rule.effectiveKind == .openLimit {
                let ruleSnapshot = snapshot.rules.first(where: { $0.ruleID == entry.rule.id })
                    ?? OpenCountRuleSnapshot(
                        ruleID: entry.rule.id,
                        slot: entry.slot,
                        lockModeRaw: entry.rule.effectiveLockMode.rawValue,
                        activeDays: entry.rule.activeDays,
                        defaultLimit: entry.rule.effectiveDailyOpenLimit,
                        passMinutes: entry.rule.effectiveOpenPassMinutes,
                        perAppLimits: entry.rule.perAppOpenLimits ?? [:],
                        coveredTokenKeys: Set(value.applicationTokens.compactMap {
                            let k = OpenCountLedger.tokenKey(for: $0)
                            return k.isEmpty ? nil : k
                        }),
                        coveredCategoryKeys: Set(value.categoryTokens.compactMap {
                            let k = OpenCountLedger.categoryKey(for: $0)
                            return k.isEmpty ? nil : k
                        }),
                        coveredTokens: value.applicationTokens,
                        coveredCategories: value.categoryTokens
                    )
                let exceptTokens = OpenCountLedger.activePassTokens(
                    coveredBy: ruleSnapshot,
                    strictlyBlockedTokens: snapshot.strictlyBlockedTokens,
                    strictlyBlockedTokenKeys: snapshot.strictlyBlockedTokenKeys,
                    strictlyBlockedCategories: snapshot.strictlyBlockedCategories,
                    strictlyBlockedCategoryKeys: snapshot.strictlyBlockedCategoryKeys,
                    at: now
                )
                let exceptCategories = OpenCountLedger.activePassCategories(
                    coveredBy: ruleSnapshot,
                    strictlyBlockedCategories: snapshot.strictlyBlockedCategories,
                    strictlyBlockedCategoryKeys: snapshot.strictlyBlockedCategoryKeys,
                    at: now
                )
                let shieldedApps = value.applicationTokens.subtracting(exceptTokens)
                store.shield.applications = shieldedApps.isEmpty ? nil : shieldedApps
                let shieldedCategories = value.categoryTokens.subtracting(exceptCategories)
                if shieldedCategories.isEmpty {
                    store.shield.applicationCategories = nil
                } else if exceptTokens.isEmpty {
                    store.shield.applicationCategories = .specific(shieldedCategories)
                } else {
                    store.shield.applicationCategories = .specific(shieldedCategories, except: exceptTokens)
                }
                store.shield.webDomains = value.webDomainTokens.isEmpty ? nil : value.webDomainTokens
                store.shield.webDomainCategories = value.categoryTokens.isEmpty ? nil : .specific(value.categoryTokens)
            } else {
                store.shield.applications = value.applicationTokens.isEmpty ? nil : value.applicationTokens
                store.shield.applicationCategories = value.categoryTokens.isEmpty ? nil : .specific(value.categoryTokens)
                store.shield.webDomains = value.webDomainTokens.isEmpty ? nil : value.webDomainTokens
                store.shield.webDomainCategories = value.categoryTokens.isEmpty ? nil : .specific(value.categoryTokens)
            }
        }
        if let resolved = strictestShieldMetadata(runtimeState: state, at: now) {
            setShieldMetadata(lockMode: resolved.lockMode, endsAt: resolved.endsAt, kind: resolved.kind)
        } else {
            setShieldMetadata(lockMode: nil, endsAt: nil, kind: nil)
        }
    }
}
