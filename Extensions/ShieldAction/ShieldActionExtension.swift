import Foundation
import ManagedSettings

final class RoomDNSShieldAction: ShieldActionDelegate {
    private func respond(
        to action: ShieldAction,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        guard action == .primaryButtonPressed else {
            completionHandler(.close)
            return
        }
        let isDeepLock = UserDefaults(suiteName: "group.com.exchip.roomdns")?.string(forKey: "shield.activeLockMode") == "deepLock"
        if !isDeepLock, #available(iOS 26.5, *) {
            completionHandler(.openParentalControlsApp)
        } else {
            completionHandler(.close)
        }
    }

    private func handleOpenCount(
        action: ShieldAction,
        status: OpenCountStatus,
        consume: () -> OpenCountConsumeResult,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        if status.isStrictlyBlocked {
            respond(to: action, completionHandler: completionHandler)
            return
        }
        if status.isManaged {
            if action == .primaryButtonPressed && status.remaining > 0 {
                let result = consume()
                // Return .none after unshielding (including when an unexpired pass already exists) so iOS lifts the shield.
                if !result.granted && result.passExpiresAt != nil {
                    completionHandler(.none)
                } else {
                    completionHandler(result.granted ? .none : .close)
                }
            } else {
                completionHandler(.close)
            }
            return
        }
        respond(to: action, completionHandler: completionHandler)
    }

    override func handle(
        action: ShieldAction,
        for application: ApplicationToken,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        if action == .secondaryButtonPressed {
            completionHandler(.close)
            return
        }
        handleOpenCount(
            action: action,
            status: OpenCountLedger.status(for: application),
            consume: { OpenCountLedger.consumeOpenPass(for: application) },
            completionHandler: completionHandler
        )
    }

    override func handle(
        action: ShieldAction,
        for category: ActivityCategoryToken,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        if action == .secondaryButtonPressed {
            completionHandler(.close)
            return
        }
        handleOpenCount(
            action: action,
            status: OpenCountLedger.status(for: category),
            consume: { OpenCountLedger.consumeOpenPass(for: category) },
            completionHandler: completionHandler
        )
    }

    override func handle(
        action: ShieldAction,
        for webDomain: WebDomainToken,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        respond(to: action, completionHandler: completionHandler)
    }
}

