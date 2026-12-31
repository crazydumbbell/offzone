import Darwin
import DeviceActivity
import Foundation
import ManagedSettings

extension DeviceActivityName {
    static let openLimitReapply = Self("offzone.open-limit-reapply")
    static let openLimitPass = Self("offzone.open-limit-pass")
}

extension DeviceActivityEvent.Name {
    static let openLimitPassPrefix = "offzone.open-pass."

    static func openLimitPassThreshold(id: String) -> Self {
        Self("\(openLimitPassPrefix)\(id)")
    }

    static func isOpenLimitPassEvent(_ name: DeviceActivityEvent.Name) -> Bool {
        name.rawValue.hasPrefix(openLimitPassPrefix)
    }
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
    let coveredTokens: Set<ApplicationToken>
    let coveredCategories: Set<ActivityCategoryToken>

    enum CodingKeys: String, CodingKey {
        case ruleID, slot, lockModeRaw, activeDays, defaultLimit, passMinutes
        case perAppLimits, coveredTokenKeys, coveredCategoryKeys
        case coveredTokens, coveredCategories
    }

    init(
        ruleID: UUID,
        slot: Int,
        lockModeRaw: String,
        activeDays: Int,
        defaultLimit: Int,
        passMinutes: Int,
        perAppLimits: [String: Int],
        coveredTokenKeys: Set<String>,
        coveredCategoryKeys: Set<String>,
        coveredTokens: Set<ApplicationToken> = [],
        coveredCategories: Set<ActivityCategoryToken> = []
    ) {
        self.ruleID = ruleID
        self.slot = slot
        self.lockModeRaw = lockModeRaw
        self.activeDays = activeDays
        self.defaultLimit = defaultLimit
        self.passMinutes = passMinutes
        self.perAppLimits = perAppLimits
        self.coveredTokenKeys = coveredTokenKeys
        self.coveredCategoryKeys = coveredCategoryKeys
        self.coveredTokens = coveredTokens
        self.coveredCategories = coveredCategories
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ruleID = try c.decode(UUID.self, forKey: .ruleID)
        slot = try c.decode(Int.self, forKey: .slot)
        lockModeRaw = try c.decode(String.self, forKey: .lockModeRaw)
        activeDays = try c.decode(Int.self, forKey: .activeDays)
        defaultLimit = try c.decode(Int.self, forKey: .defaultLimit)
        passMinutes = try c.decode(Int.self, forKey: .passMinutes)
        perAppLimits = try c.decodeIfPresent([String: Int].self, forKey: .perAppLimits) ?? [:]
        coveredTokenKeys = try c.decodeIfPresent(Set<String>.self, forKey: .coveredTokenKeys) ?? []
        coveredCategoryKeys = try c.decodeIfPresent(Set<String>.self, forKey: .coveredCategoryKeys) ?? []
        coveredTokens = try c.decodeIfPresent(Set<ApplicationToken>.self, forKey: .coveredTokens) ?? []
        coveredCategories = try c.decodeIfPresent(Set<ActivityCategoryToken>.self, forKey: .coveredCategories) ?? []
    }

    var lockPrecedenceRank: Int {
        switch lockModeRaw {
        case "deepLock": 2
        case "cooldown": 1
        default: 0
        }
    }

    func limit(for tokenKey: String, token: ApplicationToken? = nil) -> Int {
        if let explicit = perAppLimits[tokenKey] {
            return min(max(explicit, OpenCountLedger.minLimit), OpenCountLedger.maxLimit)
        }
        if let token {
            for (candidateKey, value) in perAppLimits {
                if let decoded = OpenCountLedger.decodeApplicationToken(from: candidateKey), decoded == token {
                    return min(max(value, OpenCountLedger.minLimit), OpenCountLedger.maxLimit)
                }
            }
        }
        return min(max(defaultLimit, OpenCountLedger.minLimit), OpenCountLedger.maxLimit)
    }

    func isActive(at date: Date, calendar: Calendar = .current) -> Bool {
        let weekday = calendar.component(.weekday, from: date)
        let bit = 1 << ((weekday + 5) % 7)
        return activeDays & bit != 0
    }

    func coversCategory(categoryToken: ActivityCategoryToken? = nil, categoryKey: String? = nil) -> Bool {
        if let categoryToken, coveredCategories.contains(categoryToken) {
            return true
        }
        guard let categoryKey, !categoryKey.isEmpty else { return false }
        if coveredCategoryKeys.contains(categoryKey) {
            return true
        }
        if let decoded = OpenCountLedger.decodeCategoryToken(from: categoryKey), coveredCategories.contains(decoded) {
            return true
        }
        return false
    }

    func covers(tokenKey: String) -> Bool {
        covers(token: nil, tokenKey: tokenKey, categoryToken: nil, categoryKey: nil, observedCategoryKey: nil, observedTokenKeys: [])
    }

    func covers(
        token: ApplicationToken? = nil,
        tokenKey: String,
        categoryToken: ActivityCategoryToken? = nil,
        categoryKey: String? = nil,
        observedCategoryKey: String? = nil,
        observedTokenKeys: Set<String> = []
    ) -> Bool {
        if let token, coveredTokens.contains(token) {
            return true
        }
        if !tokenKey.isEmpty && (coveredTokenKeys.contains(tokenKey) || observedTokenKeys.contains(tokenKey)) {
            return true
        }
        if let token {
            for candidateKey in coveredTokenKeys {
                if let decoded = OpenCountLedger.decodeApplicationToken(from: candidateKey), decoded == token {
                    return true
                }
            }
        }
        if coversCategory(categoryToken: categoryToken, categoryKey: categoryKey) {
            return true
        }
        if let observedCategoryKey, coversCategory(categoryToken: nil, categoryKey: observedCategoryKey) {
            return true
        }
        return false
    }
}

struct OpenCountSnapshot: Codable, Equatable {
    var schemaVersion: Int = 1
    var revision: Int = 0
    var updatedAt: Date? = nil
    var strictlyBlockedTokenKeys: Set<String> = []
    var strictlyBlockedCategoryKeys: Set<String> = []
    var strictlyBlockedTokens: Set<ApplicationToken> = []
    var strictlyBlockedCategories: Set<ActivityCategoryToken> = []
    var rules: [OpenCountRuleSnapshot] = []

    enum CodingKeys: String, CodingKey {
        case schemaVersion, revision, updatedAt
        case strictlyBlockedTokenKeys, strictlyBlockedCategoryKeys
        case strictlyBlockedTokens, strictlyBlockedCategories, rules
    }

    init(
        schemaVersion: Int = 1,
        revision: Int = 0,
        updatedAt: Date? = nil,
        strictlyBlockedTokenKeys: Set<String> = [],
        strictlyBlockedCategoryKeys: Set<String> = [],
        strictlyBlockedTokens: Set<ApplicationToken> = [],
        strictlyBlockedCategories: Set<ActivityCategoryToken> = [],
        rules: [OpenCountRuleSnapshot] = []
    ) {
        self.schemaVersion = schemaVersion
        self.revision = revision
        self.updatedAt = updatedAt
        self.strictlyBlockedTokenKeys = strictlyBlockedTokenKeys
        self.strictlyBlockedCategoryKeys = strictlyBlockedCategoryKeys
        self.strictlyBlockedTokens = strictlyBlockedTokens
        self.strictlyBlockedCategories = strictlyBlockedCategories
        self.rules = rules
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        schemaVersion = try c.decodeIfPresent(Int.self, forKey: .schemaVersion) ?? 1
        revision = try c.decodeIfPresent(Int.self, forKey: .revision) ?? 0
        updatedAt = try c.decodeIfPresent(Date.self, forKey: .updatedAt)
        strictlyBlockedTokenKeys = try c.decodeIfPresent(Set<String>.self, forKey: .strictlyBlockedTokenKeys) ?? []
        strictlyBlockedCategoryKeys = try c.decodeIfPresent(Set<String>.self, forKey: .strictlyBlockedCategoryKeys) ?? []
        strictlyBlockedTokens = try c.decodeIfPresent(Set<ApplicationToken>.self, forKey: .strictlyBlockedTokens) ?? []
        strictlyBlockedCategories = try c.decodeIfPresent(Set<ActivityCategoryToken>.self, forKey: .strictlyBlockedCategories) ?? []
        rules = try c.decodeIfPresent([OpenCountRuleSnapshot].self, forKey: .rules) ?? []
    }
}

struct OpenCountLedgerState: Codable, Equatable {
    var schemaVersion: Int = 1
    var revision: Int = 0
    var updatedAt: Date? = nil
    var maxObservedAt: Date? = nil
    var opensByToken: [String: [Date]] = [:]
    var activePasses: [String: Date] = [:]
    var observedCategoryByTokenKey: [String: String] = [:]
    var observedTokensByRuleID: [String: Set<String>] = [:]
    var passEventTokenKeys: [String: String] = [:]
    var lastConfiguredTokenByCategoryKey: [String: String] = [:]
    var lastConfiguredAtByCategoryKey: [String: Date] = [:]

    enum CodingKeys: String, CodingKey {
        case schemaVersion, revision, updatedAt, maxObservedAt, opensByToken, activePasses
        case observedCategoryByTokenKey, observedTokensByRuleID, passEventTokenKeys
        case lastConfiguredTokenByCategoryKey, lastConfiguredAtByCategoryKey
    }

    init(
        schemaVersion: Int = 1,
        revision: Int = 0,
        updatedAt: Date? = nil,
        maxObservedAt: Date? = nil,
        opensByToken: [String: [Date]] = [:],
        activePasses: [String: Date] = [:],
        observedCategoryByTokenKey: [String: String] = [:],
        observedTokensByRuleID: [String: Set<String>] = [:],
        passEventTokenKeys: [String: String] = [:],
        lastConfiguredTokenByCategoryKey: [String: String] = [:],
        lastConfiguredAtByCategoryKey: [String: Date] = [:]
    ) {
        self.schemaVersion = schemaVersion
        self.revision = revision
        self.updatedAt = updatedAt
        self.maxObservedAt = maxObservedAt
        self.opensByToken = opensByToken
        self.activePasses = activePasses
        self.observedCategoryByTokenKey = observedCategoryByTokenKey
        self.observedTokensByRuleID = observedTokensByRuleID
        self.passEventTokenKeys = passEventTokenKeys
        self.lastConfiguredTokenByCategoryKey = lastConfiguredTokenByCategoryKey
        self.lastConfiguredAtByCategoryKey = lastConfiguredAtByCategoryKey
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        schemaVersion = try c.decodeIfPresent(Int.self, forKey: .schemaVersion) ?? 1
        revision = try c.decodeIfPresent(Int.self, forKey: .revision) ?? 0
        updatedAt = try c.decodeIfPresent(Date.self, forKey: .updatedAt)
        maxObservedAt = try c.decodeIfPresent(Date.self, forKey: .maxObservedAt)
        opensByToken = try c.decodeIfPresent([String: [Date]].self, forKey: .opensByToken) ?? [:]
        activePasses = try c.decodeIfPresent([String: Date].self, forKey: .activePasses) ?? [:]
        observedCategoryByTokenKey = try c.decodeIfPresent([String: String].self, forKey: .observedCategoryByTokenKey) ?? [:]
        observedTokensByRuleID = try c.decodeIfPresent([String: Set<String>].self, forKey: .observedTokensByRuleID) ?? [:]
        passEventTokenKeys = try c.decodeIfPresent([String: String].self, forKey: .passEventTokenKeys) ?? [:]
        lastConfiguredTokenByCategoryKey = try c.decodeIfPresent([String: String].self, forKey: .lastConfiguredTokenByCategoryKey) ?? [:]
        lastConfiguredAtByCategoryKey = try c.decodeIfPresent([String: Date].self, forKey: .lastConfiguredAtByCategoryKey) ?? [:]
    }
}

struct OpenCountPassMonitorSpec: Equatable {
    let eventName: DeviceActivityEvent.Name
    let tokenKey: String
    let thresholdMinutes: Int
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
    static let categoryConfigurationRecencySeconds: TimeInterval = 600
    static let categoryPassKeyPrefix = "category-pass:"

    private static let ledgerFileName = "open-count-ledger-v1.json"
    private static let snapshotFileName = "open-count-snapshot-v1.json"
    private static let lockFileName = "open-count.lock"
    private static let defaultsSnapshotKey = "offzone.openCount.snapshot.v1"
    private static let defaultsLedgerKey = "offzone.openCount.ledger.v1"

    static func categoryPassKey(forCategoryKey canonicalCategoryKey: String) -> String {
        "\(categoryPassKeyPrefix)\(canonicalCategoryKey)"
    }

    static func categoryKey(fromCategoryPassKey key: String) -> String? {
        guard key.hasPrefix(categoryPassKeyPrefix) else { return nil }
        let raw = String(key.dropFirst(categoryPassKeyPrefix.count))
        return raw.isEmpty ? nil : raw
    }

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
        guard !key.hasPrefix(categoryPassKeyPrefix), let data = Data(base64Encoded: key) else { return nil }
        if let decoded = try? JSONDecoder().decode(ApplicationToken.self, from: data) {
            return decoded
        }
        return try? PropertyListDecoder().decode(ApplicationToken.self, from: data)
    }

    static func decodeCategoryToken(from key: String) -> ActivityCategoryToken? {
        let raw = categoryKey(fromCategoryPassKey: key) ?? key
        guard let data = Data(base64Encoded: raw) else { return nil }
        if let decoded = try? JSONDecoder().decode(ActivityCategoryToken.self, from: data) {
            return decoded
        }
        return try? PropertyListDecoder().decode(ActivityCategoryToken.self, from: data)
    }

    static func clampLimit(_ value: Int) -> Int {
        min(max(value, minLimit), maxLimit)
    }

    static func clampPassMinutes(_ value: Int) -> Int {
        min(max(value, minPassMinutes), maxPassMinutes)
    }

    static func fullDayLocalSchedule() -> DeviceActivitySchedule {
        DeviceActivitySchedule(
            intervalStart: DateComponents(hour: 0, minute: 0),
            intervalEnd: DateComponents(hour: 23, minute: 59),
            repeats: true
        )
    }

    /// Computes a `DeviceActivitySchedule` that respects Apple's 15-minute minimum interval.
    /// For passes shorter than 15 minutes, schedules a 15-minute span with `warningTime` firing at `passMinutes`.
    static func reapplyScheduleComponents(
        passMinutes: Int,
        from now: Date,
        calendar: Calendar = .current
    ) -> OpenCountReapplySchedule {
        let clamped = clampPassMinutes(passMinutes)
        let effectiveEnd = now.addingTimeInterval(TimeInterval(clamped * 60))
        let scheduleStart = now.addingTimeInterval(2)
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        let start = calendar.dateComponents(parts, from: scheduleStart)
        if clamped >= minDeviceActivityMinutes {
            let spanEnd = scheduleStart.addingTimeInterval(TimeInterval(clamped * 60))
            return OpenCountReapplySchedule(
                intervalStart: start,
                intervalEnd: calendar.dateComponents(parts, from: spanEnd),
                warningTime: nil,
                effectiveEnd: effectiveEnd
            )
        }
        let spanEnd = scheduleStart.addingTimeInterval(TimeInterval(minDeviceActivityMinutes * 60))
        return OpenCountReapplySchedule(
            intervalStart: start,
            intervalEnd: calendar.dateComponents(parts, from: spanEnd),
            warningTime: DateComponents(minute: minDeviceActivityMinutes - clamped),
            effectiveEnd: effectiveEnd
        )
    }

    static func reapplyScheduleComponents(
        until expiry: Date,
        from now: Date,
        calendar: Calendar = .current
    ) -> OpenCountReapplySchedule {
        let remainingMinutes = max(minPassMinutes, Int(ceil(max(1, expiry.timeIntervalSince(now)) / 60)))
        return reapplyScheduleComponents(passMinutes: remainingMinutes, from: now, calendar: calendar)
    }

    static func passThresholdEventSpecs(
        activePasses: [String: Date],
        passEventTokenKeys: [String: String],
        overrideMinutesByKey: [String: Int] = [:],
        at now: Date
    ) -> [OpenCountPassMonitorSpec] {
        var eventByTokenKey: [String: String] = [:]
        for (eventRaw, tokenKey) in passEventTokenKeys where !eventRaw.isEmpty && !tokenKey.isEmpty {
            eventByTokenKey[tokenKey] = eventRaw
        }
        var specs: [OpenCountPassMonitorSpec] = []
        for tokenKey in activePasses.keys.sorted() {
            guard let expiry = activePasses[tokenKey], expiry > now else { continue }
            let thresholdMinutes: Int
            if let explicit = overrideMinutesByKey[tokenKey] {
                thresholdMinutes = max(minPassMinutes, clampPassMinutes(explicit))
            } else {
                thresholdMinutes = max(minPassMinutes, Int(ceil(expiry.timeIntervalSince(now) / 60)))
            }
            let eventRaw = eventByTokenKey[tokenKey]
                ?? DeviceActivityEvent.Name.openLimitPassThreshold(
                    id: UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12).lowercased()
                ).rawValue
            specs.append(OpenCountPassMonitorSpec(
                eventName: DeviceActivityEvent.Name(eventRaw),
                tokenKey: tokenKey,
                thresholdMinutes: thresholdMinutes
            ))
        }
        return specs
    }

    static func formattedDuration(seconds: TimeInterval, hmFormat: String, mFormat: String) -> String {
        let totalMinutes = max(1, Int(ceil(max(0, seconds) / 60)))
        let hours = totalMinutes / 60
        let minutes = totalMinutes % 60
        if hours > 0 {
            return String(format: hmFormat, locale: .current, hours, minutes)
        }
        return String(format: mFormat, locale: .current, minutes)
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

    private static func resolvedUserDefaults(directory: URL?, userDefaults: UserDefaults?) -> UserDefaults? {
        if let userDefaults {
            return userDefaults
        }
        // Only mirror into the shared App Group UserDefaults when using the default production storage.
        // Unit tests supplying an isolated temp directory remain strictly isolated from shared defaults.
        guard directory == nil else { return nil }
        return UserDefaults(suiteName: appGroupIdentifier)
    }

    private static func encodeForDefaults<T: Encodable>(_ value: T) -> Data? {
        let plist = PropertyListEncoder()
        plist.outputFormat = .binary
        if let data = try? plist.encode(value) {
            return data
        }
        return try? JSONEncoder().encode(value)
    }

    private static func decodeFromDefaults<T: Decodable>(_ type: T.Type, data: Data) -> T? {
        if let decoded = try? PropertyListDecoder().decode(type, from: data) {
            return decoded
        }
        return try? JSONDecoder().decode(type, from: data)
    }

    private static func readSnapshotFileUnchecked(in directory: URL?) -> OpenCountSnapshot? {
        guard let directory else { return nil }
        let url = snapshotURL(in: directory)
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode(OpenCountSnapshot.self, from: data),
              decoded.schemaVersion == 1 else {
            return nil
        }
        return decoded
    }

    private static func readSnapshotDefaults(from defaults: UserDefaults?) -> OpenCountSnapshot? {
        guard let defaults,
              let data = defaults.data(forKey: defaultsSnapshotKey),
              let decoded = decodeFromDefaults(OpenCountSnapshot.self, data: data),
              decoded.schemaVersion == 1 else {
            return nil
        }
        return decoded
    }

    private static func selectFresherSnapshot(_ lhs: OpenCountSnapshot?, _ rhs: OpenCountSnapshot?) -> OpenCountSnapshot {
        switch (lhs, rhs) {
        case (nil, nil):
            return OpenCountSnapshot()
        case (let a?, nil):
            return a
        case (nil, let b?):
            return b
        case (let a?, let b?):
            if a.revision != b.revision { return a.revision > b.revision ? a : b }
            let ta = a.updatedAt ?? .distantPast
            let tb = b.updatedAt ?? .distantPast
            if ta != tb { return ta > tb ? a : b }
            return a.rules.count >= b.rules.count ? a : b
        }
    }

    /// Lock-free, write-free snapshot reader safe in read-only extensions (`ShieldConfigurationExtension`).
    private static func readSnapshotLockFree(directory: URL?, userDefaults: UserDefaults?) -> OpenCountSnapshot {
        let dir = directory ?? defaultStorageDirectory
        let defaults = resolvedUserDefaults(directory: directory, userDefaults: userDefaults)
        return selectFresherSnapshot(
            readSnapshotFileUnchecked(in: dir),
            readSnapshotDefaults(from: defaults)
        )
    }

    private static func writeSnapshotToStorage(
        _ snapshot: OpenCountSnapshot,
        directory: URL?,
        userDefaults: UserDefaults?,
        writeFile: Bool
    ) {
        if writeFile, let directory, let data = try? JSONEncoder().encode(snapshot) {
            try? data.write(
                to: snapshotURL(in: directory),
                options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
            )
        }
        if let defaults = userDefaults, let encoded = encodeForDefaults(snapshot) {
            defaults.set(encoded, forKey: defaultsSnapshotKey)
        }
    }

    private static func readLedgerFileUnchecked(in directory: URL?) -> OpenCountLedgerState? {
        guard let directory else { return nil }
        let url = ledgerURL(in: directory)
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode(OpenCountLedgerState.self, from: data),
              decoded.schemaVersion == 1 else {
            return nil
        }
        return decoded
    }

    private static func readLedgerDefaults(from defaults: UserDefaults?) -> OpenCountLedgerState? {
        guard let defaults,
              let data = defaults.data(forKey: defaultsLedgerKey),
              let decoded = decodeFromDefaults(OpenCountLedgerState.self, data: data),
              decoded.schemaVersion == 1 else {
            return nil
        }
        return decoded
    }

    private static func selectFresherLedger(_ lhs: OpenCountLedgerState?, _ rhs: OpenCountLedgerState?) -> OpenCountLedgerState {
        switch (lhs, rhs) {
        case (nil, nil):
            return OpenCountLedgerState()
        case (let a?, nil):
            return a
        case (nil, let b?):
            return b
        case (let a?, let b?):
            if a.revision != b.revision { return a.revision > b.revision ? a : b }
            let ta = a.updatedAt ?? .distantPast
            let tb = b.updatedAt ?? .distantPast
            if ta != tb { return ta > tb ? a : b }
            let ma = a.maxObservedAt ?? .distantPast
            let mb = b.maxObservedAt ?? .distantPast
            if ma != mb { return ma > mb ? a : b }
            let opensA = a.opensByToken.values.reduce(0) { $0 + $1.count }
            let opensB = b.opensByToken.values.reduce(0) { $0 + $1.count }
            return opensA >= opensB ? a : b
        }
    }

    /// Lock-free, write-free ledger reader safe in read-only extensions (`ShieldConfigurationExtension`).
    private static func readLedgerLockFree(directory: URL?, userDefaults: UserDefaults?) -> OpenCountLedgerState {
        let dir = directory ?? defaultStorageDirectory
        let defaults = resolvedUserDefaults(directory: directory, userDefaults: userDefaults)
        return selectFresherLedger(
            readLedgerFileUnchecked(in: dir),
            readLedgerDefaults(from: defaults)
        )
    }

    private static func writeLedgerToStorage(
        _ state: OpenCountLedgerState,
        directory: URL?,
        userDefaults: UserDefaults?,
        writeFile: Bool
    ) {
        if writeFile, let directory, let data = try? JSONEncoder().encode(state) {
            try? data.write(
                to: ledgerURL(in: directory),
                options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
            )
        }
        if let defaults = userDefaults, let encoded = encodeForDefaults(state) {
            defaults.set(encoded, forKey: defaultsLedgerKey)
        }
    }

    /// Executes a storage mutation under `flock` when the container file is writable, and automatically falls back
    /// to App Group `UserDefaults` when an extension sandbox denies file-lock writes.
    private static func mutateStorage<T>(
        directory: URL?,
        userDefaults: UserDefaults?,
        _ body: (_ snapshot: OpenCountSnapshot, _ ledger: OpenCountLedgerState, _ writeFile: Bool, _ dir: URL?, _ defaults: UserDefaults?) throws -> T
    ) rethrows -> T? {
        let dir = directory ?? defaultStorageDirectory
        let defaults = resolvedUserDefaults(directory: directory, userDefaults: userDefaults)
        if let dir, let lockedResult = try withLock(directory: dir, {
            let snapshot = selectFresherSnapshot(readSnapshotFileUnchecked(in: dir), readSnapshotDefaults(from: defaults))
            let ledger = selectFresherLedger(readLedgerFileUnchecked(in: dir), readLedgerDefaults(from: defaults))
            return try body(snapshot, ledger, true, dir, defaults)
        }) {
            return lockedResult
        }
        guard defaults != nil else { return nil }
        let snapshot = selectFresherSnapshot(readSnapshotFileUnchecked(in: dir), readSnapshotDefaults(from: defaults))
        let ledger = selectFresherLedger(readLedgerFileUnchecked(in: dir), readLedgerDefaults(from: defaults))
        return try body(snapshot, ledger, false, dir, defaults)
    }

    private static func matchingTokenKeys(
        for token: ApplicationToken?,
        tokenKey: String,
        in candidateKeys: some Sequence<String>
    ) -> Set<String> {
        var matched: Set<String> = []
        let targetToken = token ?? decodeApplicationToken(from: tokenKey)
        for key in candidateKeys {
            if key == tokenKey {
                matched.insert(key)
            } else if let targetToken,
                      let candidateToken = decodeApplicationToken(from: key),
                      candidateToken == targetToken {
                matched.insert(key)
            }
        }
        return matched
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
        state.passEventTokenKeys = state.passEventTokenKeys.filter { _, tokenKey in
            state.activePasses[tokenKey] != nil
        }
        return expiredPassKeys.sorted()
    }

    private static func allKnownTokenKeys(snapshot: OpenCountSnapshot, ledger: OpenCountLedgerState) -> Set<String> {
        var keys = snapshot.strictlyBlockedTokenKeys
        for rule in snapshot.rules {
            keys.formUnion(rule.coveredTokenKeys)
            keys.formUnion(rule.perAppLimits.keys)
        }
        keys.formUnion(ledger.opensByToken.keys)
        keys.formUnion(ledger.activePasses.keys)
        keys.formUnion(ledger.observedCategoryByTokenKey.keys)
        for observedSet in ledger.observedTokensByRuleID.values {
            keys.formUnion(observedSet)
        }
        return keys
    }

    private static func allKnownCategoryKeys(snapshot: OpenCountSnapshot, ledger: OpenCountLedgerState) -> Set<String> {
        var keys = snapshot.strictlyBlockedCategoryKeys
        for cat in snapshot.strictlyBlockedCategories {
            let key = categoryKey(for: cat)
            if !key.isEmpty { keys.insert(key) }
        }
        for rule in snapshot.rules {
            keys.formUnion(rule.coveredCategoryKeys)
            for cat in rule.coveredCategories {
                let key = categoryKey(for: cat)
                if !key.isEmpty { keys.insert(key) }
            }
        }
        keys.formUnion(ledger.observedCategoryByTokenKey.values)
        keys.formUnion(ledger.lastConfiguredTokenByCategoryKey.keys)
        keys.formUnion(ledger.lastConfiguredAtByCategoryKey.keys)
        return keys
    }

    static func canonicalTokenKey(
        for token: ApplicationToken,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState
    ) -> String {
        let rawKey = tokenKey(for: token)
        let known = allKnownTokenKeys(snapshot: snapshot, ledger: ledger)
        if !rawKey.isEmpty, known.contains(rawKey) {
            return rawKey
        }
        for candidateKey in known {
            if let decoded = decodeApplicationToken(from: candidateKey), decoded == token {
                return candidateKey
            }
        }
        return rawKey
    }

    static func canonicalTokenKey(
        for token: ApplicationToken,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> String {
        let snapshot = readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        return canonicalTokenKey(for: token, snapshot: snapshot, ledger: ledger)
    }

    static func canonicalCategoryKey(
        for categoryToken: ActivityCategoryToken,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> String {
        let snapshot = readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        return canonicalCategoryKey(for: categoryToken, snapshot: snapshot, ledger: ledger)
    }

    static func canonicalCategoryKey(
        for categoryToken: ActivityCategoryToken,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState
    ) -> String {
        let known = allKnownCategoryKeys(snapshot: snapshot, ledger: ledger)
        let sortedKnown = known.sorted()
        let nativeMatch = snapshot.strictlyBlockedCategories.first(where: { $0 == categoryToken })
            ?? snapshot.rules.lazy.flatMap(\.coveredCategories).first(where: { $0 == categoryToken })
        if let nativeMatch {
            let nativeKey = categoryKey(for: nativeMatch)
            if !nativeKey.isEmpty, known.contains(nativeKey) {
                return nativeKey
            }
            for candidateKey in sortedKnown {
                if let decoded = decodeCategoryToken(from: candidateKey), decoded == nativeMatch {
                    return candidateKey
                }
            }
            if !nativeKey.isEmpty {
                return nativeKey
            }
        }
        for candidateKey in sortedKnown {
            if let decoded = decodeCategoryToken(from: candidateKey), decoded == categoryToken {
                return candidateKey
            }
        }
        let rawKey = categoryKey(for: categoryToken)
        if !rawKey.isEmpty, known.contains(rawKey) {
            return rawKey
        }
        return rawKey
    }

    static func canonicalCategoryKey(
        forCategoryKey rawKey: String,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState
    ) -> String {
        guard !rawKey.isEmpty else { return "" }
        if let decoded = decodeCategoryToken(from: rawKey) {
            return canonicalCategoryKey(for: decoded, snapshot: snapshot, ledger: ledger)
        }
        return rawKey
    }

    private static func categoryKeysMatch(
        _ lhsKey: String,
        categoryToken: ActivityCategoryToken?,
        canonicalCategoryKey rhsKey: String
    ) -> Bool {
        if lhsKey == rhsKey { return true }
        if let categoryToken, let lhsToken = decodeCategoryToken(from: lhsKey), lhsToken == categoryToken {
            return true
        }
        if let rhsToken = decodeCategoryToken(from: rhsKey),
           let lhsToken = decodeCategoryToken(from: lhsKey),
           lhsToken == rhsToken {
            return true
        }
        return false
    }

    private static func resolveTokenKeyForCategory(
        categoryToken: ActivityCategoryToken?,
        canonicalCategoryKey: String,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState,
        at effectiveNow: Date
    ) -> String? {
        guard !canonicalCategoryKey.isEmpty else { return nil }
        let observedInCategory = ledger.observedCategoryByTokenKey.compactMap { tokKey, obsCatKey -> String? in
            categoryKeysMatch(obsCatKey, categoryToken: categoryToken, canonicalCategoryKey: canonicalCategoryKey)
                ? tokKey
                : nil
        }

        var matchedLast: (tokenKey: String, at: Date?)?
        if let tokenKey = ledger.lastConfiguredTokenByCategoryKey[canonicalCategoryKey], !tokenKey.isEmpty {
            matchedLast = (tokenKey, ledger.lastConfiguredAtByCategoryKey[canonicalCategoryKey])
        } else {
            let candidates = ledger.lastConfiguredTokenByCategoryKey.compactMap { key, tokenKey -> (tokenKey: String, at: Date?)? in
                guard !tokenKey.isEmpty,
                      categoryKeysMatch(key, categoryToken: categoryToken, canonicalCategoryKey: canonicalCategoryKey) else {
                    return nil
                }
                return (tokenKey, ledger.lastConfiguredAtByCategoryKey[key])
            }
            matchedLast = candidates.max { ($0.at ?? .distantPast) < ($1.at ?? .distantPast) }
        }

        if let last = matchedLast {
            if let lastAt = last.at,
               abs(effectiveNow.timeIntervalSince(lastAt)) <= categoryConfigurationRecencySeconds {
                return last.tokenKey
            }
            if observedInCategory.count == 1 && observedInCategory.contains(last.tokenKey) {
                return last.tokenKey
            }
        }

        if observedInCategory.count == 1 {
            return observedInCategory[0]
        }
        return nil
    }

    private static func resolveApplicationToken(
        forKey key: String,
        in snapshot: OpenCountSnapshot,
        preferredToken: ApplicationToken? = nil
    ) -> ApplicationToken? {
        if let preferredToken {
            return preferredToken
        }
        let decodedFromKey = decodeApplicationToken(from: key)
        for rule in snapshot.rules {
            if let matched = rule.coveredTokens.first(where: { token in
                if let decodedFromKey, token == decodedFromKey { return true }
                return tokenKey(for: token) == key
            }) {
                return matched
            }
        }
        if let matched = snapshot.strictlyBlockedTokens.first(where: { token in
            if let decodedFromKey, token == decodedFromKey { return true }
            return tokenKey(for: token) == key
        }) {
            return matched
        }
        return decodedFromKey
    }

    @discardableResult
    private static func recordObservationIfNeeded(
        token: ApplicationToken?,
        tokenKey: String,
        categoryToken: ActivityCategoryToken?,
        categoryKey: String?,
        observedAt: Date? = nil,
        snapshot: OpenCountSnapshot,
        ledger: inout OpenCountLedgerState
    ) -> Bool {
        guard !tokenKey.isEmpty else { return false }
        var changed = false
        var canonicalCatKey: String?
        if let categoryKey, !categoryKey.isEmpty {
            let resolvedCatKey = categoryToken.map {
                canonicalCategoryKey(for: $0, snapshot: snapshot, ledger: ledger)
            } ?? canonicalCategoryKey(forCategoryKey: categoryKey, snapshot: snapshot, ledger: ledger)
            canonicalCatKey = resolvedCatKey
            let categoryMatchesAnyRule = snapshot.rules.contains {
                $0.coversCategory(categoryToken: categoryToken, categoryKey: resolvedCatKey)
            }
            let effectiveCatToken = categoryToken ?? decodeCategoryToken(from: resolvedCatKey)
            let categoryStrictlyBlocked = (effectiveCatToken.map { snapshot.strictlyBlockedCategories.contains($0) } == true)
                || snapshot.strictlyBlockedCategoryKeys.contains {
                    categoryKeysMatch($0, categoryToken: effectiveCatToken, canonicalCategoryKey: resolvedCatKey)
                }
            if categoryMatchesAnyRule || categoryStrictlyBlocked {
                if ledger.observedCategoryByTokenKey[tokenKey] != resolvedCatKey {
                    ledger.observedCategoryByTokenKey[tokenKey] = resolvedCatKey
                    changed = true
                }
                if let observedAt {
                    if ledger.lastConfiguredTokenByCategoryKey[resolvedCatKey] != tokenKey {
                        ledger.lastConfiguredTokenByCategoryKey[resolvedCatKey] = tokenKey
                        ledger.lastConfiguredAtByCategoryKey[resolvedCatKey] = observedAt
                        changed = true
                    } else if ledger.lastConfiguredAtByCategoryKey[resolvedCatKey].map({ observedAt > $0 }) ?? true {
                        ledger.lastConfiguredAtByCategoryKey[resolvedCatKey] = observedAt
                        changed = true
                    }
                }
            }
        }
        for rule in snapshot.rules {
            let ruleKey = rule.ruleID.uuidString
            let observed = ledger.observedTokensByRuleID[ruleKey] ?? []
            if rule.covers(
                token: token,
                tokenKey: tokenKey,
                categoryToken: categoryToken,
                categoryKey: canonicalCatKey ?? categoryKey,
                observedCategoryKey: ledger.observedCategoryByTokenKey[tokenKey],
                observedTokenKeys: observed
            ) {
                var updated = observed
                if updated.insert(tokenKey).inserted {
                    ledger.observedTokensByRuleID[ruleKey] = updated
                    changed = true
                }
            }
        }
        return changed
    }

    private static func evaluateStatus(
        token: ApplicationToken?,
        tokenKey: String,
        categoryToken: ActivityCategoryToken?,
        categoryKey: String?,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState,
        at effectiveNow: Date,
        calendar: Calendar
    ) -> OpenCountStatus {
        let observedCategoryKey = ledger.observedCategoryByTokenKey[tokenKey]
        let effectiveCategoryKey = categoryKey ?? observedCategoryKey
        let effectiveCategoryToken = categoryToken ?? effectiveCategoryKey.flatMap(decodeCategoryToken(from:))

        let strictlyBlockedByToken = snapshot.strictlyBlockedTokenKeys.contains(tokenKey)
            || (token.map { snapshot.strictlyBlockedTokens.contains($0) } == true)
        let strictlyBlockedByCategory = (effectiveCategoryKey.map { catKey in
            snapshot.strictlyBlockedCategoryKeys.contains {
                categoryKeysMatch($0, categoryToken: effectiveCategoryToken, canonicalCategoryKey: catKey)
            }
        } == true) || (effectiveCategoryToken.map { snapshot.strictlyBlockedCategories.contains($0) } == true)
        let strictlyBlocked = strictlyBlockedByToken || strictlyBlockedByCategory

        let matchingRules = snapshot.rules.filter { rule in
            rule.isActive(at: effectiveNow, calendar: calendar)
                && rule.covers(
                    token: token,
                    tokenKey: tokenKey,
                    categoryToken: effectiveCategoryToken,
                    categoryKey: effectiveCategoryKey,
                    observedCategoryKey: observedCategoryKey,
                    observedTokenKeys: ledger.observedTokensByRuleID[rule.ruleID.uuidString] ?? []
                )
        }

        let cutoff = effectiveNow.addingTimeInterval(-rollingWindowSeconds)
        var matchedOpenKeys = matchingTokenKeys(for: token, tokenKey: tokenKey, in: ledger.opensByToken.keys)
        var matchedPassKeys = matchingTokenKeys(for: token, tokenKey: tokenKey, in: ledger.activePasses.keys)
        if matchedOpenKeys.isEmpty, let catKey = effectiveCategoryKey, !catKey.isEmpty {
            let catPass = categoryPassKey(forCategoryKey: catKey)
            if ledger.opensByToken[catPass] != nil {
                matchedOpenKeys.insert(catPass)
            }
            if ledger.activePasses[catPass] != nil {
                matchedPassKeys.insert(catPass)
            }
        }
        var openDates: [Date] = []
        for key in matchedOpenKeys {
            if let timestamps = ledger.opensByToken[key] {
                openDates.append(contentsOf: timestamps.filter { $0 > cutoff })
            }
        }
        let activeOpens = openDates.sorted()
        let activePassExpiresAt = matchedPassKeys
            .compactMap { ledger.activePasses[$0] }
            .filter { $0 > effectiveNow }
            .max()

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

        let strictestLimit = matchingRules.map { $0.limit(for: tokenKey, token: token) }.min() ?? defaultLimit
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
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        allowWrite: Bool = true
    ) -> OpenCountStatus {
        statusImpl(
            token: token,
            rawTokenKey: nil,
            categoryToken: categoryToken,
            rawCategoryKey: nil,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults,
            allowWrite: allowWrite
        )
    }

    @discardableResult
    static func consumeOpenPass(
        for token: ApplicationToken,
        categoryToken: ActivityCategoryToken? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> OpenCountConsumeResult {
        consumeOpenPassImpl(
            token: token,
            rawTokenKey: nil,
            categoryToken: categoryToken,
            rawCategoryKey: nil,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults,
            mutateStores: mutateStores
        )
    }

    private static func evaluateCategoryStatusWithoutToken(
        categoryToken: ActivityCategoryToken?,
        categoryKey: String,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState,
        at effectiveNow: Date,
        calendar: Calendar
    ) -> OpenCountStatus {
        let effectiveCategoryToken = categoryToken ?? decodeCategoryToken(from: categoryKey)
        let catPass = categoryPassKey(forCategoryKey: categoryKey)
        let cutoff = effectiveNow.addingTimeInterval(-rollingWindowSeconds)
        let activeOpens = (ledger.opensByToken[catPass] ?? []).filter { $0 > cutoff }.sorted()
        let activePassExpiresAt = ledger.activePasses[catPass].flatMap { $0 > effectiveNow ? $0 : nil }
        let strictlyBlocked = snapshot.strictlyBlockedCategoryKeys.contains {
            categoryKeysMatch($0, categoryToken: effectiveCategoryToken, canonicalCategoryKey: categoryKey)
        } || (effectiveCategoryToken.map { snapshot.strictlyBlockedCategories.contains($0) } == true)
        let matchingRules = snapshot.rules.filter { rule in
            rule.isActive(at: effectiveNow, calendar: calendar)
                && rule.coversCategory(categoryToken: effectiveCategoryToken, categoryKey: categoryKey)
        }
        guard !matchingRules.isEmpty else {
            return OpenCountStatus(
                tokenKey: catPass,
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
        let strictestLimit = matchingRules.map { clampLimit($0.defaultLimit) }.min() ?? defaultLimit
        let strictestPassMinutes = matchingRules.map { clampPassMinutes($0.passMinutes) }.min() ?? defaultPassMinutes
        let strictestLockMode = matchingRules.max(by: { $0.lockPrecedenceRank < $1.lockPrecedenceRank })?.lockModeRaw ?? "flexible"
        let slots = matchingRules.map(\.slot).sorted()
        return OpenCountStatus(
            tokenKey: catPass,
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

    // MARK: - Public ActivityCategoryToken API

    static func status(
        for category: ActivityCategoryToken,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> OpenCountStatus {
        statusForCategoryImpl(
            categoryToken: category,
            rawCategoryKey: nil,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults
        )
    }

    @discardableResult
    static func consumeOpenPass(
        for category: ActivityCategoryToken,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> OpenCountConsumeResult {
        consumeOpenPassImpl(
            token: nil,
            rawTokenKey: nil,
            categoryToken: category,
            rawCategoryKey: nil,
            resolveTargetFromCategory: true,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults,
            mutateStores: mutateStores
        )
    }

    // MARK: - Category-key API (directly unit-testable without opaque tokens)

    static func status(
        forCategoryKey categoryKey: String,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> OpenCountStatus {
        statusForCategoryImpl(
            categoryToken: nil,
            rawCategoryKey: categoryKey,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults
        )
    }

    @discardableResult
    static func consumeOpenPass(
        forCategoryKey categoryKey: String,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> OpenCountConsumeResult {
        consumeOpenPassImpl(
            token: nil,
            rawTokenKey: nil,
            categoryToken: nil,
            rawCategoryKey: categoryKey,
            resolveTargetFromCategory: true,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults,
            mutateStores: mutateStores
        )
    }

    // MARK: - Token-key API (directly unit-testable without opaque tokens)

    static func status(
        forTokenKey tokenKey: String,
        categoryKey: String? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        allowWrite: Bool = true
    ) -> OpenCountStatus {
        statusImpl(
            token: nil,
            rawTokenKey: tokenKey,
            categoryToken: nil,
            rawCategoryKey: categoryKey,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults,
            allowWrite: allowWrite
        )
    }

    @discardableResult
    static func consumeOpenPass(
        forTokenKey tokenKey: String,
        categoryKey: String? = nil,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> OpenCountConsumeResult {
        consumeOpenPassImpl(
            token: nil,
            rawTokenKey: tokenKey,
            categoryToken: nil,
            rawCategoryKey: categoryKey,
            at: now,
            calendar: calendar,
            directory: directory,
            userDefaults: userDefaults,
            mutateStores: mutateStores
        )
    }

    private static func statusForCategoryImpl(
        categoryToken: ActivityCategoryToken?,
        rawCategoryKey: String?,
        at now: Date,
        calendar: Calendar,
        directory: URL?,
        userDefaults: UserDefaults?
    ) -> OpenCountStatus {
        let fallbackCatKey = rawCategoryKey ?? categoryToken.map(categoryKey(for:)) ?? ""
        let defaultStatus = OpenCountStatus(
            tokenKey: "",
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
        guard !fallbackCatKey.isEmpty else {
            return defaultStatus
        }
        let snapshot = readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
        let canonicalCatKey = categoryToken.map {
            canonicalCategoryKey(for: $0, snapshot: snapshot, ledger: ledger)
        } ?? canonicalCategoryKey(forCategoryKey: fallbackCatKey, snapshot: snapshot, ledger: ledger)

        if let targetTokenKey = resolveTokenKeyForCategory(
            categoryToken: categoryToken,
            canonicalCategoryKey: canonicalCatKey,
            snapshot: snapshot,
            ledger: ledger,
            at: effectiveNow
        ) {
            let targetToken = resolveApplicationToken(forKey: targetTokenKey, in: snapshot)
            return evaluateStatus(
                token: targetToken,
                tokenKey: targetTokenKey,
                categoryToken: categoryToken,
                categoryKey: canonicalCatKey,
                snapshot: snapshot,
                ledger: ledger,
                at: effectiveNow,
                calendar: calendar
            )
        }

        return evaluateCategoryStatusWithoutToken(
            categoryToken: categoryToken,
            categoryKey: canonicalCatKey,
            snapshot: snapshot,
            ledger: ledger,
            at: effectiveNow,
            calendar: calendar
        )
    }

    private static func statusImpl(
        token: ApplicationToken?,
        rawTokenKey: String?,
        categoryToken: ActivityCategoryToken?,
        rawCategoryKey: String?,
        at now: Date,
        calendar: Calendar,
        directory: URL?,
        userDefaults: UserDefaults?,
        allowWrite: Bool
    ) -> OpenCountStatus {
        let fallbackKey = rawTokenKey ?? token.map(tokenKey(for:)) ?? ""
        if let catKey = categoryKey(fromCategoryPassKey: fallbackKey) {
            let snapshot = readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
            let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let canonicalCatKey = canonicalCategoryKey(forCategoryKey: catKey, snapshot: snapshot, ledger: ledger)
            return evaluateCategoryStatusWithoutToken(
                categoryToken: decodeCategoryToken(from: canonicalCatKey),
                categoryKey: canonicalCatKey,
                snapshot: snapshot,
                ledger: ledger,
                at: effectiveNow,
                calendar: calendar
            )
        }

        // Always read lock-free so read-only sandboxes (ShieldConfigurationExtension) never fail with EPERM.
        let snapshot = readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
        var ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
        let resolvedKey = token.map { canonicalTokenKey(for: $0, snapshot: snapshot, ledger: ledger) } ?? (rawTokenKey ?? "")
        let resolvedCategoryKey = categoryToken.map {
            canonicalCategoryKey(for: $0, snapshot: snapshot, ledger: ledger)
        } ?? rawCategoryKey.map {
            canonicalCategoryKey(forCategoryKey: $0, snapshot: snapshot, ledger: ledger)
        }

        if allowWrite {
            var probeLedger = ledger
            if recordObservationIfNeeded(
                token: token,
                tokenKey: resolvedKey,
                categoryToken: categoryToken,
                categoryKey: resolvedCategoryKey,
                observedAt: resolvedCategoryKey != nil ? effectiveNow : nil,
                snapshot: snapshot,
                ledger: &probeLedger
            ) {
                if let updated = mutateStorage(directory: directory, userDefaults: userDefaults, { snap, currentLedger, writeFile, dir, defaults -> OpenCountLedgerState in
                    var next = currentLedger
                    let nowObs = next.maxObservedAt.map { max(now, $0) } ?? now
                    if recordObservationIfNeeded(
                        token: token,
                        tokenKey: resolvedKey,
                        categoryToken: categoryToken,
                        categoryKey: resolvedCategoryKey,
                        observedAt: resolvedCategoryKey != nil ? nowObs : nil,
                        snapshot: snap,
                        ledger: &next
                    ) {
                        next.revision += 1
                        next.updatedAt = nowObs
                        writeLedgerToStorage(next, directory: dir, userDefaults: defaults, writeFile: writeFile)
                    }
                    return next
                }) {
                    ledger = updated
                }
            }
        }

        return evaluateStatus(
            token: token,
            tokenKey: resolvedKey,
            categoryToken: categoryToken,
            categoryKey: resolvedCategoryKey,
            snapshot: snapshot,
            ledger: ledger,
            at: effectiveNow,
            calendar: calendar
        )
    }

    @discardableResult
    static func syncSnapshot(
        _ snapshot: OpenCountSnapshot,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> Set<String> {
        var expiredKeys: [String] = []
        var activeRulesForReshield: [OpenCountRuleSnapshot] = []
        var snapshotForAction = snapshot
        var ledgerSnapshot = OpenCountLedgerState()
        let activeKeys = mutateStorage(directory: directory, userDefaults: userDefaults) { existingSnapshot, existingLedger, writeFile, dir, defaults -> Set<String> in
            var ledger = existingLedger
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            var nextSnapshot = snapshot
            nextSnapshot.revision = max(existingSnapshot.revision, snapshot.revision) + 1
            nextSnapshot.updatedAt = effectiveNow
            writeSnapshotToStorage(nextSnapshot, directory: dir, userDefaults: defaults, writeFile: writeFile)
            snapshotForAction = nextSnapshot

            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            expiredKeys = pruneLedger(&ledger, at: effectiveNow)
            activeRulesForReshield = nextSnapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }
            if ledger != previousLedger {
                ledger.revision += 1
                ledger.updatedAt = effectiveNow
                writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
            }
            ledgerSnapshot = ledger
            return Set(ledger.activePasses.compactMap { key, expiry in
                expiry > effectiveNow ? key : nil
            })
        }
        if mutateStores {
            if !expiredKeys.isEmpty {
                reshieldTokens(
                    keys: expiredKeys,
                    rules: activeRulesForReshield,
                    snapshot: snapshotForAction,
                    ledger: ledgerSnapshot,
                    at: now
                )
            }
            if snapshotForAction.rules.isEmpty && (activeKeys ?? []).isEmpty {
                stopReapplyIfSupported()
                stopPassThresholdMonitoringIfSupported()
            }
        }
        return activeKeys ?? []
    }

    static func readSnapshot(directory: URL? = nil, userDefaults: UserDefaults? = nil) -> OpenCountSnapshot {
        readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
    }

    static func readLedger(directory: URL? = nil, userDefaults: UserDefaults? = nil) -> OpenCountLedgerState {
        readLedgerLockFree(directory: directory, userDefaults: userDefaults)
    }

    static func activePassTokenKeys(at now: Date = .now, directory: URL? = nil, userDefaults: UserDefaults? = nil) -> Set<String> {
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
        return Set(ledger.activePasses.compactMap { key, expiry in
            expiry > effectiveNow ? key : nil
        })
    }

    static func observedTokenKeys(
        forRuleID ruleID: UUID,
        categoryTokens: Set<ActivityCategoryToken>,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> Set<String> {
        let snapshot = readSnapshotLockFree(directory: directory, userDefaults: userDefaults)
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        var result = ledger.observedTokensByRuleID[ruleID.uuidString] ?? []
        let categoryKeys = Set(categoryTokens.compactMap { cat -> String? in
            let canonical = canonicalCategoryKey(for: cat, snapshot: snapshot, ledger: ledger)
            return canonical.isEmpty ? nil : canonical
        })
        if !categoryTokens.isEmpty || !categoryKeys.isEmpty {
            for (tokKey, obsCatKey) in ledger.observedCategoryByTokenKey {
                if categoryKeys.contains(obsCatKey) {
                    result.insert(tokKey)
                } else if let decoded = decodeCategoryToken(from: obsCatKey), categoryTokens.contains(decoded) {
                    result.insert(tokKey)
                }
            }
            for catKey in categoryKeys {
                let catPass = categoryPassKey(forCategoryKey: catKey)
                if ledger.opensByToken[catPass]?.isEmpty == false || ledger.activePasses[catPass] != nil {
                    result.insert(catPass)
                }
            }
        }
        return result
    }

    static func activePassCategories(
        coveredBy rule: OpenCountRuleSnapshot,
        strictlyBlockedCategories: Set<ActivityCategoryToken>,
        strictlyBlockedCategoryKeys: Set<String>,
        at now: Date = .now,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> Set<ActivityCategoryToken> {
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        return activePassCategories(
            coveredBy: rule,
            strictlyBlockedCategories: strictlyBlockedCategories,
            strictlyBlockedCategoryKeys: strictlyBlockedCategoryKeys,
            ledger: ledger,
            at: now
        )
    }

    private static func activePassCategories(
        coveredBy rule: OpenCountRuleSnapshot,
        strictlyBlockedCategories: Set<ActivityCategoryToken>,
        strictlyBlockedCategoryKeys: Set<String>,
        ledger: OpenCountLedgerState,
        at now: Date
    ) -> Set<ActivityCategoryToken> {
        let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
        var categories: Set<ActivityCategoryToken> = []
        for (key, expiry) in ledger.activePasses where expiry > effectiveNow {
            guard let catKey = categoryKey(fromCategoryPassKey: key) else { continue }
            let decodedCat = decodeCategoryToken(from: catKey)
            let matchedCat = rule.coveredCategories.first(where: { cat in
                if let decodedCat, cat == decodedCat { return true }
                return categoryKey(for: cat) == catKey
            }) ?? decodedCat
            guard let cat = matchedCat else { continue }
            let isStrictlyBlocked = strictlyBlockedCategories.contains(cat)
                || strictlyBlockedCategoryKeys.contains {
                    categoryKeysMatch($0, categoryToken: cat, canonicalCategoryKey: catKey)
                }
            guard !isStrictlyBlocked else { continue }
            if rule.coversCategory(categoryToken: cat, categoryKey: catKey) {
                categories.insert(cat)
            }
        }
        return categories
    }

    static func activePassTokens(
        coveredBy rule: OpenCountRuleSnapshot,
        strictlyBlockedTokens: Set<ApplicationToken>,
        strictlyBlockedTokenKeys: Set<String>,
        strictlyBlockedCategories: Set<ActivityCategoryToken>,
        strictlyBlockedCategoryKeys: Set<String>,
        at now: Date = .now,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> Set<ApplicationToken> {
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        return activePassTokens(
            coveredBy: rule,
            strictlyBlockedTokens: strictlyBlockedTokens,
            strictlyBlockedTokenKeys: strictlyBlockedTokenKeys,
            strictlyBlockedCategories: strictlyBlockedCategories,
            strictlyBlockedCategoryKeys: strictlyBlockedCategoryKeys,
            ledger: ledger,
            at: now
        )
    }

    private static func activePassTokens(
        coveredBy rule: OpenCountRuleSnapshot,
        strictlyBlockedTokens: Set<ApplicationToken>,
        strictlyBlockedTokenKeys: Set<String>,
        strictlyBlockedCategories: Set<ActivityCategoryToken>,
        strictlyBlockedCategoryKeys: Set<String>,
        ledger: OpenCountLedgerState,
        at now: Date
    ) -> Set<ApplicationToken> {
        let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
        var tokens: Set<ApplicationToken> = []
        for (key, expiry) in ledger.activePasses where expiry > effectiveNow {
            guard !key.hasPrefix(categoryPassKeyPrefix) else { continue }
            let decodedFromKey = decodeApplicationToken(from: key)
            let matchedToken = rule.coveredTokens.first(where: { token in
                if let decodedFromKey, token == decodedFromKey { return true }
                return tokenKey(for: token) == key
            }) ?? decodedFromKey
            guard let token = matchedToken else { continue }
            let observedCatKey = ledger.observedCategoryByTokenKey[key]
            let observedCatToken = observedCatKey.flatMap(decodeCategoryToken(from:))
            let isStrictlyBlocked = strictlyBlockedTokenKeys.contains(key)
                || strictlyBlockedTokens.contains(token)
                || (observedCatKey.map { strictlyBlockedCategoryKeys.contains($0) } == true)
                || (observedCatToken.map { strictlyBlockedCategories.contains($0) } == true)
            guard !isStrictlyBlocked else { continue }
            if rule.covers(
                token: token,
                tokenKey: key,
                categoryToken: observedCatToken,
                categoryKey: observedCatKey,
                observedCategoryKey: observedCatKey,
                observedTokenKeys: ledger.observedTokensByRuleID[rule.ruleID.uuidString] ?? []
            ) {
                tokens.insert(token)
            }
        }
        return tokens
    }

    @discardableResult
    private static func consumeOpenPassImpl(
        token: ApplicationToken?,
        rawTokenKey: String?,
        categoryToken: ActivityCategoryToken?,
        rawCategoryKey: String?,
        resolveTargetFromCategory: Bool = false,
        at now: Date,
        calendar: Calendar,
        directory: URL?,
        userDefaults: UserDefaults?,
        mutateStores: Bool
    ) -> OpenCountConsumeResult {
        let fallbackKey = rawTokenKey ?? token.map(tokenKey(for:)) ?? ""
        let fallbackCatKey = rawCategoryKey ?? categoryToken.map(categoryKey(for:)) ?? ""
        let fallbackStatus = OpenCountStatus(
            tokenKey: fallbackKey,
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
        let hasTargetInput = resolveTargetFromCategory ? !fallbackCatKey.isEmpty : !fallbackKey.isEmpty
        guard hasTargetInput else {
            return OpenCountConsumeResult(granted: false, status: fallbackStatus, passExpiresAt: nil)
        }
        var earliestExpiryToSchedule: Date?
        var effectiveNowForSchedule: Date = now
        var slotsToUnshield: [Int] = []
        var expiredKeysToReshield: [String] = []
        var activeRulesForReshield: [OpenCountRuleSnapshot] = []
        var resolvedKeyForAction = fallbackKey
        var resolvedTokenForAction = token
        var resolvedCategoryForAction = categoryToken
        var snapshotForAction = OpenCountSnapshot()
        var ledgerForAction = OpenCountLedgerState()
        var passMonitorSpecs: [OpenCountPassMonitorSpec] = []

        let result = mutateStorage(directory: directory, userDefaults: userDefaults) { snapshot, existingLedger, writeFile, dir, defaults -> OpenCountConsumeResult in
            snapshotForAction = snapshot
            var ledger = existingLedger
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            let resolvedCatKey = categoryToken.map {
                canonicalCategoryKey(for: $0, snapshot: snapshot, ledger: ledger)
            } ?? rawCategoryKey.map {
                canonicalCategoryKey(forCategoryKey: $0, snapshot: snapshot, ledger: ledger)
            }

            expiredKeysToReshield = pruneLedger(&ledger, at: effectiveNow)
            activeRulesForReshield = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }

            let resolvedKey: String
            let resolvedToken: ApplicationToken?
            var usingCategoryPassFallback = false
            if resolveTargetFromCategory {
                guard let resolvedCatKey else {
                    if ledger != previousLedger {
                        ledger.revision += 1
                        ledger.updatedAt = effectiveNow
                        writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
                    }
                    ledgerForAction = ledger
                    return OpenCountConsumeResult(granted: false, status: fallbackStatus, passExpiresAt: nil)
                }
                if let targetKey = resolveTokenKeyForCategory(
                    categoryToken: categoryToken,
                    canonicalCategoryKey: resolvedCatKey,
                    snapshot: snapshot,
                    ledger: ledger,
                    at: effectiveNow
                ) {
                    resolvedKey = targetKey
                    resolvedToken = resolveApplicationToken(forKey: targetKey, in: snapshot)
                } else {
                    // When ShieldConfigurationExtension is read-only, no app token in this category could be recorded.
                    // Allow category-level open counting ONLY when zero individual apps have been observed in this category
                    // (preserving stale multi-app ambiguity rejection when observations do exist).
                    let observedInCategory = ledger.observedCategoryByTokenKey.filter { _, obsCatKey in
                        categoryKeysMatch(obsCatKey, categoryToken: categoryToken, canonicalCategoryKey: resolvedCatKey)
                    }
                    if observedInCategory.isEmpty {
                        resolvedKey = categoryPassKey(forCategoryKey: resolvedCatKey)
                        resolvedToken = nil
                        usingCategoryPassFallback = true
                        resolvedCategoryForAction = categoryToken ?? decodeCategoryToken(from: resolvedCatKey)
                    } else {
                        if ledger != previousLedger {
                            ledger.revision += 1
                            ledger.updatedAt = effectiveNow
                            writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
                        }
                        ledgerForAction = ledger
                        let unresolvedStatus = evaluateCategoryStatusWithoutToken(
                            categoryToken: categoryToken,
                            categoryKey: resolvedCatKey,
                            snapshot: snapshot,
                            ledger: ledger,
                            at: effectiveNow,
                            calendar: calendar
                        )
                        return OpenCountConsumeResult(granted: false, status: unresolvedStatus, passExpiresAt: nil)
                    }
                }
            } else {
                resolvedKey = token.map { canonicalTokenKey(for: $0, snapshot: snapshot, ledger: ledger) } ?? (rawTokenKey ?? "")
                resolvedToken = token
                _ = recordObservationIfNeeded(
                    token: resolvedToken,
                    tokenKey: resolvedKey,
                    categoryToken: categoryToken,
                    categoryKey: resolvedCatKey,
                    observedAt: resolvedCatKey != nil ? effectiveNow : nil,
                    snapshot: snapshot,
                    ledger: &ledger
                )
            }

            resolvedKeyForAction = resolvedKey
            resolvedTokenForAction = resolvedToken

            let currentStatus: OpenCountStatus
            if usingCategoryPassFallback, let resolvedCatKey {
                currentStatus = evaluateCategoryStatusWithoutToken(
                    categoryToken: categoryToken,
                    categoryKey: resolvedCatKey,
                    snapshot: snapshot,
                    ledger: ledger,
                    at: effectiveNow,
                    calendar: calendar
                )
            } else {
                currentStatus = evaluateStatus(
                    token: resolvedToken,
                    tokenKey: resolvedKey,
                    categoryToken: categoryToken,
                    categoryKey: resolvedCatKey,
                    snapshot: snapshot,
                    ledger: ledger,
                    at: effectiveNow,
                    calendar: calendar
                )
            }

            guard currentStatus.canOpenNow else {
                if ledger != previousLedger {
                    ledger.revision += 1
                    ledger.updatedAt = effectiveNow
                    writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
                }
                ledgerForAction = ledger
                return OpenCountConsumeResult(granted: false, status: currentStatus, passExpiresAt: nil)
            }

            let existingPassKeys = matchingTokenKeys(for: resolvedToken, tokenKey: resolvedKey, in: ledger.activePasses.keys)
            if let existingExpiry = existingPassKeys.compactMap({ ledger.activePasses[$0] }).filter({ $0 > effectiveNow }).max() {
                if ledger != previousLedger {
                    ledger.revision += 1
                    ledger.updatedAt = effectiveNow
                    writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
                }
                ledgerForAction = ledger
                slotsToUnshield = currentStatus.matchingSlots
                effectiveNowForSchedule = effectiveNow
                return OpenCountConsumeResult(granted: false, status: currentStatus, passExpiresAt: existingExpiry)
            }

            var opens = ledger.opensByToken[resolvedKey] ?? []
            opens.append(effectiveNow)
            opens.sort()
            ledger.opensByToken[resolvedKey] = opens

            let passExpiry = effectiveNow.addingTimeInterval(TimeInterval(currentStatus.passMinutes * 60))
            ledger.activePasses[resolvedKey] = passExpiry

            ledger.passEventTokenKeys = ledger.passEventTokenKeys.filter { $0.value != resolvedKey }
            if !usingCategoryPassFallback {
                let eventName = DeviceActivityEvent.Name.openLimitPassThreshold(
                    id: UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(12).lowercased()
                )
                ledger.passEventTokenKeys[eventName.rawValue] = resolvedKey
            }
            passMonitorSpecs = passThresholdEventSpecs(
                activePasses: ledger.activePasses,
                passEventTokenKeys: ledger.passEventTokenKeys,
                overrideMinutesByKey: usingCategoryPassFallback ? [:] : [resolvedKey: currentStatus.passMinutes],
                at: effectiveNow
            )

            ledger.revision += 1
            ledger.updatedAt = effectiveNow
            writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
            ledgerForAction = ledger

            slotsToUnshield = currentStatus.matchingSlots
            earliestExpiryToSchedule = ledger.activePasses.values.min()
            effectiveNowForSchedule = effectiveNow

            let updatedStatus: OpenCountStatus
            if usingCategoryPassFallback, let resolvedCatKey {
                updatedStatus = evaluateCategoryStatusWithoutToken(
                    categoryToken: categoryToken,
                    categoryKey: resolvedCatKey,
                    snapshot: snapshot,
                    ledger: ledger,
                    at: effectiveNow,
                    calendar: calendar
                )
            } else {
                updatedStatus = evaluateStatus(
                    token: resolvedToken,
                    tokenKey: resolvedKey,
                    categoryToken: categoryToken,
                    categoryKey: resolvedCatKey,
                    snapshot: snapshot,
                    ledger: ledger,
                    at: effectiveNow,
                    calendar: calendar
                )
            }
            return OpenCountConsumeResult(granted: true, status: updatedStatus, passExpiresAt: passExpiry)
        } ?? OpenCountConsumeResult(granted: false, status: fallbackStatus, passExpiresAt: nil)

        if mutateStores && !expiredKeysToReshield.isEmpty {
            let toReshield = expiredKeysToReshield.filter { !(result.granted && $0 == resolvedKeyForAction) }
            reshieldTokens(
                keys: toReshield,
                rules: activeRulesForReshield,
                snapshot: snapshotForAction,
                ledger: ledgerForAction,
                at: effectiveNowForSchedule
            )
        }
        if (result.granted || result.passExpiresAt != nil) && mutateStores {
            let extraToken = resolveApplicationToken(
                forKey: resolvedKeyForAction,
                in: snapshotForAction,
                preferredToken: resolvedTokenForAction
            )
            let extraCategory = categoryKey(fromCategoryPassKey: resolvedKeyForAction).flatMap {
                resolvedCategoryForAction ?? decodeCategoryToken(from: $0)
            }
            let matchingRules = activeRulesForReshield.filter { slotsToUnshield.contains($0.slot) }
            if !matchingRules.isEmpty {
                for rule in matchingRules {
                    applySlotShields(
                        for: rule,
                        snapshot: snapshotForAction,
                        ledger: ledgerForAction,
                        at: effectiveNowForSchedule,
                        extraExceptToken: extraToken,
                        extraExceptCategory: extraCategory
                    )
                }
            } else if let extraToken {
                for slot in slotsToUnshield {
                    unshieldToken(extraToken, inSlot: slot)
                }
            }
            if result.granted {
                schedulePassThresholdIfSupported(
                    specs: passMonitorSpecs,
                    snapshot: snapshotForAction,
                    preferredToken: resolvedTokenForAction,
                    preferredTokenKey: resolvedKeyForAction
                )
                if let earliest = earliestExpiryToSchedule {
                    scheduleReapplyIfSupported(until: earliest, from: effectiveNowForSchedule, calendar: calendar)
                }
            }
        }
        return result
    }

    @discardableResult
    static func handleOpenLimitPassThreshold(
        eventName: String,
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> Set<String> {
        var reshieldKeys: Set<String> = []
        var matchingRules: [OpenCountRuleSnapshot] = []
        var snapshotForAction = OpenCountSnapshot()
        var ledgerForAction = OpenCountLedgerState()
        var passMonitorSpecs: [OpenCountPassMonitorSpec] = []
        var earliestRemainingExpiry: Date?
        var effectiveNowForSchedule = now

        _ = mutateStorage(directory: directory, userDefaults: userDefaults) { snapshot, existingLedger, writeFile, dir, defaults in
            snapshotForAction = snapshot
            var ledger = existingLedger
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            let expiredKeys = pruneLedger(&ledger, at: effectiveNow)
            reshieldKeys.formUnion(expiredKeys)
            if let thresholdKey = ledger.passEventTokenKeys.removeValue(forKey: eventName) {
                ledger.activePasses.removeValue(forKey: thresholdKey)
                ledger.passEventTokenKeys = ledger.passEventTokenKeys.filter { $0.value != thresholdKey }
                reshieldKeys.insert(thresholdKey)
            }
            if ledger != previousLedger {
                ledger.revision += 1
                ledger.updatedAt = effectiveNow
                writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
            }
            ledgerForAction = ledger
            matchingRules = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }
            passMonitorSpecs = passThresholdEventSpecs(
                activePasses: ledger.activePasses,
                passEventTokenKeys: ledger.passEventTokenKeys,
                at: effectiveNow
            )
            earliestRemainingExpiry = ledger.activePasses.values.min()
            effectiveNowForSchedule = effectiveNow
        }

        if mutateStores {
            reshieldTokens(
                keys: Array(reshieldKeys).sorted(),
                rules: matchingRules,
                snapshot: snapshotForAction,
                ledger: ledgerForAction,
                at: effectiveNowForSchedule
            )
            schedulePassThresholdIfSupported(specs: passMonitorSpecs, snapshot: snapshotForAction)
            if let earliest = earliestRemainingExpiry {
                scheduleReapplyIfSupported(until: earliest, from: effectiveNowForSchedule, calendar: calendar)
            } else {
                stopReapplyIfSupported()
            }
        }
        return reshieldKeys
    }

    @discardableResult
    static func reapplyActivePassesOnAppForeground(
        at now: Date = .now,
        calendar: Calendar = .current,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> Set<String> {
        var clearedKeys: Set<String> = []
        var matchingRules: [OpenCountRuleSnapshot] = []
        var snapshotForAction = OpenCountSnapshot()
        var ledgerForAction = OpenCountLedgerState()
        var effectiveNowForAction = now

        _ = mutateStorage(directory: directory, userDefaults: userDefaults) { snapshot, existingLedger, writeFile, dir, defaults in
            snapshotForAction = snapshot
            var ledger = existingLedger
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            effectiveNowForAction = effectiveNow
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            let expiredKeys = pruneLedger(&ledger, at: effectiveNow)
            clearedKeys.formUnion(expiredKeys)
            clearedKeys.formUnion(ledger.activePasses.keys)
            clearedKeys.formUnion(ledger.passEventTokenKeys.values)
            ledger.activePasses.removeAll()
            ledger.passEventTokenKeys.removeAll()
            if ledger != previousLedger {
                ledger.revision += 1
                ledger.updatedAt = effectiveNow
                writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
            }
            ledgerForAction = ledger
            matchingRules = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }
        }

        if mutateStores {
            reshieldTokens(
                keys: Array(clearedKeys).sorted(),
                rules: matchingRules,
                snapshot: snapshotForAction,
                ledger: ledgerForAction,
                at: effectiveNowForAction
            )
            stopReapplyIfSupported()
            stopPassThresholdMonitoringIfSupported()
        }
        return clearedKeys
    }

    @discardableResult
    static func reapplyExpiredPasses(
        at now: Date = .now,
        calendar: Calendar = .current,
        coalescingGraceSeconds: TimeInterval = 0,
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil,
        mutateStores: Bool = true
    ) -> Set<String> {
        var expiredKeys: [String] = []
        var matchingRules: [OpenCountRuleSnapshot] = []
        var snapshotForAction = OpenCountSnapshot()
        var ledgerForAction = OpenCountLedgerState()
        var passMonitorSpecs: [OpenCountPassMonitorSpec] = []
        var earliestRemainingExpiry: Date?
        var effectiveNowForSchedule = now

        _ = mutateStorage(directory: directory, userDefaults: userDefaults) { snapshot, existingLedger, writeFile, dir, defaults in
            snapshotForAction = snapshot
            var ledger = existingLedger
            let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
            let previousLedger = ledger
            if ledger.maxObservedAt == nil || effectiveNow > ledger.maxObservedAt! {
                ledger.maxObservedAt = effectiveNow
            }
            expiredKeys = pruneLedger(&ledger, at: effectiveNow, coalescingGraceSeconds: coalescingGraceSeconds)
            if ledger != previousLedger {
                ledger.revision += 1
                ledger.updatedAt = effectiveNow
                writeLedgerToStorage(ledger, directory: dir, userDefaults: defaults, writeFile: writeFile)
            }
            ledgerForAction = ledger
            matchingRules = snapshot.rules.filter { $0.isActive(at: effectiveNow, calendar: calendar) }
            passMonitorSpecs = passThresholdEventSpecs(
                activePasses: ledger.activePasses,
                passEventTokenKeys: ledger.passEventTokenKeys,
                at: effectiveNow
            )
            earliestRemainingExpiry = ledger.activePasses.values.min()
            effectiveNowForSchedule = effectiveNow
        }

        if mutateStores {
            reshieldTokens(
                keys: expiredKeys,
                rules: matchingRules,
                snapshot: snapshotForAction,
                ledger: ledgerForAction,
                at: effectiveNowForSchedule
            )
            schedulePassThresholdIfSupported(specs: passMonitorSpecs, snapshot: snapshotForAction)
            if let earliest = earliestRemainingExpiry {
                scheduleReapplyIfSupported(until: earliest, from: effectiveNowForSchedule, calendar: calendar)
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
        directory: URL? = nil,
        userDefaults: UserDefaults? = nil
    ) -> Bool {
        guard !tokenKeys.isEmpty else { return false }
        let clampedDefault = clampLimit(defaultLimit)
        let ledger = readLedgerLockFree(directory: directory, userDefaults: userDefaults)
        let effectiveNow = ledger.maxObservedAt.map { max(now, $0) } ?? now
        let cutoff = effectiveNow.addingTimeInterval(-rollingWindowSeconds)
        for key in tokenKeys {
            let rawLimit = perAppLimits?[key] ?? clampedDefault
            let limit = clampLimit(rawLimit)
            let matchedKeys = matchingTokenKeys(for: decodeApplicationToken(from: key), tokenKey: key, in: ledger.opensByToken.keys)
            var used = 0
            for matched in matchedKeys {
                used += (ledger.opensByToken[matched] ?? []).filter { $0 > cutoff }.count
            }
            if used >= limit {
                return true
            }
        }
        return false
    }

    static func resetAll(directory: URL? = nil, userDefaults: UserDefaults? = nil) {
        let dir = directory ?? defaultStorageDirectory
        let defaults = resolvedUserDefaults(directory: directory, userDefaults: userDefaults)
        if let dir {
            _ = withLock(directory: dir) {
                try? FileManager.default.removeItem(at: ledgerURL(in: dir))
                try? FileManager.default.removeItem(at: snapshotURL(in: dir))
            }
        }
        defaults?.removeObject(forKey: defaultsLedgerKey)
        defaults?.removeObject(forKey: defaultsSnapshotKey)
    }

    private static func applySlotShields(
        for rule: OpenCountRuleSnapshot,
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState,
        at now: Date,
        extraExceptToken: ApplicationToken? = nil,
        extraExceptCategory: ActivityCategoryToken? = nil
    ) {
        let store = ManagedSettingsStore(named: ruleSlotStoreName(rule.slot))
        var exceptTokens = activePassTokens(
            coveredBy: rule,
            strictlyBlockedTokens: snapshot.strictlyBlockedTokens,
            strictlyBlockedTokenKeys: snapshot.strictlyBlockedTokenKeys,
            strictlyBlockedCategories: snapshot.strictlyBlockedCategories,
            strictlyBlockedCategoryKeys: snapshot.strictlyBlockedCategoryKeys,
            ledger: ledger,
            at: now
        )
        if let extraExceptToken {
            exceptTokens.insert(extraExceptToken)
        }
        var exceptCategories = activePassCategories(
            coveredBy: rule,
            strictlyBlockedCategories: snapshot.strictlyBlockedCategories,
            strictlyBlockedCategoryKeys: snapshot.strictlyBlockedCategoryKeys,
            ledger: ledger,
            at: now
        )
        if let extraExceptCategory {
            exceptCategories.insert(extraExceptCategory)
        }

        let shieldedApps = rule.coveredTokens.subtracting(exceptTokens)
        store.shield.applications = shieldedApps.isEmpty ? nil : shieldedApps
        let shieldedCategories = rule.coveredCategories.subtracting(exceptCategories)
        if shieldedCategories.isEmpty {
            store.shield.applicationCategories = nil
        } else if exceptTokens.isEmpty {
            store.shield.applicationCategories = .specific(shieldedCategories)
        } else {
            store.shield.applicationCategories = .specific(shieldedCategories, except: exceptTokens)
        }
    }

    private static func reshieldTokens(
        keys: [String],
        rules: [OpenCountRuleSnapshot],
        snapshot: OpenCountSnapshot,
        ledger: OpenCountLedgerState,
        at now: Date
    ) {
        guard !keys.isEmpty else { return }
        var appliedSlots: Set<Int> = []
        for rule in rules {
            let needsSlotReapply = keys.contains { key in
                if let catKey = categoryKey(fromCategoryPassKey: key) {
                    return rule.coversCategory(categoryToken: decodeCategoryToken(from: catKey), categoryKey: catKey)
                }
                let token = resolveApplicationToken(forKey: key, in: snapshot)
                let observedCatKey = ledger.observedCategoryByTokenKey[key]
                let observedCatToken = observedCatKey.flatMap(decodeCategoryToken(from:))
                return rule.covers(
                    token: token,
                    tokenKey: key,
                    categoryToken: observedCatToken,
                    categoryKey: observedCatKey,
                    observedCategoryKey: observedCatKey,
                    observedTokenKeys: ledger.observedTokensByRuleID[rule.ruleID.uuidString] ?? []
                )
            }
            if needsSlotReapply && appliedSlots.insert(rule.slot).inserted {
                applySlotShields(for: rule, snapshot: snapshot, ledger: ledger, at: now)
            }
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

    private static func schedulePassThresholdIfSupported(
        specs: [OpenCountPassMonitorSpec],
        snapshot: OpenCountSnapshot,
        preferredToken: ApplicationToken? = nil,
        preferredTokenKey: String? = nil
    ) {
#if !targetEnvironment(simulator)
        var events: [DeviceActivityEvent.Name: DeviceActivityEvent] = [:]
        for spec in specs {
            guard !spec.tokenKey.hasPrefix(categoryPassKeyPrefix) else { continue }
            let preferred = spec.tokenKey == preferredTokenKey ? preferredToken : nil
            guard let token = resolveApplicationToken(forKey: spec.tokenKey, in: snapshot, preferredToken: preferred) else {
                continue
            }
            events[spec.eventName] = DeviceActivityEvent(
                applications: [token],
                threshold: DateComponents(minute: max(1, spec.thresholdMinutes)),
                includesPastActivity: false
            )
        }
        let center = DeviceActivityCenter()
        center.stopMonitoring([.openLimitPass])
        if !events.isEmpty {
            try? center.startMonitoring(.openLimitPass, during: fullDayLocalSchedule(), events: events)
        }
#endif
    }

    private static func stopPassThresholdMonitoringIfSupported() {
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.openLimitPass])
#endif
    }

    private static func scheduleReapplyIfSupported(until expiry: Date, from now: Date, calendar: Calendar = .current) {
#if !targetEnvironment(simulator)
        let spec = reapplyScheduleComponents(until: expiry, from: now, calendar: calendar)
        let schedule = DeviceActivitySchedule(
            intervalStart: spec.intervalStart,
            intervalEnd: spec.intervalEnd,
            repeats: false,
            warningTime: spec.warningTime
        )
        let center = DeviceActivityCenter()
        center.stopMonitoring([.openLimitReapply])
        try? center.startMonitoring(.openLimitReapply, during: schedule)
#endif
    }

    private static func stopReapplyIfSupported() {
#if !targetEnvironment(simulator)
        DeviceActivityCenter().stopMonitoring([.openLimitReapply])
#endif
    }
}
