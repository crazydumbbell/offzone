import ManagedSettings
import ManagedSettingsUI
import UIKit

final class RoomDNSShieldConfiguration: ShieldConfigurationDataSource {
    private func localized(_ key: String) -> String {
        Bundle.main.localizedString(forKey: key, value: key, table: nil)
    }

    private static func adaptive(light: UInt32, dark: UInt32) -> UIColor {
        UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: 1.0
            )
        }
    }

    private var configuration: ShieldConfiguration {
        let background = Self.adaptive(light: 0xF6F7F8, dark: 0x101214)
        let ink = Self.adaptive(light: 0x111315, dark: 0xF4F5F7)
        let secondary = Self.adaptive(light: 0x667085, dark: 0x98A0AC)
        let emerald = Self.adaptive(light: 0x10B981, dark: 0x10B981)
        let danger = Self.adaptive(light: 0xE11D48, dark: 0xF43F5E)
        let onAccent = UIColor.white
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
        let iconTint = (isDeepLock || isDailyLimit) ? danger : ink
        let buttonFill = isDeepLock ? danger : emerald

        return ShieldConfiguration(
            backgroundBlurStyle: .systemUltraThinMaterial,
            backgroundColor: background,
            icon: UIImage(systemName: iconName)?.withTintColor(iconTint, renderingMode: .alwaysOriginal),
            title: .init(text: localized(titleKey), color: ink),
            subtitle: .init(text: localized(subtitleKey), color: secondary),
            primaryButtonLabel: .init(text: buttonTitle, color: onAccent),
            primaryButtonBackgroundColor: buttonFill
        )
    }

    private func openCountConfiguration(for application: Application, status: OpenCountStatus) -> ShieldConfiguration? {
        guard status.isManaged, !status.isStrictlyBlocked else { return nil }
        let background = Self.adaptive(light: 0xF6F7F8, dark: 0x101214)
        let ink = Self.adaptive(light: 0x111315, dark: 0xF4F5F7)
        let secondary = Self.adaptive(light: 0x667085, dark: 0x98A0AC)
        let emerald = Self.adaptive(light: 0x10B981, dark: 0x10B981)
        let danger = Self.adaptive(light: 0xE11D48, dark: 0xF43F5E)
        let onAccent = UIColor.white

        if status.remaining > 0 {
            let rawName = application.localizedDisplayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let title = rawName.isEmpty ? localized("rule_kind_open_limit") : rawName
            let subtitle = String(format: localized("shield_open_limit_subtitle"), status.remaining, status.passMinutes)
            let primary = String(format: localized("shield_open_limit_primary"), status.usedCount + 1, status.limit)
            let secondaryTitle = localized("shield_open_limit_stay_focused")
            return ShieldConfiguration(
                backgroundBlurStyle: .systemUltraThinMaterial,
                backgroundColor: background,
                icon: UIImage(systemName: "lock.open.fill")?.withTintColor(emerald, renderingMode: .alwaysOriginal),
                title: .init(text: title, color: ink),
                subtitle: .init(text: subtitle, color: secondary),
                primaryButtonLabel: .init(text: primary, color: onAccent),
                primaryButtonBackgroundColor: emerald,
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
            icon: UIImage(systemName: "lock.fill")?.withTintColor(danger, renderingMode: .alwaysOriginal),
            title: .init(text: title, color: ink),
            subtitle: .init(text: subtitle, color: secondary),
            primaryButtonLabel: .init(text: localized("Done"), color: onAccent),
            primaryButtonBackgroundColor: danger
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
