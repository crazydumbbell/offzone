import SwiftUI
import UIKit
import GoogleSignIn

final class RoomDNSAppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Ensure background geofence launches initialize CLMonitor / CLServiceSession immediately.
        MainActor.assumeIsolated {
            _ = AppModel.shared
        }
        return true
    }
}

@main
struct RoomDNSApp: App {
    @UIApplicationDelegateAdaptor(RoomDNSAppDelegate.self) private var appDelegate
    @StateObject private var model: AppModel
    @StateObject private var account: AccountStore

    init() {
#if DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("-offzoneResetDebugState") {
            SharedState.defaults.removePersistentDomain(forName: SharedState.appGroupIdentifier)
            if let url = SharedState.runtimeURL, FileManager.default.fileExists(atPath: url.path) {
                try? FileManager.default.removeItem(at: url)
            }
            OpenCountLedger.resetAll()
            RoomHabitatStore.reset()
            UserDefaults.standard.removeObject(forKey: OnboardingProfile.completedKey)
            UserDefaults.standard.removeObject(forKey: OnboardingProfile.goalKey)
            UserDefaults.standard.removeObject(forKey: "starter.expiredNoticeShown")
        }
#endif
        _model = StateObject(wrappedValue: AppModel.shared)
        _account = StateObject(wrappedValue: AccountStore())
        let ink = UIColor { traits in
            let hex: UInt32 = traits.userInterfaceStyle == .dark ? 0xF4F5F7 : 0x111315
            return UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: 1.0
            )
        }
        let appearance = UINavigationBar.appearance()
        appearance.largeTitleTextAttributes = [.foregroundColor: ink]
        appearance.titleTextAttributes = [.foregroundColor: ink]
    }

    var body: some Scene {
        WindowGroup {
            ContentView(model: model)
                .environmentObject(model)
                .environmentObject(model.roomHabitat)
                .environmentObject(account)
                .font(.suit(.body))
                .onOpenURL { GIDSignIn.sharedInstance.handle($0) }
        }
    }
}


// System typography with true multi-weight hierarchy, rounded display titles, and Dynamic Type support.
extension Font {
    static func suit(_ style: Font.TextStyle, weight: Font.Weight? = nil) -> Font {
        switch style {
        case .largeTitle, .title, .title2, .title3:
            return .system(style, design: .rounded, weight: weight ?? .bold)
        case .headline:
            return .system(.headline, design: .default, weight: weight ?? .semibold)
        case .body, .callout, .subheadline, .footnote, .caption, .caption2:
            return .system(style, design: .default, weight: weight ?? .regular)
        @unknown default:
            return .system(style, design: .default, weight: weight ?? .regular)
        }
    }

    static func suitSize(_ style: Font.TextStyle) -> CGFloat {
        switch style {
        case .largeTitle: return 34
        case .title: return 28
        case .title2: return 22
        case .title3: return 20
        case .headline: return 17
        case .body: return 17
        case .callout: return 16
        case .subheadline: return 15
        case .footnote: return 13
        case .caption: return 12
        case .caption2: return 11
        @unknown default: return 17
        }
    }
}
