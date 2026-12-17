import Foundation
import Security

enum FocusGoal: String, CaseIterable, Identifiable {
    case work, rest, presence, personal
    var id: String { rawValue }
    var title: String {
        switch self {
        case .work: "Work"
        case .rest: "Rest"
        case .presence: "Presence"
        case .personal: "Personal time"
        }
    }
    var headline: String {
        switch self {
        case .work: "Make room for your focus."
        case .rest: "Make room for calmer evenings."
        case .presence: "Make room for being here."
        case .personal: "Make room for yourself."
        }
    }
    var suggestedWindow: FocusWindow { self == .work ? .morning : .evening }
}

enum FocusWindow: String, CaseIterable, Identifiable {
    case morning, afternoon, evening
    var id: String { rawValue }
    var startMinutes: Int {
        switch self {
        case .morning: 9 * 60
        case .afternoon: 14 * 60
        case .evening: 20 * 60
        }
    }
    var endMinutes: Int { startMinutes + 60 }
    func date(minutes: Int, now: Date = .now, calendar: Calendar = .current) -> Date {
        calendar.date(bySettingHour: minutes / 60, minute: minutes % 60, second: 0, of: now) ?? now
    }
}

enum OnboardingProfile {
    static let completedKey = "onboarding.completed"
    static let goalKey = "onboarding.goal"

    static func isCompleted(defaults: UserDefaults = .standard) -> Bool {
        defaults.bool(forKey: completedKey)
    }

    static func draftMinutes(windowRaw: String, goal: FocusGoal, customStartMinutes: Int) -> (start: Int, end: Int) {
        if windowRaw == "custom" {
            return (customStartMinutes, (customStartMinutes + 60) % (24 * 60))
        }
        let window = FocusWindow(rawValue: windowRaw) ?? goal.suggestedWindow
        return (window.startMinutes, window.endMinutes)
    }

    static func shouldShowWelcome(hasRules: Bool, storageError: Bool, completed: Bool) -> Bool {
        !hasRules && !storageError && !completed
    }
}

/// Schedules Apple's native StoreKit review prompt only after positive milestones (never on errors or early exits).
enum ReviewPromptPolicy {
    static let momentsKey = "review.positiveMoments"
    static let lastPromptedAtKey = "review.lastPromptedAt"
    static let lastPromptedMomentsKey = "review.lastPromptedMoments"
    static let firstPromptMoments = 2
    static let repeatPromptDelta = 3
    static let cooldownSeconds: TimeInterval = 60 * 86_400

    static func shouldPrompt(
        momentsCount: Int,
        lastPromptedAt: Date?,
        lastPromptedMoments: Int,
        now: Date = .now
    ) -> Bool {
        guard momentsCount >= firstPromptMoments else { return false }
        guard let lastPromptedAt else { return true }
        guard now.timeIntervalSince(lastPromptedAt) >= cooldownSeconds else { return false }
        return momentsCount - lastPromptedMoments >= repeatPromptDelta
    }

    @discardableResult
    static func recordPositiveMoment(
        defaults: UserDefaults = .standard,
        now: Date = .now,
        markPrompted: Bool = true
    ) -> Bool {
        let moments = defaults.integer(forKey: momentsKey) + 1
        defaults.set(moments, forKey: momentsKey)
        let lastInterval = defaults.double(forKey: lastPromptedAtKey)
        let lastPromptedAt = lastInterval > 0 ? Date(timeIntervalSince1970: lastInterval) : nil
        let lastPromptedMoments = defaults.integer(forKey: lastPromptedMomentsKey)
        guard shouldPrompt(
            momentsCount: moments,
            lastPromptedAt: lastPromptedAt,
            lastPromptedMoments: lastPromptedMoments,
            now: now
        ) else {
            return false
        }
        if markPrompted {
            self.markPrompted(defaults: defaults, now: now)
        }
        return true
    }

    static func markPrompted(defaults: UserDefaults = .standard, now: Date = .now) {
        let moments = defaults.integer(forKey: momentsKey)
        defaults.set(now.timeIntervalSince1970, forKey: lastPromptedAtKey)
        defaults.set(moments, forKey: lastPromptedMomentsKey)
    }
}

/// Grants 14 days of full free starter access from first launch before transitioning to Free Forever / Offzone Pro.
enum StarterAccessPolicy {
    static let firstLaunchKey = "starter.firstLaunchAt"
    static let durationDays = 14
    static let durationSeconds: TimeInterval = TimeInterval(durationDays) * 86_400
    static let reminderBannerThresholdDays = 3
    private static let keychainService = "com.exchip.roomdns.starter"
    private static let keychainAccount = "firstLaunchAt"

    @discardableResult
    static func ensureStarted(defaults: UserDefaults = .standard, now: Date = .now) -> Date {
        let usesStandardStore = defaults === UserDefaults.standard
        let defaultsTimestamp = defaults.double(forKey: firstLaunchKey)
        let validDefaultsDate = defaultsTimestamp > 0 ? Date(timeIntervalSince1970: defaultsTimestamp) : nil
        let keychainDate = usesStandardStore ? readKeychainDate() : nil

        let resolved: Date
        if let validDefaultsDate, let keychainDate {
            // Preserve the earliest observed start date so reinstalling or clearing UserDefaults cannot reset the 14-day window.
            resolved = min(validDefaultsDate, keychainDate)
        } else if let validDefaultsDate {
            resolved = validDefaultsDate
        } else if let keychainDate {
            resolved = keychainDate
        } else {
            resolved = now
        }

        let resolvedTimestamp = resolved.timeIntervalSince1970
        if validDefaultsDate?.timeIntervalSince1970 != resolvedTimestamp {
            defaults.set(resolvedTimestamp, forKey: firstLaunchKey)
        }
        if usesStandardStore && keychainDate?.timeIntervalSince1970 != resolvedTimestamp {
            writeKeychainDate(resolved)
        }
        return resolved
    }

    private static func readKeychainDate() -> Date? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess,
              let data = result as? Data,
              let raw = String(data: data, encoding: .utf8),
              let interval = TimeInterval(raw),
              interval.isFinite,
              interval > 0 else {
            return nil
        }
        return Date(timeIntervalSince1970: interval)
    }

    private static func writeKeychainDate(_ date: Date) {
        let data = Data(String(date.timeIntervalSince1970).utf8)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount
        ]
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if updateStatus == errSecItemNotFound {
            var addQuery = query
            addQuery[kSecValueData as String] = data
            addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemAdd(addQuery as CFDictionary, nil)
        }
    }

    static func remainingDays(firstLaunchAt: Date, now: Date = .now) -> Int {
        let elapsed = max(0, now.timeIntervalSince(firstLaunchAt))
        guard elapsed < durationSeconds else { return 0 }
        return min(durationDays, Int(ceil((durationSeconds - elapsed) / 86_400)))
    }

    static func isActive(firstLaunchAt: Date, now: Date = .now) -> Bool {
        remainingDays(firstLaunchAt: firstLaunchAt, now: now) > 0
    }

    static func nextTransitionDelay(defaults: UserDefaults = .standard, now: Date = .now) -> TimeInterval? {
        let remaining = remainingDays(defaults: defaults, now: now)
        guard remaining > 0 else { return nil }
        let startedAt = ensureStarted(defaults: defaults, now: now)
        let elapsed = max(0, now.timeIntervalSince(startedAt))
        let totalRemaining = durationSeconds - elapsed
        guard totalRemaining > 0 else { return 1 }
        // Wake at the next day-remaining step (or final expiry) with a 1s margin.
        let lowerBoundForCurrentDay = TimeInterval(remaining - 1) * 86_400
        return max(1, totalRemaining - lowerBoundForCurrentDay + 1)
    }

    static func remainingDays(defaults: UserDefaults = .standard, now: Date = .now) -> Int {
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-offzoneStarterExpired") {
            return 0
        }
#endif
        let startedAt = ensureStarted(defaults: defaults, now: now)
        return remainingDays(firstLaunchAt: startedAt, now: now)
    }

    static func isActive(defaults: UserDefaults = .standard, now: Date = .now) -> Bool {
        remainingDays(defaults: defaults, now: now) > 0
    }

    static func showsExpiryReminderBanner(hasProAccess: Bool, remainingDays: Int) -> Bool {
        !hasProAccess && remainingDays > 0 && remainingDays <= reminderBannerThresholdDays
    }
}

enum FeedbackCategory: String, CaseIterable, Identifiable {
    case bug
    case feature
    case general

    var id: String { rawValue }

    var titleKey: String {
        switch self {
        case .bug: return "feedback_category_bug"
        case .feature: return "feedback_category_idea"
        case .general: return "feedback_category_general"
        }
    }
}

enum FeedbackValidation {
    static let minMessageLength = 3
    static let maxMessageLength = 2000
    static let maxContactLength = 254

    static func sanitize(message: String, contact: String) -> (message: String, contact: String?)? {
        let cleanMessage = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard cleanMessage.count >= minMessageLength,
              cleanMessage.unicodeScalars.count <= maxMessageLength else { return nil }
        let cleanContact = contact.trimmingCharacters(in: .whitespacesAndNewlines)
        guard cleanContact.unicodeScalars.count <= maxContactLength else { return nil }
        return (cleanMessage, cleanContact.isEmpty ? nil : cleanContact)
    }
}
