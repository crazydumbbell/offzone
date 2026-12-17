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

    override func handle(
        action: ShieldAction,
        for application: ApplicationToken,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        if action == .secondaryButtonPressed {
            completionHandler(.close)
            return
        }
        let status = OpenCountLedger.status(for: application)
        if status.isStrictlyBlocked {
            respond(to: action, completionHandler: completionHandler)
            return
        }
        if status.isManaged {
            if action == .primaryButtonPressed && status.remaining > 0 {
                let result = OpenCountLedger.consumeOpenPass(for: application)
                completionHandler(result.granted ? .defer : .close)
            } else {
                completionHandler(.close)
            }
            return
        }
        respond(to: action, completionHandler: completionHandler)
    }

    override func handle(
        action: ShieldAction,
        for category: ActivityCategoryToken,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        respond(to: action, completionHandler: completionHandler)
    }

    override func handle(
        action: ShieldAction,
        for webDomain: WebDomainToken,
        completionHandler: @escaping (ShieldActionResponse) -> Void
    ) {
        respond(to: action, completionHandler: completionHandler)
    }
}

