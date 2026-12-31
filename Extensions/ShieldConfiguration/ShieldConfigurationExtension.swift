import ManagedSettings
import ManagedSettingsUI
import UIKit

final class RoomDNSShieldConfiguration: ShieldConfigurationDataSource {
    private func localized(_ key: String) -> String {
        Bundle.main.localizedString(forKey: key, value: key, table: nil)
    }

    private var configuration: ShieldConfiguration {
        let background = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0x11 / 255, green: 0x17 / 255, blue: 0x13 / 255, alpha: 1)
                : UIColor(red: 0xF7 / 255, green: 0xF0 / 255, blue: 0xC7 / 255, alpha: 1)
        }
        let ink = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0xF2 / 255, green: 0xEF / 255, blue: 0xE4 / 255, alpha: 1)
                : UIColor(red: 0x1F / 255, green: 0x2A / 255, blue: 0x22 / 255, alpha: 1)
        }
        let secondary = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0xA3 / 255, green: 0xAF / 255, blue: 0xA5 / 255, alpha: 1)
                : UIColor(red: 0x52 / 255, green: 0x5B / 255, blue: 0x54 / 255, alpha: 1)
        }
        let pine = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0x9B / 255, green: 0xC2 / 255, blue: 0x9E / 255, alpha: 1)
                : UIColor(red: 0x3D / 255, green: 0x5B / 255, blue: 0x3F / 255, alpha: 1)
        }
        let onPine = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0x10 / 255, green: 0x1A / 255, blue: 0x12 / 255, alpha: 1)
                : UIColor(red: 0xFA / 255, green: 0xF7 / 255, blue: 0xE8 / 255, alpha: 1)
        }
        let defaults = UserDefaults(suiteName: "group.com.exchip.roomdns")
        let lockMode = defaults?.string(forKey: "shield.activeLockMode")
        let activeKind = defaults?.string(forKey: "shield.activeKind")
        let isDailyLimit = activeKind == "dailyLimit"
        let isDeepLock = lockMode == "deepLock"
        let isCooldown = lockMode == "cooldown"

        let iconName: String
        let titleKey: String
        let subtitleKey: String
        if isDailyLimit {
            iconName = isDeepLock ? "lock.fill" : "hourglass"
            titleKey = "shield_daily_limit_title"
            subtitleKey = "shield_daily_limit_subtitle"
        } else {
            iconName = isDeepLock ? "lock.fill" : isCooldown ? "wind" : "line.3.horizontal.decrease"
            titleKey = isDeepLock ? "shield_deep_lock_title" : "Your rule is active"
            subtitleKey = isDeepLock
                ? "shield_deep_lock_subtitle"
                : isCooldown
                    ? "shield_cooldown_subtitle"
                    : "You chose to put this app or website aside. Open Offzone to review your rule or restore access."
        }
        let buttonTitle = if #available(iOS 26.5, *) {
            localized(isDeepLock ? "Done" : "View rule")
        } else {
            localized("Done")
        }

        return ShieldConfiguration(
            backgroundBlurStyle: .systemUltraThinMaterial,
            backgroundColor: background,
            icon: UIImage(systemName: iconName)?.withTintColor(ink, renderingMode: .alwaysOriginal),
            title: .init(text: localized(titleKey), color: ink),
            subtitle: .init(text: localized(subtitleKey), color: secondary),
            primaryButtonLabel: .init(text: buttonTitle, color: onPine),
            primaryButtonBackgroundColor: pine
        )
    }

    private func openCountConfiguration(for application: Application, status: OpenCountStatus) -> ShieldConfiguration? {
        guard status.isManaged, !status.isStrictlyBlocked else { return nil }
        let background = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0x11 / 255, green: 0x17 / 255, blue: 0x13 / 255, alpha: 1)
                : UIColor(red: 0xF7 / 255, green: 0xF0 / 255, blue: 0xC7 / 255, alpha: 1)
        }
        let ink = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0xF2 / 255, green: 0xEF / 255, blue: 0xE4 / 255, alpha: 1)
                : UIColor(red: 0x1F / 255, green: 0x2A / 255, blue: 0x22 / 255, alpha: 1)
        }
        let secondary = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0xA3 / 255, green: 0xAF / 255, blue: 0xA5 / 255, alpha: 1)
                : UIColor(red: 0x52 / 255, green: 0x5B / 255, blue: 0x54 / 255, alpha: 1)
        }
        let pine = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0x9B / 255, green: 0xC2 / 255, blue: 0x9E / 255, alpha: 1)
                : UIColor(red: 0x3D / 255, green: 0x5B / 255, blue: 0x3F / 255, alpha: 1)
        }
        let onPine = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(red: 0x10 / 255, green: 0x1A / 255, blue: 0x12 / 255, alpha: 1)
                : UIColor(red: 0xFA / 255, green: 0xF7 / 255, blue: 0xE8 / 255, alpha: 1)
        }

        if status.remaining > 0 {
            let rawName = application.localizedDisplayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let title = rawName.isEmpty ? localized("rule_kind_open_limit") : rawName
            let subtitle = String(format: localized("shield_open_limit_subtitle"), status.remaining, status.passMinutes)
            let primary = String(format: localized("shield_open_limit_primary"), status.usedCount + 1, status.limit)
            let secondaryTitle = localized("shield_open_limit_stay_focused")
            return ShieldConfiguration(
                backgroundBlurStyle: .systemUltraThinMaterial,
                backgroundColor: background,
                icon: UIImage(systemName: "lock.open.fill")?.withTintColor(ink, renderingMode: .alwaysOriginal),
                title: .init(text: title, color: ink),
                subtitle: .init(text: subtitle, color: secondary),
                primaryButtonLabel: .init(text: primary, color: onPine),
                primaryButtonBackgroundColor: pine,
                secondaryButtonLabel: .init(text: secondaryTitle, color: ink)
            )
        }

        let title = String(format: localized("shield_open_limit_reached_title"), status.usedCount, status.limit)
        let waitSeconds = max(60, (status.nextResetAt ?? Date.now.addingTimeInterval(3600)).timeIntervalSinceNow)
        let duration = OpenCountLedger.formattedDuration(
            seconds: waitSeconds,
            hmFormat: localized("open_limit_duration_hm"),
            mFormat: localized("open_limit_duration_m")
        )
        let subtitle = String(format: localized("shield_open_limit_reached_subtitle"), duration)
        return ShieldConfiguration(
            backgroundBlurStyle: .systemUltraThinMaterial,
            backgroundColor: background,
            icon: UIImage(systemName: "lock.fill")?.withTintColor(ink, renderingMode: .alwaysOriginal),
            title: .init(text: title, color: ink),
            subtitle: .init(text: subtitle, color: secondary),
            primaryButtonLabel: .init(text: localized("Done"), color: onPine),
            primaryButtonBackgroundColor: pine
        )
    }

    override func configuration(shielding application: Application) -> ShieldConfiguration {
        if let token = application.token {
            // ShieldConfigurationExtension runs in a strictly read-only sandbox; never lock or write here.
            let status = OpenCountLedger.status(for: token, allowWrite: false)
            if let openConfig = openCountConfiguration(for: application, status: status) {
                return openConfig
            }
        }
        return configuration
    }

    override func configuration(
        shielding application: Application,
        in category: ActivityCategory
    ) -> ShieldConfiguration {
        if let token = application.token {
            let status = OpenCountLedger.status(for: token, categoryToken: category.token, allowWrite: false)
            if let openConfig = openCountConfiguration(for: application, status: status) {
                return openConfig
            }
        }
        if let categoryToken = category.token {
            let catStatus = OpenCountLedger.status(for: categoryToken)
            if let openConfig = openCountConfiguration(for: application, status: catStatus) {
                return openConfig
            }
        }
        return configuration
    }

    override func configuration(shielding webDomain: WebDomain) -> ShieldConfiguration {
        configuration
    }

    override func configuration(
        shielding webDomain: WebDomain,
        in category: ActivityCategory
    ) -> ShieldConfiguration {
        configuration
    }
}
