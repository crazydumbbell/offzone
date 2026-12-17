import Darwin
import DeviceActivity
import Foundation
import ManagedSettings

extension DeviceActivityName {
    static let openLimitReapply = Self("offzone.open-limit-reapply")
}

struct OpenCountRuleSnapshot: Codable, Equatable {
    let ruleID: UUID
    let slot: Int
    let lockModeRaw: String
    let activeDays: Int
    let defaultLimit: Int
    let passMinutes: Int
    let perAppLimits: [String: Int]
    let coveredTokenKeys: Set<String>
    let coveredCategoryKeys: Set<String>

    var lockPrecedenceRank: Int {
        switch lockModeRaw {
        case "deepLock": 2
        case "cooldown": 1
        default: 0
        }
    }

    func limit(for tokenKey: String) -> Int {
        min(max(perAppLimits[tokenKey] ?? defaultLimit, OpenCountLedger.minLimit), OpenCountLedger.maxLimit)
    }

    func isActive(at date: Date, calendar: Calendar = .current) -> Bool {
        let weekday = calendar.component(.weekday, from: date)
        let bit = 1 << ((weekday + 5) % 7)
        return activeDays & bit != 0
    }

    func covers(tokenKey: String) -> Bool {
        coveredTokenKeys.contains(tokenKey)
    }
}

struct OpenCountSnapshot: Codable, Equatable {
    var schemaVersion: Int = 1
    var strictlyBlockedTokenKeys: Set<String> = []
    var strictlyBlockedCategoryKeys: Set<String> = []
    var rules: [OpenCountRuleSnapshot] = []
}

struct OpenCountLedgerState: Codable, Equatable {
    var schemaVersion: Int = 1
    var maxObservedAt: Date? = nil
    var opensByToken: [String: [Date]] = [:]
    var activePasses: [String: Date] = [:]
}

struct OpenCountStatus: Equatable {
    let tokenKey: String
    let isManaged: Bool
    let isStrictlyBlocked: Bool
    let usedCount: Int
    let limit: Int
    let passMinutes: Int
    let lockModeRaw: String
    let nextResetAt: Date?
    let activePassExpiresAt: Date?
    let matchingSlots: [Int]

    var remaining: Int {
        isManaged ? max(0, limit - usedCount) : 0
    }

    var isLimitReached: Bool {
        isManaged && remaining == 0
    }

    var canOpenNow: Bool {
        isManaged && !isStrictlyBlocked && remaining > 0
    }

    var isDeepLock: Bool {
        lockModeRaw == "deepLock"
    }
}

struct OpenCountConsumeResult: Equatable {
    let granted: Bool
    let status: OpenCountStatus
    let passExpiresAt: Date?
}

struct OpenCountReapplySchedule: Equatable {
    let intervalStart: DateComponents
    let intervalEnd: DateComponents
    let warningTime: DateComponents?
    let effectiveEnd: Date
}

enum OpenCountLedger {
    static let appGroupIdentifier = "group.com.exchip.roomdns"
    static let rollingWindowSeconds: TimeInterval = 86_400
    static let minLimit = 1
    static let maxLimit = 50
    static let defaultLimit = 3
    static let minPassMinutes = 1
    static let maxPassMinutes = 60
    static let defaultPassMinutes = 5
    static let minDeviceActivityMinutes = 15

    private static let ledgerFileName = "open-count-ledger-v1.json"
    private static let snapshotFileName = "open-count-snapshot-v1.json"
    private static let lockFileName = "open-count.lock"

    static func ruleSlotStoreName(_ slot: Int) -> ManagedSettingsStore.Name {
        ManagedSettingsStore.Name("offzone.slot.\(slot)")
    }

    static func tokenKey(for token: ApplicationToken) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return (try? encoder.encode(token))?.base64EncodedString() ?? ""
    }

    static func categoryKey(for token: ActivityCategoryToken) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return (try? encoder.encode(token))?.base64EncodedString() ?? ""
    }

    static func decodeApplicationToken(from key: String) -> ApplicationToken? {
        guard let data = Data(base64Encoded: key) else { return nil }
        return try? JSONDecoder().decode(ApplicationToken.self, from: data)
    }

    static func clampLimit(_ value: Int) -> Int {
        min(max(value, minLimit), maxLimit)
    }

    static func clampPassMinutes(_ value: Int) -> Int {
        min(max(value, minPassMinutes), maxPassMinutes)
    }

    /// Computes a `DeviceActivitySchedule` that respects Apple's 15-minute minimum interval.
    /// For passes shorter than 15 minutes, schedules a 15-minute span with `warningTime` firing at `passMinutes`.
    static func reapplyScheduleComponents(passMinutes: Int, from now: Date) -> OpenCountReapplySchedule {
        let clamped = clampPassMinutes(passMinutes)
        let effectiveEnd = now.addingTimeInterval(TimeInterval(clamped * 60))
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        let start = utc.dateComponents(parts, from: now)
        if clamped >= minDeviceActivityMinutes {
            return OpenCountReapplySchedule(
                intervalStart: start,
                intervalEnd: utc.dateComponents(parts, from: effectiveEnd),
                warningTime: nil,
                effectiveEnd: effectiveEnd
            )
        }
        let spanEnd = now.addingTimeInterval(TimeInterval(minDeviceActivityMinutes * 60))
        return OpenCountReapplySchedule(
            intervalStart: start,
            intervalEnd: utc.dateComponents(parts, from: spanEnd),
            warningTime: DateComponents(minute: minDeviceActivityMinutes - clamped),
            effectiveEnd: effectiveEnd
        )
    }

    static func reapplyScheduleComponents(until expiry: Date, from now: Date) -> OpenCountReapplySchedule {
        let remainingMinutes = max(minPassMinutes, Int(ceil(max(1, expiry.timeIntervalSince(now)) / 60)))
        return reapplyScheduleComponents(passMinutes: remainingMinutes, from: now)
    }

    static func formattedDuration(seconds: TimeInterval, hmFormat: String, mFormat: String) -> String {
        let totalMinutes = max(1, Int(ceil(max(0, seconds) / 60)))
        let hours = totalMinutes / 60
        let minutes = totalMinutes % 60
        if hours > 0 {
            return String(format: hmFormat, hours, minutes)
        }
        return String(format: mFormat, minutes)
    }

    static var defaultStorageDirectory: URL? {
#if targetEnvironment(simulator)
        let directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("RoomDNSSimulator", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        } catch {
            return nil
        }
        return directory
#else
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupIdentifier)
#endif
    }

    private static func ledgerURL(in directory: URL) -> URL {
        directory.appendingPathComponent(ledgerFileName)
    }

    private static func snapshotURL(in directory: URL) -> URL {
        directory.appendingPathComponent(snapshotFileName)
    }

    private static func lockURL(in directory: URL) -> URL {
        directory.appendingPathComponent(lockFileName)
    }

    private static func withLock<T>(directory: URL, _ body: () throws -> T) rethrows -> T? {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        } catch {
            return nil
        }
        let path = lockURL(in: directory).path
        let existed = FileManager.default.fileExists(atPath: path)
        let fd = open(path, O_CREAT | O_RDWR, S_IRUSR | S_IWUSR)
        guard fd >= 0 else { return nil }
        if !existed {
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: path
            )
        }
        var locked = false
        for _ in 0..<20 {
            if flock(fd, LOCK_EX | LOCK_NB) == 0 {
                locked = true
                break
            }
            guard errno == EWOULDBLOCK || errno == EINTR else {
                close(fd)
                return nil
            }
            usleep(5_000)
        }
        guard locked else {
            close(fd)
            return nil
        }
        defer {
            flock(fd, LOCK_UN)
            close(fd)
        }
        return try body()
    }

    private static func readSnapshotLocked(in directory: URL) -> OpenCountSnapshot {
        let url = snapshotURL(in: directory)
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode(OpenCountSnapshot.self, from: data),
              decoded.schemaVersion == 1 else {
            return OpenCountSnapshot()
        }
        return decoded
    }

    private static func writeSnapshotLocked(_ snapshot: OpenCountSnapshot, in directory: URL) {
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        try? data.write(to: snapshotURL(in: directory), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private static func readLedgerLocked(in directory: URL) -> OpenCountLedgerState {
        let url = ledgerURL(in: directory)
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode(OpenCountLedgerState.self, from: data),
              decoded.schemaVersion == 1 else {
            return OpenCountLedgerState()
        }
        return decoded
    }

    private static func writeLedgerLocked(_ state: OpenCountLedgerState, in directory: URL) {
        guard let data = try? JSONEncoder().encode(state) else { return }
        try? data.write(to: ledgerURL(in: directory), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private static func pruneLedger(_ state: inout OpenCountLedgerState, at effectiveNow: Date, coalescingGraceSeconds: TimeInterval = 0) -> [String] {
        let cutoff = effectiveNow.addingTimeInterval(-rollingWindowSeconds)
        var cleanedOpens: [String: [Date]] = [:]
        for (key, timestamps) in state.opensByToken {
            let active = timestamps.filter { $0 > cutoff }.sorted()
            if !active.isEmpty {
                cleanedOpens[key] = active
            }
        }
        state.opensByToken = cleanedOpens

        let expiryThreshold = effectiveNow.addingTimeInterval(coalescingGraceSeconds)
        var expiredPassKeys: [String] = []
        for (key, expiresAt) in state.activePasses where expiresAt <= expiryThreshold {
            expiredPassKeys.append(key)
        }
        for key in expiredPassKeys {
            state.activePasses.removeValue(forKey: key)
        }
        return expiredPassKeys.sorted()
    }

    private static func evaluateStatus(
        tokenKey: String,
        categoryKey: String?,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState,
        at effectiveNow: Date,
        calendar: Calendar
    ) -> OpenCountStatus {
        let strictlyBlocked = snapshot.strictlyBlockedTokenKeys.contains(tokenKey)
            || categoryKey.map { snapshot.strictlyBlockedCategoryKeys.contains($0) } == true

        let matchingRules = snapshot.rules.filter {
            $0.isActive(at: effectiveNow, calendar: calendar) && $0.covers(tokenKey: tokenKey)
        }

        let cutoff = effectiveNow.addingTimeInterval(-rollingWindowSeconds)
        let activeOpens = (ledger.opensByToken[tokenKey] ?? []).filter { $0 > cutoff }.sorted()
        let activePassExpiresAt = ledger.activePasses[tokenKey].flatMap { $0 > effectiveNow ? $0 : nil }

        guard !matchingRules.isEmpty else {
            return OpenCountStatus(
                tokenKey: tokenKey,
                isManaged: false,
                isStrictlyBlocked: strictlyBlocked,
                usedCount: activeOpens.count,
                limit: defaultLimit,
                passMinutes: defaultPassMinutes,
                lockModeRaw: "flexible",
                nextResetAt: activeOpens.first?.addingTimeInterval(rollingWindowSeconds),
                activePassExpiresAt: activePassExpiresAt,
                matchingSlots: []
            )
        }

        let strictestLimit = matchingRules.map { $0.limit(for: tokenKey) }.min() ?? defaultLimit
        let strictestPassMinutes = matchingRules.map(\.passMinutes).min() ?? defaultPassMinutes
        let strictestLockMode = matchingRules.max(by: { $0.lockPrecedenceRank < $1.lockPrecedenceRank })?.lockModeRaw ?? "flexible"
        let slots = matchingRules.map(\.slot).sorted()

        return OpenCountStatus(
            tokenKey: tokenKey,
            isManaged: true,
            isStrictlyBlocked: strictlyBlocked,
            usedCount: activeOpens.count,
            limit: strictestLimit,
            passMinutes: strictestPassMinutes,
            lockModeRaw: strictestLockMode,
            nextResetAt: activeOpens.first?.addingTimeInterval(rollingWindowSeconds),
            activePassExpiresAt: activePassExpiresAt,
            matchingSlots: slots
        )
    }

    // MARK: - Public ApplicationToken API

    static func status(
        for token: ApplicationToken,
        categoryToken: ActivityCategoryToken? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil
    ) -> OpenCountStatus {
        let key = tokenKey(for: token)
        let catKey = categoryToken.map(categoryKey(for:))
        return status(forTokenKey: key, categoryKey: catKey, at: now, calendar: calendar, directory: directory)
    }

    @discardableResult
    static func consumeOpenPass(
        for token: ApplicationToken,
        categoryToken: ActivityCategoryToken? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        mutateStores: Bool = true
    ) -> OpenCountConsumeResult {
        let key = tokenKey(for: token)
        let catKey = categoryToken.map(categoryKey(for:))
        return consumeOpenPass(
            forTokenKey: key,
            categoryKey: catKey,
            at: now,
            calendar: calendar,
            directory: directory,
            mutateStores: mutateStores
        )
    }

    // MARK: - Token-key API (directly unit-testable without opaque tokens)

    static func status(
        forTokenKey tokenKey: String,
        categoryKey: String? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil
    ) -> OpenCountStatus {
        guard let dir = directory ?? defaultStorageDirectory else {
            return OpenCountStatus(
                tokenKey: tokenKey,
                isManaged: false,
                isStrictlyBlocked: false,
                usedCount: 0,
                limit: defaultLimit,
                passMinutes: defaultPassMinutes,
                lockModeRaw: "flexible",
                nextResetAt: nil,
                activePassExpiresAt: nil,
                matchingSlots: []
            )
        }
        let result = withLock(directory: dir) { () -> OpenCountStatus in
            let snapshot = readSnapshotLocked(in: dir)
            let ledger = readLedgerLocked(in: dir)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            return evaluateStatus(
                tokenKey: tokenKey,
                categoryKey: categoryKey,
                snapshot: snapshot,
                ledger: ledger,
                at: effectiveNow,
                calendar: calendar
            )
        }
        return result ?? OpenCountStatus(
            tokenKey: tokenKey,
            isManaged: false,
            isStrictlyBlocked: false,
            usedCount: 0,
            limit: defaultLimit,
            passMinutes: defaultPassMinutes,
            lockModeRaw: "flexible",
            nextResetAt: nil,
            activePassExpiresAt: nil,
            matchingSlots: []
        )
    }

    @discardableResult
    static func syncSnapshot(
        _ snapshot: OpenCountSnapshot,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        mutateStores: Bool = true
    ) -> Set<String> {
        guard let dir = directory ?? defaultStorageDirectory else { return [] }
        var expiredKeys: [String] = []
        var activeRulesForReshield: [OpenCountRuleSnapshot] = []
        let activeKeys = withLock(directory: dir) { () -> Set<String> in
            writeSnapshotLocked(snapshot, in: dir)
            var ledger = readLedgerLocked(in: dir)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            expiredKeys = pruneLedger(&ledger, at: effectiveNow)
            activeRulesForReshield = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }
            if ledger != previousLedger {
                writeLedgerLocked(ledger, in: dir)
            }
            return Set(ledger.activePasses.compactMap { key, expiry in
                expiry > effectiveNow ? key : nil
            })
        }
        if mutateStores && !expiredKeys.isEmpty {
            for key in expiredKeys {
                guard let token = decodeApplicationToken(from: key) else { continue }
                for rule in activeRulesForReshield where rule.covers(tokenKey: key) {
                    reshieldToken(token, inSlot: rule.slot)
                }
            }
        }
        return activeKeys ?? []
    }

    static func readSnapshot(directory: URL? = nil) -> OpenCountSnapshot {
        guard let dir = directory ?? defaultStorageDirectory else { return OpenCountSnapshot() }
        return withLock(directory: dir) { readSnapshotLocked(in: dir) } ?? OpenCountSnapshot()
    }

    static func readLedger(directory: URL? = nil) -> OpenCountLedgerState {
        guard let dir = directory ?? defaultStorageDirectory else { return OpenCountLedgerState() }
        return withLock(directory: dir) { readLedgerLocked(in: dir) } ?? OpenCountLedgerState()
    }

    static func activePassTokenKeys(at now: Date = .now, directory: URL? = nil) -> Set<String> {
        guard let dir = directory ?? defaultStorageDirectory else { return [] }
        return withLock(directory: dir) { () -> Set<String> in
            let ledger = readLedgerLocked(in: dir)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            return Set(ledger.activePasses.compactMap { key, expiry in
                expiry > effectiveNow ? key : nil
            })
        } ?? []
    }

    @discardableResult
    static func consumeOpenPass(
        forTokenKey tokenKey: String,
        categoryKey: String? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        mutateStores: Bool = true
    ) -> OpenCountConsumeResult {
        let fallbackStatus = OpenCountStatus(
            tokenKey: tokenKey,
            isManaged: false,
            isStrictlyBlocked: false,
            usedCount: 0,
            limit: defaultLimit,
            passMinutes: defaultPassMinutes,
            lockModeRaw: "flexible",
            nextResetAt: nil,
            activePassExpiresAt: nil,
            matchingSlots: []
        )
        guard !tokenKey.isEmpty, let dir = directory ?? defaultStorageDirectory else {
            return OpenCountConsumeResult(granted: false, status: fallbackStatus, passExpiresAt: nil)
        }
        var earliestExpiryToSchedule: Date?
        var effectiveNowForSchedule: Date = now
        var slotsToUnshield: [Int] = []
        var expiredKeysToReshield: [String] = []
        var activeRulesForReshield: [OpenCountRuleSnapshot] = []

        let result = withLock(directory: dir) { () -> OpenCountConsumeResult in
            let snapshot = readSnapshotLocked(in: dir)
            var ledger = readLedgerLocked(in: dir)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            expiredKeysToReshield = pruneLedger(&ledger, at: effectiveNow)
            activeRulesForReshield = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }

            let currentStatus = evaluateStatus(
                tokenKey: tokenKey,
                categoryKey: categoryKey,
                snapshot: snapshot,
                ledger: ledger,
                at: effectiveNow,
                calendar: calendar
            )

            guard currentStatus.canOpenNow else {
                if ledger != previousLedger {
                    writeLedgerLocked(ledger, in: dir)
                }
                return OpenCountConsumeResult(granted: false, status: currentStatus, passExpiresAt: nil)
            }

            if let existingExpiry = ledger.activePasses[tokenKey], existingExpiry > effectiveNow {
                if ledger != previousLedger {
                    writeLedgerLocked(ledger, in: dir)
                }
                return OpenCountConsumeResult(granted: false, status: currentStatus, passExpiresAt: existingExpiry)
            }

            var opens = ledger.opensByToken[tokenKey] ?? []
            opens.append(effectiveNow)
            opens.sort()
            ledger.opensByToken[tokenKey] = opens

            let passExpiry = effectiveNow.addingTimeInterval(TimeInterval(currentStatus.passMinutes * 60))
            ledger.activePasses[tokenKey] = passExpiry
            writeLedgerLocked(ledger, in: dir)

            slotsToUnshield = currentStatus.matchingSlots
            earliestExpiryToSchedule = ledger.activePasses.values.min()
            effectiveNowForSchedule = effectiveNow

            let updatedStatus = evaluateStatus(
                tokenKey: tokenKey,
                categoryKey: categoryKey,
                snapshot: snapshot,
                ledger: ledger,
                at: effectiveNow,
                calendar: calendar
            )
            return OpenCountConsumeResult(granted: true, status: updatedStatus, passExpiresAt: passExpiry)
        } ?? OpenCountConsumeResult(granted: false, status: fallbackStatus, passExpiresAt: nil)

        if mutateStores && !expiredKeysToReshield.isEmpty {
            for key in expiredKeysToReshield where !(result.granted && key == tokenKey) {
                guard let token = decodeApplicationToken(from: key) else { continue }
                for rule in activeRulesForReshield where rule.covers(tokenKey: key) {
                    reshieldToken(token, inSlot: rule.slot)
                }
            }
        }
        if result.granted && mutateStores {
            if let token = decodeApplicationToken(from: tokenKey) {
                for slot in slotsToUnshield {
                    unshieldToken(token, inSlot: slot)
                }
            }
            if let earliest = earliestExpiryToSchedule {
                scheduleReapplyIfSupported(until: earliest, from: effectiveNowForSchedule)
            }
        }
        return result
    }

    @discardableResult
    static func reapplyExpiredPasses(
        at now: Date = .now,
        calendar: Calendar = .current,
        coalescingGraceSeconds: TimeInterval = 0,
        directory: URL? = nil,
        mutateStores: Bool = true
    ) -> Set<String> {
        guard let dir = directory ?? defaultStorageDirectory else { return [] }
        var expiredKeys: [String] = []
        var matchingRules: [OpenCountRuleSnapshot] = []
        var earliestRemainingExpiry: Date?
        var effectiveNowForSchedule = now

        _ = withLock(directory: dir) {
            let snapshot = readSnapshotLocked(in: dir)
            var ledger = readLedgerLocked(in: dir)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            expiredKeys = pruneLedger(&ledger, at: effectiveNow, coalescingGraceSeconds: coalescingGraceSeconds)
            if ledger != previousLedger {
                writeLedgerLocked(ledger, in: dir)
            }
            matchingRules = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }
            earliestRemainingExpiry = ledger.activePasses.values.min()
            effectiveNowForSchedule = effectiveNow
        }

        if mutateStores {
            for key in expiredKeys {
                guard let token = decodeApplicationToken(from: key) else { continue }
                for rule in matchingRules where rule.covers(tokenKey: key) {
                    reshieldToken(token, inSlot: rule.slot)
                }
            }
            if let earliest = earliestRemainingExpiry {
                scheduleReapplyIfSupported(until: earliest, from: effectiveNowForSchedule)
            } else {
                stopReapplyIfSupported()
            }
        }
        return Set(expiredKeys)
    }

    static func hasReachedLimit(
        tokenKeys: Set<String>,
        perAppLimits: [String: Int]?,
        defaultLimit: Int,
        at now: Date = .now,
        directory: URL? = nil
    ) -> Bool {
        guard !tokenKeys.isEmpty, let dir = directory ?? defaultStorageDirectory else { return false }
        let clampedDefault = clampLimit(defaultLimit)
        return withLock(directory: dir) { () -> Bool in
            let ledger = readLedgerLocked(in: dir)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let cutoff = effectiveNow.addingTimeInterval(-rollingWindowSeconds)
            for key in tokenKeys {
                let rawLimit = perAppLimits?[key] ?? clampedDefault
                let limit = clampLimit(rawLimit)
                let used = (ledger.opensByToken[key] ?? []).filter { $0 > cutoff }.count
                if used >= limit {
                    return true
                }
            }
            return false
        } ?? false
    }

    static func resetAll(directory: URL? = nil) {
        guard let dir = directory ?? defaultStorageDirectory else { return }
        _ = withLock(directory: dir) {
            try? FileManager.default.removeItem(at: ledgerURL(in: dir))
            try? FileManager.default.removeItem(at: snapshotURL(in: dir))
        }
    }

    private static func unshieldToken(_ token: ApplicationToken, inSlot slot: Int) {
        let store = ManagedSettingsStore(named: ruleSlotStoreName(slot))
        if var apps = store.shield.applications {
            apps.remove(token)
            store.shield.applications = apps.isEmpty ? nil : apps
        }
        if case .specific(let categories, var exceptions) = store.shield.applicationCategories {
            exceptions.insert(token)
            store.shield.applicationCategories = .specific(categories, except: exceptions)
        }
    }

    private static func reshieldToken(_ token: ApplicationToken, inSlot slot: Int) {
        let store = ManagedSettingsStore(named: ruleSlotStoreName(slot))
        var apps = store.shield.applications ?? []
        apps.insert(token)
        store.shield.applications = apps
        if case .specific(let categories, var exceptions) = store.shield.applicationCategories {
            exceptions.remove(token)
            store.shield.applicationCategories = .specific(categories, except: exceptions)
        }
    }

    private static func scheduleReapplyIfSupported(until expiry: Date, from now: Date) {
#if !targetEnvironment(simulator)
        let spec = reapplyScheduleComponents(until: expiry, from: now)
        let schedule = DeviceActivitySchedule(
            intervalStart: spec.intervalStart,
            intervalEnd: spec.intervalEnd,
            repeats: false,
            warningTime: spec.warningTime
        )
        try? DeviceActivityCenter().startMonitoring(.openLimitReapply, during: schedule)
#endif
    }

    private static func stopReapplyIfSupported() {
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.openLimitReapply])
#endif
    }
}
