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
}

extension ManagedSettingsStore.Name {
    static let roomDNS = Self("roomdns.focus")
    static let quickFocus = Self("roomdns.quick-focus")
}

enum FocusLockMode: String, Codable, CaseIterable, Identifiable {
    case deepLock
    case cooldown
    case flexible

    var id: String { rawValue }
    static let cooldownSeconds = 45

    var enforcesAppRemovalLock: Bool { self == .deepLock }
    var allowsEarlyExit: Bool { self != .deepLock }
}

struct FocusStatsSnapshot: Equatable {
    let todayMinutes: Int
    let totalMinutes: Int
    let completedSessions: Int
    let streakDays: Int
}

enum FocusStatsStore {
    private static let dailyMinutesKey = "focusStats.dailyMinutes"
    private static let totalSessionsKey = "focusStats.totalSessions"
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
        defaults.set(defaults.integer(forKey: totalSessionsKey) + 1, forKey: totalSessionsKey)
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
}

// A timed, placeless session in its own store, so rule changes never touch it and it never touches rules.
// A one-shot OS schedule ends it in the monitor extension even if the app is not running.
enum QuickFocus {
    static let durations = [15, 25, 50, 90] // DeviceActivity rejects intervals shorter than 15 minutes.
    private static let startKey = "quickFocus.startedAt"
    private static let endKey = "quickFocus.endsAt"
    private static let selectionKey = "quickFocus.selection"
    private static let lockModeKey = "quickFocus.lockMode"

    static var startedAt: Date? {
        guard endsAt != nil else { return nil }
        return SharedState.defaults.object(forKey: startKey) as? Date
    }

    static var endsAt: Date? {
        (SharedState.defaults.object(forKey: endKey) as? Date).flatMap { $0 > .now ? $0 : nil }
    }

    static var lockMode: FocusLockMode {
        get {
            SharedState.defaults.string(forKey: lockModeKey)
                .flatMap(FocusLockMode.init(rawValue:)) ?? .deepLock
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
        SharedState.defaults.set(startedAt, forKey: startKey)
        SharedState.defaults.set(end, forKey: endKey)
        SharedState.defaults.set(lockMode.rawValue, forKey: lockModeKey)
        SharedState.setShieldMetadata(lockMode: lockMode, endsAt: end)
        let store = ManagedSettingsStore(named: .quickFocus)
        store.application.denyAppRemoval = lockMode.enforcesAppRemovalLock ? true : nil
        store.shield.applications = selection.applicationTokens.isEmpty ? nil : selection.applicationTokens
        store.shield.applicationCategories = selection.categoryTokens.isEmpty ? nil : .specific(selection.categoryTokens)
        store.shield.webDomains = selection.webDomainTokens.isEmpty ? nil : selection.webDomainTokens
        store.shield.webDomainCategories = selection.categoryTokens.isEmpty ? nil : .specific(selection.categoryTokens)
    }

    static func finish(completed: Bool = false) {
        if completed, let rawEnd = SharedState.defaults.object(forKey: endKey) as? Date {
            let rawStart = SharedState.defaults.object(forKey: startKey) as? Date
            let minutes = rawStart.map { max(1, Int(round(rawEnd.timeIntervalSince($0) / 60))) } ?? 15
            FocusStatsStore.recordCompletedSession(
                sessionKey: "quick|\(Int(rawEnd.timeIntervalSince1970))",
                minutes: minutes,
                endedAt: rawEnd
            )
        }
        ManagedSettingsStore(named: .quickFocus).clearAllSettings()
        SharedState.defaults.removeObject(forKey: endKey)
        SharedState.defaults.removeObject(forKey: startKey)
        SharedState.syncShieldMetadata()
    }

    /// Clears a session whose end time has passed, whoever notices first.
    static func reconcile() {
        guard let rawEnd = SharedState.defaults.object(forKey: endKey) as? Date else {
            finish(completed: false)
            return
        }
        if rawEnd <= .now {
            finish(completed: true)
        }
    }
}

enum PlaceMode: String, Codable {
    case gps
    case anywhere // Time only: no place and no Location access. Still needs an explicit Start focus.
    case nfc // Decode-only compatibility: old rules remain editable, never active.
}

struct FocusRule: Codable, Identifiable {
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

    var activeDays: Int { days ?? RestrictionPolicy.everyDay }
    var effectiveLockMode: FocusLockMode { lockMode ?? .cooldown }
    var enforcesAppRemoval: Bool { preventAppRemoval == true || effectiveLockMode == .deepLock }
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
                  let start = calendar.date(bySettingHour: rule.startMinutes / 60, minute: rule.startMinutes % 60,
                                            second: 0, of: day),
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

// A single applied configuration: saving an editable rule never changes this snapshot.
struct RuntimeState: Codable {
    var schemaVersion = 1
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

    func placeFocusConfirmed(at date: Date, calendar: Calendar = .current) -> Bool {
        guard let rule, let placeFocusOccurrenceStart else { return false }
        return placeFocusOccurrenceStart == RestrictionPolicy.scheduleOccurrenceStart(
            at: date, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes, days: rule.activeDays,
            calendar: calendar)
    }

    func canStartPlaceFocus(at date: Date, calendar: Calendar = .current) -> Bool {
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
        guard schemaVersion == 1, let rule else { return false }
        return RestrictionPolicy.shouldShield(
            ruleEnabled: enabled && !recoveryPaused,
            hasSelection: !rule.selection.applicationTokens.isEmpty
                || !rule.selection.categoryTokens.isEmpty
                || !rule.selection.webDomainTokens.isEmpty,
            scheduleActive: RestrictionPolicy.isScheduleActive(at: date, rule: rule),
            placeMode: rule.placeMode, insidePlace: insidePlace, placeFocusConfirmed: placeFocusConfirmed(at: date),
            safetyReleased: safetyReleaseUntil.map { $0 > date } ?? false
        )
    }
}

enum SharedState {
    static let appGroupIdentifier = "group.com.exchip.roomdns"
    static let defaults = UserDefaults(suiteName: appGroupIdentifier) ?? .standard
    private static let emergencyClearedAtKey = "runtime.emergencyClearedAt"
    private static let emergencyClearedPauseKey = "runtime.emergencyClearedPause"

    enum StorageError: LocalizedError {
        case unavailable, invalidRules, invalidRuntime, placeNotReady
        var errorDescription: String? {
            let key: String
            switch self {
            case .placeNotReady: key = "Confirm your location inside the saved place during its schedule, then try again."
            case .unavailable: key = "Shared storage is unavailable. Your rules have not been replaced."
            case .invalidRules: key = "Saved rules could not be read. The original data has been kept."
            case .invalidRuntime: key = "The active rule could not be read. The original data has been kept."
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
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: lockURL.path)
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
                    guard state.schemaVersion == 1 else { throw StorageError.invalidRuntime }
                } catch { throw StorageError.invalidRuntime }
            } else {
                state = try legacyRuntime()
            }
            // Keep legacy NFC rule data for editing, but never resume its old runtime session.
            if state.rule?.placeMode == .nfc {
                state.enabled = false
                state.nfcActive = false
                state.placeFocusOccurrenceStart = nil
            }
            let appliedAt = Date.now
            // Honor any emergency restore tombstone written while runtime.lock was contended.
            var consumedEmergencyTombstone = false
            if let emergencyAt = defaults.object(forKey: emergencyClearedAtKey) as? Date {
                let emergencyPause = defaults.bool(forKey: emergencyClearedPauseKey)
                applyEmergencyClear(to: &state, pause: emergencyPause, at: emergencyAt)
                consumedEmergencyTombstone = true
                if write {
                    defaults.removeObject(forKey: emergencyClearedAtKey)
                    defaults.removeObject(forKey: emergencyClearedPauseKey)
                }
            }
            let previousNotification = state.notificationSnapshot
            result = try body(&state)
            let shouldPersist = write || !exists || consumedEmergencyTombstone
            if write || consumedEmergencyTombstone {
                let safetyReleasedNow = state.safetyReleaseUntil.map { $0 > appliedAt } ?? false
                let snapshot = RestrictionNotificationSnapshot(
                    ruleID: state.rule?.id, ruleName: state.rule?.name ?? "",
                    generation: state.generation,
                    insidePlace: state.enabled && !state.recoveryPaused && !safetyReleasedNow && state.rule?.placeMode == .gps
                        ? state.confirmedInsidePlace : nil,
                    shielding: state.shouldShield(at: appliedAt))
                pendingEvents = snapshot.events(since: previousNotification)
                state.notificationSnapshot = snapshot
            }
            if shouldPersist {
                try JSONEncoder().encode(state).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                if consumedEmergencyTombstone {
                    defaults.removeObject(forKey: emergencyClearedAtKey)
                    defaults.removeObject(forKey: emergencyClearedPauseKey)
                }
            }
            if write || consumedEmergencyTombstone {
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
        state.generation = UUID()
        state.nfcActive = false
        state.insidePlace = false
        state.confirmedInsidePlace = nil
        state.placeObservedAt = nil
        state.placeFocusOccurrenceStart = nil
        if pause || state.rule == nil {
            state.recoveryPaused = true
            state.enabled = false
            state.safetyReleaseUntil = nil
        } else if let rule = state.rule {
            state.safetyReleaseUntil = RestrictionPolicy.nextScheduleEnd(after: now, endMinutes: rule.endMinutes)
        }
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
              value.allSatisfy({ (0..<1440).contains($0.startMinutes)
                  && (0..<1440).contains($0.endMinutes)
                  && RestrictionPolicy.intervalMinutes(start: $0.startMinutes, end: $0.endMinutes) >= 15
                  && (1...RestrictionPolicy.everyDay).contains($0.activeDays) })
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
        return RuntimeState(rule: rule, enabled: mode == .gps, insidePlace: false,
                            nfcActive: false,
                            safetyReleaseUntil: defaults.object(forKey: "safetyReleaseUntil") as? Date)
    }

    static var activeRuleID: UUID? { runtime.rule?.id }
    static var appliedRule: FocusRule? { runtime.rule }
    static var ruleEnabled: Bool { let state = runtime; return state.enabled && !state.recoveryPaused }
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

    static func activate(_ rule: FocusRule) throws {
        clearEmergencyTombstone()
        try accessRuntime(write: true) { state in
            guard rule.placeMode == .anywhere || (rule.placeMode == .gps && rule.hasPlace) else { throw StorageError.placeNotReady }
            state = RuntimeState(rule: rule, enabled: true)
        }
    }

    static func deactivate() throws {
        clearEmergencyTombstone()
        try accessRuntime(write: true) { state in
            state = RuntimeState(recoveryPaused: true)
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
            guard state.enabled, !state.recoveryPaused, let rule = state.rule,
                  state.safetyReleaseUntil.map({ $0 <= now }) ?? true,
                  rule.placeMode == .anywhere || (rule.placeMode == .gps && state.insidePlace),
                  state.placeFocusConfirmed(at: now, calendar: calendar),
                  let occurrence = RestrictionPolicy.scheduleOccurrenceStart(
                    at: now, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes, days: rule.activeDays,
                    calendar: calendar),
                  RestrictionPolicy.unlockSessionID(generation: state.generation, occurrenceStart: occurrence) == sessionID
            else { return false }
            state.generation = UUID()
            state.nfcActive = false
            state.insidePlace = false
            state.confirmedInsidePlace = nil
            state.placeObservedAt = nil
            state.placeFocusOccurrenceStart = nil
            state.safetyReleaseUntil = RestrictionPolicy.nextScheduleEnd(
                after: now, endMinutes: rule.endMinutes, calendar: calendar)
            return true
        }
    }

    static func setInsidePlace(_ inside: Bool, generation: UUID? = nil, confirmed: Bool = false,
                               observedAt: Date = .now) {
        do {
            try accessRuntime(write: true) { state in
                if let generation, state.generation != generation { return }
                guard state.rule?.placeMode == .gps, state.enabled, !state.recoveryPaused else { return }
                state.insidePlace = inside
                if confirmed {
                    state.confirmedInsidePlace = inside
                    state.placeObservedAt = observedAt
                }
                if !inside {
                    state.placeFocusOccurrenceStart = nil
                    if !confirmed {
                        state.placeObservedAt = nil
                    }
                }
            }
        } catch { clearRestrictions() }
    }

    static func startPlaceFocus(generation: UUID, at now: Date = .now,
                                calendar: Calendar = .current) throws {
        try accessRuntime(write: true) { state in
            guard state.generation == generation, state.canStartPlaceFocus(at: now, calendar: calendar),
                  let rule = state.rule else { throw StorageError.placeNotReady }
            state.safetyReleaseUntil = nil // Only a fresh, explicit Start focus can resume after recovery.
            state.placeFocusOccurrenceStart = RestrictionPolicy.scheduleOccurrenceStart(
                at: now, startMinutes: rule.startMinutes, endMinutes: rule.endMinutes, days: rule.activeDays,
                calendar: calendar)
        }
    }

    static func reconcileRestrictions(
        locationAllowed: Bool? = nil,
        intervalEnded: Bool = false,
        waitForNotifications: Bool = false
    ) {
        do {
            try accessRuntime(write: true, waitForNotifications: waitForNotifications) { state in
                let now = Date.now
                if locationAllowed == false, state.rule?.placeMode != .anywhere {
                    state.insidePlace = false
                    state.confirmedInsidePlace = nil
                    state.placeObservedAt = nil
                    state.placeFocusOccurrenceStart = nil
                }
                if let rule = state.rule {
                    let inactiveNow = !RestrictionPolicy.isScheduleActive(at: now, rule: rule)
                    // iOS timer coalescing can fire intervalDidEnd seconds before the end minute.
                    let endingImminently = intervalEnded && !RestrictionPolicy.isScheduleActive(at: now.addingTimeInterval(60), rule: rule)
                    if inactiveNow || endingImminently {
                        if let occurrence = state.placeFocusOccurrenceStart,
                           state.enabled, !state.recoveryPaused,
                           !(state.safetyReleaseUntil.map { $0 > now } ?? false) {
                            let scheduled = RestrictionPolicy.intervalMinutes(start: rule.startMinutes, end: rule.endMinutes)
                            let elapsed = max(1, min(scheduled, Int(round(now.timeIntervalSince(occurrence) / 60))))
                            FocusStatsStore.recordCompletedSession(
                                sessionKey: "rule|\(rule.id.uuidString)|\(Int(occurrence.timeIntervalSince1970))",
                                minutes: elapsed,
                                endedAt: now
                            )
                        }
                        state.placeFocusOccurrenceStart = nil
                    }
                }
            }
        } catch { clearRestrictions() }
    }

    static let activeLockModeKey = "shield.activeLockMode"
    static let activeSessionEndKey = "shield.activeSessionEnd"

    static func setShieldMetadata(lockMode: FocusLockMode?, endsAt: Date?) {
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
    }

    static func syncShieldMetadata(runtimeState: RuntimeState? = nil, at now: Date = .now) {
        if let quickEnd = QuickFocus.endsAt {
            setShieldMetadata(lockMode: QuickFocus.lockMode, endsAt: quickEnd)
            return
        }
        if let state = runtimeState, state.shouldShield(at: now), let rule = state.rule {
            let end = RestrictionPolicy.nextScheduleEnd(after: now, endMinutes: rule.endMinutes)
            setShieldMetadata(lockMode: rule.effectiveLockMode, endsAt: end)
            return
        }
        setShieldMetadata(lockMode: nil, endsAt: nil)
    }

    static func clearRestrictions() {
        ManagedSettingsStore(named: .roomDNS).clearAllSettings()
        if QuickFocus.endsAt == nil {
            setShieldMetadata(lockMode: nil, endsAt: nil)
        }
    }

    static func clearAllRestrictions() {
        ManagedSettingsStore(named: .roomDNS).clearAllSettings()
        QuickFocus.finish(completed: false)
        setShieldMetadata(lockMode: nil, endsAt: nil)
    }

    private static func apply(_ state: RuntimeState, at now: Date) {
        let store = ManagedSettingsStore(named: .roomDNS)
        guard state.shouldShield(at: now), let rule = state.rule else {
            store.clearAllSettings()
            syncShieldMetadata(runtimeState: state, at: now)
            return
        }
        // Screen Time authorization can be revoked by the device owner. This is not a device lock.
        store.application.denyAppRemoval = rule.enforcesAppRemoval ? true : nil
        let value = rule.selection
        store.shield.applications = value.applicationTokens.isEmpty ? nil : value.applicationTokens
        store.shield.applicationCategories = value.categoryTokens.isEmpty ? nil : .specific(value.categoryTokens)
        store.shield.webDomains = value.webDomainTokens.isEmpty ? nil : value.webDomainTokens
        store.shield.webDomainCategories = value.categoryTokens.isEmpty ? nil : .specific(value.categoryTokens)
        syncShieldMetadata(runtimeState: state, at: now)
    }
}
