import AuthenticationServices
import Combine
import CryptoKit
import FirebaseAnalytics
import FirebaseAuth
import FirebaseCore
import FirebaseFirestore
import Foundation
import GoogleSignIn
import UIKit
import RevenueCat
import Security

enum AccountSignInOutcome: Equatable {
    case none
    case checking
    case proRestored
    case signedInNoPro(email: String)
    case signedInProCheckFailed(email: String, message: String)
    case error(String)
}

/// Account and store work never controls the local restriction/recovery engine.
@MainActor
final class AccountStore: ObservableObject {
    @Published private(set) var isConfigured = false
    @Published private(set) var isSignedIn = false
    @Published private(set) var accountName = ""
    @Published private(set) var isBusy = false
    @Published private(set) var isLoadingOfferings = false
    @Published var errorMessage: String?
    @Published private(set) var isPro = false
    @Published private(set) var isLifetimePro = false
    @Published private(set) var starterRemainingDays = 0
    @Published private(set) var packages: [Package] = []
    @Published private(set) var eligibility: [String: IntroEligibility] = [:]
    @Published private(set) var purchasesConfigured = false
    @Published private(set) var savedGoal: String?

    @Published private(set) var providerIDs: Set<String> = []
    @Published private(set) var email = ""
    @Published private(set) var emailVerified = false
    @Published var statusMessage: String?
    @Published private(set) var signInOutcome: AccountSignInOutcome = .none
    @Published private(set) var pendingAnonymousRestoreFound = false
    var needsEmailVerification: Bool {
        isSignedIn && !Self.identityIsVerified(providerIDs: providerIDs, emailVerified: emailVerified)
    }
    var isStarterExpired: Bool {
        !hasProAccess && !isStarterAccessActive
    }
    var displayEmailOrName: String {
        let trimmedEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedEmail.isEmpty { return trimmedEmail }
        return accountName.isEmpty ? NSLocalizedString("Account", comment: "") : accountName
    }

    static func accountLabel(email: String, accountName: String) -> String {
        let trimmedEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedEmail.isEmpty { return trimmedEmail }
        return accountName.isEmpty ? NSLocalizedString("Account", comment: "") : accountName
    }

    static func resolveSignInOutcome(
        isSignedIn: Bool,
        needsEmailVerification: Bool,
        hasProAccess: Bool,
        email: String,
        accountName: String,
        proCheckFailedMessage: String? = nil,
        proCheckConfirmed: Bool = true,
        errorMessage: String?,
        isChecking: Bool
    ) -> AccountSignInOutcome {
        if isSignedIn, !needsEmailVerification {
            if isChecking { return .checking }
            if hasProAccess { return .proRestored }
            let label = accountLabel(email: email, accountName: accountName)
            if let proCheckFailedMessage, !proCheckFailedMessage.isEmpty {
                return .signedInProCheckFailed(email: label, message: proCheckFailedMessage)
            }
            if let errorMessage, !errorMessage.isEmpty {
                return .error(errorMessage)
            }
            if !proCheckConfirmed {
                return .signedInProCheckFailed(
                    email: label,
                    message: NSLocalizedString("Subscription service is unavailable right now. Please try again.", comment: "")
                )
            }
            return .signedInNoPro(email: label)
        }
        if let errorMessage, !errorMessage.isEmpty {
            return .error(errorMessage)
        }
        return .none
    }

    static func shouldSyncPurchasesAfterLogin(pendingAnonymousRestore: Bool) -> Bool {
        pendingAnonymousRestore
    }
    var googleSignInConfigured: Bool {
        isConfigured && !(FirebaseApp.app()?.options.clientID ?? "").isEmpty
    }
    var hasVerifiedAccount: Bool {
        isConfigured && isSignedIn && !needsEmailVerification
    }

    static func identityIsVerified(providerIDs: Set<String>, emailVerified: Bool) -> Bool {
        providerIDs.contains("apple.com") || providerIDs.contains("google.com") ||
            (providerIDs.contains("password") && emailVerified)
    }

    static func resolvedClockOffset(requestDate: Date, now: Date, isCached: Bool) -> TimeInterval? {
        guard !isCached else { return nil }
        let offset = requestDate.timeIntervalSince(now)
        return abs(offset) > 5 ? offset : 0
    }

    static func shouldPreserveIdentity(
        displayedUID: String?,
        purchaseUID: String?,
        nextUID: String?,
        isVerified: Bool,
        purchasesConfigured: Bool,
        storeUserID: String
    ) -> Bool {
        guard let nextUID else { return false }
        return displayedUID == nextUID
            && purchaseUID == nextUID
            && isVerified
            && purchasesConfigured
            && storeUserID == nextUID
    }

    static func canRetryStoreAction(canMakeStorePurchase: Bool, hasVerifiedAccount: Bool) -> Bool {
        canMakeStorePurchase || hasVerifiedAccount
    }

    let proBenefits: [String]
    let termsURL: URL?
    let privacyURL: URL?
    let offersEnabled: Bool
    /// Recheck at the action boundary, including while an expiry timer is suspended.
    var hasProAccess: Bool {
#if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-offzoneDebugPro") {
            return true
        }
#endif
        return Self.proAccessIsValid(signedIn: isSignedIn, currentUID: currentPurchaseUID,
                                     entitlementUID: proUID, verifiedActive: isPro,
                                     expirationDate: proExpirationDate,
                                     now: Date().addingTimeInterval(serverClockOffset))
    }
    var isStarterAccessActive: Bool {
        !hasProAccess && starterRemainingDays > 0
    }
    /// Full feature access via paid Offzone Pro or the initial 14-day free starter period.
    var hasAppAccess: Bool {
        hasProAccess || starterRemainingDays > 0
    }
    var canShowOffer: Bool { offersEnabled && purchasesConfigured && !packages.isEmpty }
    var canMakeStorePurchase: Bool { currentPurchaseUID != nil }

    private let sdkKey: String
    private let entitlementID: String
    private let offeringID: String
    private let starterDefaults: UserDefaults
    private static let lifetimeProductID = "com.exchip.roomdns.pro.lifetime"
    private static let pendingAnonymousSyncKey = "account.pendingAnonymousRestoreSync"
    private static var didConfigureFirestoreSettings = false
    private var authListener: AuthStateDidChangeListenerHandle?
    private var identityTask: Task<Void, Never>?
    private var nonce: String?
    private var deletingAccount = false
    private var linkingApple = false
    private var appleRequestUID: String?
    private var purchaseUID: String?
    private var proUID: String?
    private var proExpirationDate: Date?
    private var serverClockOffset: TimeInterval = 0
    private var customerInfoTask: Task<Void, Never>?
    private var proExpiryTask: Task<Void, Never>?
    private var starterExpiryTask: Task<Void, Never>?
    private var purchaseGeneration = UUID()
    private var shouldReportSignInOutcome = false
    private var confirmedProCheckUID: String?
    private var proCheckFailedUID: String?
    private var proCheckFailedMessage: String?

    deinit {
        if let authListener { Auth.auth().removeStateDidChangeListener(authListener) }
        identityTask?.cancel()
        customerInfoTask?.cancel()
        proExpiryTask?.cancel()
        starterExpiryTask?.cancel()
    }

    static func proAccessIsValid(signedIn: Bool, currentUID: String?, entitlementUID: String?,
                                 verifiedActive: Bool, expirationDate: Date?, now: Date) -> Bool {
        guard signedIn, let currentUID, currentUID == entitlementUID, verifiedActive else { return false }
        return expirationDate.map { $0 > now } ?? true
    }

    init(bundle: Bundle = .main, starterDefaults: UserDefaults = .standard) {
        self.starterDefaults = starterDefaults
        func config(_ key: String) -> String {
            (bundle.object(forInfoDictionaryKey: key) as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        }
        func webURL(_ key: String) -> URL? {
            guard let url = URL(string: config(key)), url.scheme == "https", url.host != nil else { return nil }
            return url
        }
        sdkKey = config("RevenueCatPublicSDKKey")
        entitlementID = config("RoomProEntitlementID")
        offeringID = config("RoomProOfferingID")
        proBenefits = (bundle.object(forInfoDictionaryKey: "RoomProBenefits") as? [String] ?? []).filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        termsURL = webURL("RoomTermsURL")
        privacyURL = webURL("RoomPrivacyURL")
        offersEnabled = Self.offerIsReady(
            ready: bundle.object(forInfoDictionaryKey: "RoomProOfferReady") as? Bool == true,
            offeringID: offeringID, entitlementID: entitlementID, benefits: proBenefits,
            termsURL: termsURL, privacyURL: privacyURL)
        StarterAccessPolicy.ensureStarted(defaults: starterDefaults)
        refreshStarterAccess()
        // Missing configuration is an intentional offline/free state, never a fake login.
        guard let path = bundle.path(forResource: "GoogleService-Info", ofType: "plist"),
              let options = FirebaseOptions(contentsOfFile: path),
              options.bundleID == bundle.bundleIdentifier,
              !(options.apiKey ?? "").isEmpty, !(options.projectID ?? "").isEmpty else { return }
        if FirebaseApp.app() == nil { FirebaseApp.configure(options: options) }
        isConfigured = true
        if let clientID = FirebaseApp.app()?.options.clientID, !clientID.isEmpty {
            GIDSignIn.sharedInstance.configuration = GIDConfiguration(clientID: clientID)
        }
        if !Self.didConfigureFirestoreSettings {
            let settings = Firestore.firestore().settings
            settings.cacheSettings = MemoryCacheSettings()
            Firestore.firestore().settings = settings
            Self.didConfigureFirestoreSettings = true
        }
        // Hydrate Keychain-cached Firebase identity & RevenueCat CustomerInfo synchronously before frame 1
        // so returning paid/Lifetime users never flash the paywall or get locked out offline after Day 14.
        if let currentUser = Auth.auth().currentUser {
            hydrateInitialIdentity(currentUser)
        }
        authListener = Auth.auth().addStateDidChangeListener { [weak self] _, user in
            Task { @MainActor [weak self] in self?.identityChanged(user) }
        }
#if DEBUG
        applyDebugSignInOutcomeIfNeeded()
#endif
    }

#if DEBUG
    private func applyDebugSignInOutcomeIfNeeded() {
        let args = ProcessInfo.processInfo.arguments
        guard let idx = args.firstIndex(of: "-offzoneDebugSignInOutcome"), args.indices.contains(idx + 1) else { return }
        switch args[idx + 1] {
        case "proRestored":
            signInOutcome = .proRestored
        case "signedInNoPro":
            signInOutcome = .signedInNoPro(email: "member@example.com")
        case "signedInProCheckFailed":
            signInOutcome = .signedInProCheckFailed(email: "member@example.com", message: "Network unavailable.")
        default:
            break
        }
    }
#endif

    func refreshStarterAccess(now: Date = .now) {
        starterExpiryTask?.cancel()
        starterExpiryTask = nil
        // Never zero starterRemainingDays while Pro is active so sign-out/account switches keep Day 1-14 access synchronously.
        let remaining = StarterAccessPolicy.remainingDays(defaults: starterDefaults, now: now)
        if starterRemainingDays != remaining {
            starterRemainingDays = remaining
        }
        guard !hasProAccess, let delay = StarterAccessPolicy.nextTransitionDelay(defaults: starterDefaults, now: now) else { return }
        starterExpiryTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(delay)) }
            catch { return }
            guard !Task.isCancelled else { return }
            self?.refreshStarterAccess()
        }
    }

    private func hydrateInitialIdentity(_ user: FirebaseAuth.User) {
        displayedUID = user.uid
        isSignedIn = true
        providerIDs = Set(user.providerData.map(\.providerID))
        email = user.email ?? ""
        emailVerified = user.isEmailVerified
        accountName = user.displayName ?? user.email ?? NSLocalizedString("Account", comment: "")
        if verifiedIdentity(user), sdkKey.hasPrefix("appl_") {
            if !Purchases.isConfigured {
                Purchases.configure(withAPIKey: sdkKey, appUserID: user.uid)
            }
            purchasesConfigured = true
            if Purchases.shared.appUserID == user.uid {
                purchaseUID = user.uid
                if let cached = Purchases.shared.cachedCustomerInfo {
                    apply(cached, isCached: true)
                }
            }
        }
        identityChanged(user, retry: true)
    }

    static func offerIsReady(ready: Bool, offeringID: String, entitlementID: String,
                             benefits: [String], termsURL: URL?, privacyURL: URL?) -> Bool {
        ready && !offeringID.isEmpty && !entitlementID.isEmpty && !benefits.isEmpty &&
        termsURL?.scheme == "https" && privacyURL?.scheme == "https"
    }

    func prepareAppleRequest(_ request: ASAuthorizationAppleIDRequest, deleting: Bool = false, linking: Bool = false) {
        guard isConfigured, !isBusy else { return }
        errorMessage = nil
        statusMessage = nil
        do {
            var bytes = [UInt8](repeating: 0, count: 32)
            guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
                throw AccountError.unavailable
            }
            let rawNonce = bytes.map { String(format: "%02x", $0) }.joined()
            nonce = rawNonce
            deletingAccount = deleting
            linkingApple = linking
            appleRequestUID = Auth.auth().currentUser?.uid
            request.requestedScopes = deleting ? [] : [.email]
            request.nonce = SHA256.hash(data: Data(rawNonce.utf8)).map { String(format: "%02x", $0) }.joined()
        } catch { errorMessage = Self.localizedAuthError(error) }
    }

    func completeAppleSignIn(_ result: Result<ASAuthorization, Error>) async {
        defer { nonce = nil; deletingAccount = false; linkingApple = false; appleRequestUID = nil }
        guard isConfigured, !isBusy else { return }
        isBusy = true
        do {
            let authorization = try result.get()
            guard let apple = authorization.credential as? ASAuthorizationAppleIDCredential,
                  let nonce, let token = apple.identityToken,
                  let tokenString = String(data: token, encoding: .utf8) else { throw AccountError.invalidIdentity }
            let credential = OAuthProvider.appleCredential(withIDToken: tokenString, rawNonce: nonce, fullName: nil)
            if deletingAccount {
                guard let user = Auth.auth().currentUser,
                      let code = apple.authorizationCode,
                      let codeString = String(data: code, encoding: .utf8) else { throw AccountError.invalidIdentity }
                guard user.uid == appleRequestUID else { throw AccountError.invalidIdentity }
                _ = try await user.reauthenticate(with: credential)
                try await Auth.auth().revokeToken(withAuthorizationCode: codeString)
                try await deleteAuthenticatedAccount(user)
            } else {
                clearSignInOutcome()
                shouldReportSignInOutcome = true
                signInOutcome = .checking
                try await authenticate(credential, linking: linkingApple, expectedUID: appleRequestUID)
            }
            // Process the actual Firebase identity immediately; the listener is idempotent.
            identityChanged(Auth.auth().currentUser, retry: true)
            await identityTask?.value
            if !deletingAccount {
                updateSignInOutcome(isChecking: false)
            }
        } catch {
            if (error as? ASAuthorizationError)?.code != .canceled {
                reportAuthError(error)
                if !deletingAccount {
                    updateSignInOutcome(isChecking: false)
                }
            } else if signInOutcome == .checking {
                signInOutcome = .none
            }
        }
        isBusy = false
        // Refresh offerings without blocking sign-in completion or clobbering auth/login errors.
        if isSignedIn && !needsEmailVerification {
            Task { [weak self] in
                await self?.loadOfferings(clearError: false, silentError: true)
            }
        }
    }

    @discardableResult
    func signInWithGoogle(linking: Bool = false) async -> Bool {
        let expectedUID = isConfigured ? Auth.auth().currentUser?.uid : nil
        return await performAuthAction(reportOutcome: !linking) {
            let credential = try await self.googleCredential()
            try await self.authenticate(credential, linking: linking, expectedUID: expectedUID)
        }
    }

    @discardableResult
    func signInWithEmail(email: String, password: String) async -> Bool {
        await performAuthAction(reportOutcome: true) {
            guard Auth.auth().currentUser == nil else { throw AccountError.invalidIdentity }
            let email = try Self.validatedEmail(email)
            guard !password.isEmpty else { throw AccountError.invalidPassword }
            _ = try await Auth.auth().signIn(withEmail: email, password: password)
        }
    }

    @discardableResult
    func createEmailAccount(email: String, password: String) async -> Bool {
        await performAuthAction(reportOutcome: false) {
            guard Auth.auth().currentUser == nil else { throw AccountError.invalidIdentity }
            let email = try Self.validatedEmail(email)
            guard (8...4096).contains(password.count) else { throw AccountError.invalidPassword }
            let result = try await Auth.auth().createUser(withEmail: email, password: password)
            try await result.user.sendEmailVerification()
            self.statusMessage = NSLocalizedString("Verification email sent. Open the link, then return here to check verification.", comment: "")
        }
    }

    @discardableResult
    func linkEmailAccount(email: String, password: String) async -> Bool {
        let expectedUID = isConfigured ? Auth.auth().currentUser?.uid : nil
        return await performAuthAction(reportOutcome: false) {
            let email = try Self.validatedEmail(email)
            guard (8...4096).contains(password.count) else { throw AccountError.invalidPassword }
            let credential = EmailAuthProvider.credential(withEmail: email, password: password)
            try await self.authenticate(credential, linking: true, expectedUID: expectedUID)
            if let user = Auth.auth().currentUser, !user.isEmailVerified {
                try await user.sendEmailVerification()
                self.statusMessage = NSLocalizedString("Verification email sent. Open the link, then return here to check verification.", comment: "")
            }
        }
    }

    @discardableResult
    func sendEmailVerification() async -> Bool {
        await performAuthAction(reportOutcome: false) {
            guard let user = Auth.auth().currentUser else { throw AccountError.invalidIdentity }
            try await user.sendEmailVerification()
            self.statusMessage = NSLocalizedString("Verification email sent. Open the link, then return here to check verification.", comment: "")
        }
    }

    @discardableResult
    func reloadEmailVerification() async -> Bool {
        await performAuthAction(reportOutcome: false) {
            guard let user = Auth.auth().currentUser else { throw AccountError.invalidIdentity }
            try await user.reload()
            _ = try await user.getIDToken(forcingRefresh: true)
            self.statusMessage = user.isEmailVerified
                ? NSLocalizedString("Email verified.", comment: "")
                : NSLocalizedString("Email is not verified yet. Open the link in your verification email first.", comment: "")
        }
    }

    @discardableResult
    func sendPasswordReset(email: String) async -> Bool {
        await performAuthAction(reportOutcome: false) {
            let email = try Self.validatedEmail(email)
            do { try await Auth.auth().sendPasswordReset(withEmail: email) }
            catch where (error as NSError).code == AuthErrorCode.userNotFound.rawValue { }
            self.statusMessage = NSLocalizedString("If an email account exists for this address, a password reset link has been sent.", comment: "")
        }
    }

    @discardableResult
    func deleteAccountWithGoogle() async -> Bool {
        await performAuthAction(reportOutcome: false) {
            guard let user = Auth.auth().currentUser else { throw AccountError.invalidIdentity }
            guard !user.providerData.contains(where: { $0.providerID == "apple.com" }) else {
                throw AccountError.appleDeletionRequired
            }
            let credential = try await self.googleCredential()
            guard Auth.auth().currentUser?.uid == user.uid else { throw AccountError.invalidIdentity }
            _ = try await user.reauthenticate(with: credential)
            try await self.deleteAuthenticatedAccount(user)
        }
    }

    @discardableResult
    func deleteAccountWithPassword(_ password: String) async -> Bool {
        await performAuthAction(reportOutcome: false) {
            guard let user = Auth.auth().currentUser, let email = user.email else { throw AccountError.invalidIdentity }
            guard !user.providerData.contains(where: { $0.providerID == "apple.com" }) else {
                throw AccountError.appleDeletionRequired
            }
            let credential = EmailAuthProvider.credential(withEmail: email, password: password)
            _ = try await user.reauthenticate(with: credential)
            try await self.deleteAuthenticatedAccount(user)
        }
    }

    static func validatedEmail(_ value: String) throws -> String {
        let email = value.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = email.split(separator: "@", omittingEmptySubsequences: false)
        guard parts.count == 2, !parts[0].isEmpty, parts[1].contains("."),
              !parts[1].hasPrefix("."), !parts[1].hasSuffix("."),
              !email.contains(where: { $0.isWhitespace }), email.count <= 254 else {
            throw AccountError.invalidEmail
        }
        return email
    }

    private func verifiedIdentity(_ user: FirebaseAuth.User) -> Bool {
        Self.identityIsVerified(providerIDs: Set(user.providerData.map(\.providerID)), emailVerified: user.isEmailVerified)
    }

    private func authenticate(_ credential: AuthCredential, linking: Bool, expectedUID: String?) async throws {
        if linking {
            guard let user = Auth.auth().currentUser, user.uid == expectedUID else { throw AccountError.invalidIdentity }
            _ = try await user.link(with: credential)
            guard Auth.auth().currentUser?.uid == expectedUID else { throw AccountError.invalidIdentity }
            statusMessage = NSLocalizedString("Sign-in method linked to this account.", comment: "")
        } else {
            guard Auth.auth().currentUser == nil else { throw AccountError.invalidIdentity }
            _ = try await Auth.auth().signIn(with: credential)
        }
    }

    private func googleCredential() async throws -> AuthCredential {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first(where: { $0.activationState == .foregroundActive })
            ?? scenes.first(where: { $0.activationState == .foregroundInactive })
        let window = scene?.windows.first(where: \.isKeyWindow)
            ?? scene?.windows.first(where: { !$0.isHidden && $0.rootViewController != nil })
            ?? scene?.windows.first(where: { $0.rootViewController != nil })
        guard let clientID = FirebaseApp.app()?.options.clientID, !clientID.isEmpty,
              var presenter = window?.rootViewController else {
            throw AccountError.unavailable
        }
        while let presented = presenter.presentedViewController { presenter = presented }
        GIDSignIn.sharedInstance.configuration = GIDConfiguration(clientID: clientID)
        let result = try await GIDSignIn.sharedInstance.signIn(withPresenting: presenter)
        guard let token = result.user.idToken?.tokenString else { throw AccountError.invalidIdentity }
        return GoogleAuthProvider.credential(withIDToken: token, accessToken: result.user.accessToken.tokenString)
    }

    private func deleteAuthenticatedAccount(_ user: FirebaseAuth.User) async throws {
        guard Auth.auth().currentUser?.uid == user.uid else { throw AccountError.invalidIdentity }
        try await Firestore.firestore().collection("users").document(user.uid).delete()
        if Auth.auth().currentUser?.uid == user.uid { savedGoal = nil }
        try await user.delete()
        ProTrialReminder.cancel()
        GIDSignIn.sharedInstance.signOut()
    }

    private func performAuthAction(reportOutcome: Bool = true, _ action: () async throws -> Void) async -> Bool {
        guard isConfigured, !isBusy else { return false }
        isBusy = true
        errorMessage = nil
        statusMessage = nil
        Auth.auth().useAppLanguage()
        if reportOutcome {
            clearSignInOutcome()
            shouldReportSignInOutcome = true
            signInOutcome = .checking
        }
        var succeeded = true
        do { try await action() }
        catch {
            succeeded = false
            reportAuthError(error)
        }
        // Signup can succeed even when sending verification fails. Expose that real
        // account so the user can resend, sign out or delete it without signing up again.
        identityChanged(Auth.auth().currentUser, retry: true)
        await identityTask?.value
        if reportOutcome {
            updateSignInOutcome(isChecking: false)
        }
        isBusy = false
        if isSignedIn && !needsEmailVerification {
            Task { [weak self] in
                await self?.loadOfferings(clearError: false, silentError: true)
            }
        }
        return succeeded
    }

    private func reportAuthError(_ error: Error) {
        let nsError = error as NSError
        if nsError.domain == kGIDSignInErrorDomain && nsError.code == GIDSignInError.canceled.rawValue { return }
        if nsError.domain == AuthErrorDomain && AuthErrorCode(rawValue: nsError.code) == .webContextCancelled { return }
        errorMessage = Self.localizedAuthError(error)
    }

    func signOut() async {
        guard isConfigured, !isBusy else { return }
        isBusy = true
        defer { isBusy = false }
        do {
            try Auth.auth().signOut()
            GIDSignIn.sharedInstance.signOut()
            ProTrialReminder.cancel()
            statusMessage = nil
            errorMessage = nil
            signInOutcome = .none
            pendingAnonymousRestoreFound = false
            UserDefaults.standard.removeObject(forKey: Self.pendingAnonymousSyncKey)
            shouldReportSignInOutcome = false
            identityChanged(nil)
            await identityTask?.value
        } catch { errorMessage = Self.localizedAuthError(error) }
    }

    private func resolvedValidGoal(_ candidate: String?) -> String {
        let allowed = ["work", "rest", "presence", "personal"]
        if let candidate, allowed.contains(candidate) { return candidate }
        if let local = UserDefaults.standard.string(forKey: OnboardingProfile.goalKey), allowed.contains(local) {
            return local
        }
        return "work"
    }

    struct GoalWritePlan {
        let data: [String: Any]
        let merge: Bool
    }

    static func primaryGoalWritePlan(goal: String, starterStartedAtMs: Int64) -> GoalWritePlan {
        GoalWritePlan(
            data: [
                "goal": goal,
                "starterStartedAt": starterStartedAtMs,
                "updatedAt": FieldValue.serverTimestamp()
            ],
            merge: true
        )
    }

    static func fallbackGoalWritePlan(goal: String) -> GoalWritePlan {
        GoalWritePlan(
            data: [
                "goal": goal,
                "updatedAt": FieldValue.serverTimestamp()
            ],
            merge: true
        )
    }

    func saveGoal(_ goal: String) async {
        guard ["work", "rest", "presence", "personal"].contains(goal), isConfigured,
              let user = Auth.auth().currentUser else { return }
        guard verifiedIdentity(user) else { errorMessage = AccountError.verifyEmail.localizedDescription; return }
        let uid = user.uid
        let anchorMs = Int64(StarterAccessPolicy.ensureStarted(defaults: starterDefaults).timeIntervalSince1970 * 1000)
        let primary = Self.primaryGoalWritePlan(goal: goal, starterStartedAtMs: anchorMs)
        do {
            try await Firestore.firestore().collection("users").document(uid)
                .setData(primary.data, merge: primary.merge)
            if Auth.auth().currentUser?.uid == uid { savedGoal = goal }
        } catch let error as NSError where error.domain == FirestoreErrorDomain && error.code == FirestoreErrorCode.permissionDenied.rawValue {
            let fallback = Self.fallbackGoalWritePlan(goal: goal)
            do {
                try await Firestore.firestore().collection("users").document(uid)
                    .setData(fallback.data, merge: fallback.merge)
                if Auth.auth().currentUser?.uid == uid { savedGoal = goal }
            } catch {
                if Auth.auth().currentUser?.uid == uid { errorMessage = Self.localizedAuthError(error) }
            }
        } catch {
            if Auth.auth().currentUser?.uid == uid { errorMessage = Self.localizedAuthError(error) }
        }
    }

    func submitFeedback(category: FeedbackCategory, message: String, contact: String) async -> String? {
        guard let clean = FeedbackValidation.sanitize(message: message, contact: contact) else {
            return roomString("feedback_message_too_short")
        }
        guard isConfigured else {
            return roomString("feedback_send_failed")
        }
        let shortVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
        let buildVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0"
        var payload: [String: Any] = [
            "category": category.rawValue,
            "message": clean.message,
            "platform": "ios",
            "appVersion": String("\(shortVersion) (\(buildVersion))".prefix(40)),
            "osVersion": String(UIDevice.current.systemVersion.prefix(40)),
            "locale": String((Bundle.main.preferredLocalizations.first ?? Locale.current.identifier).prefix(35)),
            "accessTier": hasProAccess ? "pro" : (isStarterAccessActive ? "starter" : "expired"),
            "createdAt": FieldValue.serverTimestamp()
        ]
        if let contact = clean.contact {
            payload["contact"] = contact
        }
        if let uid = Auth.auth().currentUser?.uid {
            payload["uid"] = uid
        }
        do {
            // Firestore buffers offline writes indefinitely; bound waiting so offline users get clear feedback.
            let ref = Firestore.firestore().collection("userFeedback")
            try await withThrowingTaskGroup(of: Void.self) { group in
                group.addTask {
                    _ = try await ref.addDocument(data: payload)
                }
                group.addTask {
                    try await Task.sleep(for: .seconds(12))
                    throw URLError(.timedOut)
                }
                defer { group.cancelAll() }
                try await group.next()
            }
            if FirebaseApp.app() != nil {
                Analytics.logEvent("feedback_submitted", parameters: nil)
            }
            return nil
        } catch {
            return roomString("feedback_send_failed")
        }
    }

    func loadOfferings(forPaywall: Bool = false, clearError: Bool = true, silentError: Bool = false) async {
        guard offersEnabled, !isLoadingOfferings else { return }
        isLoadingOfferings = true
        defer { isLoadingOfferings = false }
        // Only an actual paywall opening may configure an anonymous display session.
        if forPaywall, !purchasesConfigured {
            if !Purchases.isConfigured {
                guard sdkKey.hasPrefix("appl_") else { return }
                if isConfigured, let user = Auth.auth().currentUser, verifiedIdentity(user) {
                    Purchases.configure(withAPIKey: sdkKey, appUserID: user.uid)
                } else {
                    Purchases.configure(withAPIKey: sdkKey)
                }
            }
            purchasesConfigured = true
            if isConfigured { identityChanged(Auth.auth().currentUser, retry: true) }
        }
        await preparePurchaseIdentity()
        guard purchasesConfigured, currentPurchaseUID != nil || Purchases.shared.isAnonymous else { return }
        let generation = purchaseGeneration
        let storeID = Purchases.shared.appUserID
        let authUID = isConfigured ? Auth.auth().currentUser?.uid : nil
        if clearError { errorMessage = nil }
        do {
            let offerings = try await Purchases.shared.offerings()
            guard let offering = offerings.offering(identifier: offeringID) else { throw AccountError.unavailable }
            let subscriptionPlans = [offering.annual, offering.monthly].compactMap { $0 }.filter { package in
                guard let period = package.storeProduct.subscriptionPeriod, period.value == 1 else { return false }
                return (package.packageType == .annual && period.unit == .year) ||
                    (package.packageType == .monthly && period.unit == .month)
            }
            let lifetimeCandidate = offering.lifetime ?? offering.availablePackages.first(where: {
                $0.storeProduct.productIdentifier == Self.lifetimeProductID
            })
            let lifetimePlans = [lifetimeCandidate].compactMap { $0 }.filter { package in
                package.storeProduct.productType == .nonConsumable
            }
            let plans = subscriptionPlans + lifetimePlans
            guard !plans.isEmpty else { throw AccountError.unavailable }
            let eligible = subscriptionPlans.isEmpty
                ? [:]
                : await Purchases.shared.checkTrialOrIntroDiscountEligibility(subscriptionPlans.map { $0.storeProduct.productIdentifier })
            guard purchaseGeneration == generation, Purchases.shared.appUserID == storeID,
                  (isConfigured ? Auth.auth().currentUser?.uid : nil) == authUID else { return }
            packages = plans
            eligibility = eligible
        } catch {
            if !silentError,
               purchaseGeneration == generation, Purchases.shared.appUserID == storeID,
               (isConfigured ? Auth.auth().currentUser?.uid : nil) == authUID {
                errorMessage = Self.localizedStoreError(error)
            }
        }
    }

    func purchase(_ package: Package) async -> ProPurchaseOutcome? {
        guard !isBusy, !hasProAccess, Self.canRetryStoreAction(canMakeStorePurchase: canMakeStorePurchase, hasVerifiedAccount: hasVerifiedAccount) else { return nil }
        isBusy = true
        errorMessage = nil
        defer { isBusy = false }
        await preparePurchaseIdentity()
        guard let uid = currentPurchaseUID else {
            if errorMessage == nil { errorMessage = AccountError.unavailable.localizedDescription }
            return nil
        }
        if !canShowOffer || !packages.contains(where: {
            $0.identifier == package.identifier && $0.storeProduct.productIdentifier == package.storeProduct.productIdentifier
        }) {
            await loadOfferings(forPaywall: true, clearError: false)
        }
        guard canShowOffer,
              let resolvedPackage = packages.first(where: {
                  $0.identifier == package.identifier && $0.storeProduct.productIdentifier == package.storeProduct.productIdentifier
              }) else {
            if errorMessage == nil { errorMessage = AccountError.unavailable.localizedDescription }
            return nil
        }
        do {
            let result = try await Purchases.shared.purchase(package: resolvedPackage)
            guard currentPurchaseUID == uid, !result.userCancelled else { return nil }
            apply(result.customerInfo)
            var activeInfo = result.customerInfo
            if !hasProAccess, let fresh = try? await Purchases.shared.customerInfo(fetchPolicy: .fetchCurrent) {
                activeInfo = fresh
                apply(fresh)
            }
            // Any active Pro counts: a sandbox Apple ID may already hold the other plan, and the
            // switch only takes effect at renewal, so the entitlement can name a different product.
            guard hasProAccess, let entitlement = activeInfo.entitlements.active[entitlementID] else {
                errorMessage = Self.localizedStoreError(ErrorCode.purchaseInvalidError)
                return nil
            }
            return ProPurchaseOutcome(trialEndsAt: entitlement.periodType == .trial ? entitlement.expirationDate : nil)
        } catch let error as ErrorCode where error == .purchaseCancelledError {
            return nil
        } catch { errorMessage = Self.localizedStoreError(error); return nil }
    }

    func clearSignInOutcome() {
        signInOutcome = .none
        shouldReportSignInOutcome = false
    }

    private func updateSignInOutcome(isChecking: Bool) {
        guard shouldReportSignInOutcome else { return }
        let activeUID = Auth.auth().currentUser?.uid
        let failedMessage = (proCheckFailedUID != nil && proCheckFailedUID == activeUID)
            ? proCheckFailedMessage
            : nil
        let confirmed = activeUID != nil && confirmedProCheckUID == activeUID
        signInOutcome = Self.resolveSignInOutcome(
            isSignedIn: isSignedIn,
            needsEmailVerification: needsEmailVerification,
            hasProAccess: hasProAccess,
            email: email,
            accountName: accountName,
            proCheckFailedMessage: failedMessage,
            proCheckConfirmed: confirmed,
            errorMessage: errorMessage,
            isChecking: isChecking
        )
    }

    func restorePurchases() async {
        guard !isBusy else { return }
        isBusy = true
        errorMessage = nil
        statusMessage = nil
        pendingAnonymousRestoreFound = false
        defer { isBusy = false }

        // Allow unauthenticated StoreKit / anonymous RevenueCat restore per App Review 5.1.1(v).
        if !isSignedIn {
            guard sdkKey.hasPrefix("appl_") else {
                errorMessage = AccountError.unavailable.localizedDescription
                return
            }
            if !purchasesConfigured {
                if !Purchases.isConfigured {
                    Purchases.configure(withAPIKey: sdkKey)
                }
                purchasesConfigured = true
            }
            do {
                let info = try await Purchases.shared.restorePurchases()
                let entitlement = info.entitlements.active[entitlementID]
                if info.entitlements.verification != .failed && entitlement != nil {
                    pendingAnonymousRestoreFound = true
                    UserDefaults.standard.set(true, forKey: Self.pendingAnonymousSyncKey)
                    statusMessage = NSLocalizedString("restore_found_sign_in_prompt", comment: "")
                } else {
                    UserDefaults.standard.removeObject(forKey: Self.pendingAnonymousSyncKey)
                    statusMessage = NSLocalizedString("No active Pro subscription was found.", comment: "")
                }
            } catch {
                errorMessage = Self.localizedStoreError(error)
            }
            return
        }

        clearSignInOutcome()
        shouldReportSignInOutcome = true
        signInOutcome = .checking
        await preparePurchaseIdentity()
        guard let uid = currentPurchaseUID else {
            let storeMsg = proCheckFailedMessage ?? AccountError.unavailable.localizedDescription
            proCheckFailedUID = Auth.auth().currentUser?.uid
            proCheckFailedMessage = storeMsg
            errorMessage = storeMsg
            updateSignInOutcome(isChecking: false)
            return
        }
        do {
            let info = try await Purchases.shared.restorePurchases()
            if currentPurchaseUID == uid {
                proCheckFailedUID = nil
                proCheckFailedMessage = nil
                confirmedProCheckUID = uid
                UserDefaults.standard.removeObject(forKey: Self.pendingAnonymousSyncKey)
                pendingAnonymousRestoreFound = false
                apply(info)
                if hasProAccess {
                    statusMessage = NSLocalizedString(
                        isLifetimePro ? "pro_lifetime_sub" : "Your Pro subscription is active.",
                        comment: ""
                    )
                }
            }
            updateSignInOutcome(isChecking: false)
        } catch {
            let msg = Self.localizedStoreError(error)
            proCheckFailedUID = uid
            proCheckFailedMessage = msg
            errorMessage = msg
            updateSignInOutcome(isChecking: false)
        }
    }

    func refresh(forceFetch: Bool = false, silent: Bool = false) async {
        refreshStarterAccess()
        guard !isBusy, isConfigured else { return }
        // Reload unverified email users on refresh so clicking the verification link exits the loop automatically.
        if let user = Auth.auth().currentUser, needsEmailVerification {
            try? await user.reload()
            if user.isEmailVerified {
                _ = try? await user.getIDToken(forcingRefresh: true)
                providerIDs = Set(user.providerData.map(\.providerID))
                email = user.email ?? ""
                emailVerified = true
                identityChanged(user, retry: true)
                await identityTask?.value
                updateSignInOutcome(isChecking: false)
            } else {
                return
            }
        }
        if forceFetch, !silent, case .signedInProCheckFailed = signInOutcome {
            errorMessage = nil
            shouldReportSignInOutcome = true
            signInOutcome = .checking
        }
        await preparePurchaseIdentity()
        guard let uid = currentPurchaseUID else {
            if forceFetch && !silent && shouldReportSignInOutcome {
                updateSignInOutcome(isChecking: false)
            }
            return
        }
        do {
            let info: CustomerInfo
            if Self.shouldSyncPurchasesAfterLogin(
                pendingAnonymousRestore: UserDefaults.standard.bool(forKey: Self.pendingAnonymousSyncKey)
            ) {
                info = try await Purchases.shared.syncPurchases()
                UserDefaults.standard.removeObject(forKey: Self.pendingAnonymousSyncKey)
                pendingAnonymousRestoreFound = false
            } else {
                let policy: CacheFetchPolicy = forceFetch ? .fetchCurrent : .cachedOrFetched
                info = try await Purchases.shared.customerInfo(fetchPolicy: policy)
            }
            if currentPurchaseUID == uid {
                proCheckFailedUID = nil
                proCheckFailedMessage = nil
                confirmedProCheckUID = uid
                if forceFetch { errorMessage = nil }
                apply(info)
                updateSignInOutcome(isChecking: false)
            }
        } catch {
            let msg = Self.localizedStoreError(error)
            if currentPurchaseUID == uid && !hasProAccess {
                proCheckFailedUID = uid
                proCheckFailedMessage = msg
            }
            if !silent { errorMessage = msg }
            if forceFetch && shouldReportSignInOutcome {
                updateSignInOutcome(isChecking: false)
            }
        }
    }

    private func preparePurchaseIdentity() async {
        await identityTask?.value
        if isConfigured, Auth.auth().currentUser == nil, purchasesConfigured, !Purchases.shared.isAnonymous {
            _ = try? await Purchases.shared.logOut()
        }
        if currentPurchaseUID == nil, isConfigured, sdkKey.hasPrefix("appl_"),
           let user = Auth.auth().currentUser, verifiedIdentity(user) {
            identityChanged(user, retry: true)
            await identityTask?.value
        }
    }

    private var currentPurchaseUID: String? {
        guard purchasesConfigured, isConfigured, let user = Auth.auth().currentUser,
              verifiedIdentity(user) else { return nil }
        let uid = user.uid
        guard purchaseUID == uid, Purchases.shared.appUserID == uid else { return nil }
        return uid
    }

    private var displayedUID: String?
    /// Clears cached Pro identity and recomputes starter remaining days synchronously before any async logOut.
    func resetIdentityStateSynchronously(now: Date = .now) {
        savedGoal = nil
        customerInfoTask?.cancel()
        customerInfoTask = nil
        proExpiryTask?.cancel()
        proExpiryTask = nil
        purchaseGeneration = UUID()
        proUID = nil
        proExpirationDate = nil
        confirmedProCheckUID = nil
        proCheckFailedUID = nil
        proCheckFailedMessage = nil
        isPro = false
        isLifetimePro = false
        packages = []
        eligibility = [:]
        purchaseUID = nil
        refreshStarterAccess(now: now)
    }

    private func identityChanged(_ user: FirebaseAuth.User?, retry: Bool = false) {
        guard Auth.auth().currentUser?.uid == user?.uid else { return }
        providerIDs = Set(user?.providerData.map(\.providerID) ?? [])
        email = user?.email ?? ""
        emailVerified = user?.isEmailVerified ?? false
        guard retry || displayedUID != user?.uid || identityTask == nil else { return }
        let uid = user?.uid
        let isVerifiedUser = user.map(verifiedIdentity) ?? false
        let keepingSameVerifiedIdentity = Self.shouldPreserveIdentity(
            displayedUID: displayedUID,
            purchaseUID: purchaseUID,
            nextUID: uid,
            isVerified: isVerifiedUser,
            purchasesConfigured: purchasesConfigured,
            storeUserID: Purchases.isConfigured ? Purchases.shared.appUserID : ""
        )
        displayedUID = uid
        isSignedIn = user != nil
        accountName = user == nil ? "" : (user?.displayName ?? user?.email ?? NSLocalizedString("Account", comment: ""))
        if !keepingSameVerifiedIdentity {
            resetIdentityStateSynchronously()
        }
        let previous = identityTask
        identityTask = Task { [weak self] in
            await previous?.value
            guard let self else { return }
            if let uid, let user, self.verifiedIdentity(user) {
                if !self.purchasesConfigured, self.sdkKey.hasPrefix("appl_") {
                    if !Purchases.isConfigured { Purchases.configure(withAPIKey: self.sdkKey, appUserID: uid) }
                    self.purchasesConfigured = true
                }
                if self.purchasesConfigured {
                    do {
                        var info: CustomerInfo
                        if self.purchaseUID == uid && Purchases.shared.appUserID == uid {
                            info = try await Purchases.shared.customerInfo(fetchPolicy: .fetchCurrent)
                        } else {
                            info = try await Purchases.shared.logIn(uid).customerInfo
                        }
                        if Self.shouldSyncPurchasesAfterLogin(
                            pendingAnonymousRestore: UserDefaults.standard.bool(forKey: Self.pendingAnonymousSyncKey)
                        ) {
                            info = try await Purchases.shared.syncPurchases()
                            UserDefaults.standard.removeObject(forKey: Self.pendingAnonymousSyncKey)
                            self.pendingAnonymousRestoreFound = false
                        }
                        if Auth.auth().currentUser?.uid == uid {
                            self.purchaseUID = uid
                            self.proCheckFailedUID = nil
                            self.proCheckFailedMessage = nil
                            self.confirmedProCheckUID = uid
                            self.apply(info)
                            if self.customerInfoTask == nil {
                                self.observeCustomerInfo(for: uid)
                            }
                        }
                    } catch {
                        // Preserve valid cached entitlement for the same verified user while offline.
                        if Auth.auth().currentUser?.uid == uid && !self.hasProAccess {
                            let storeMessage = Self.localizedStoreError(error)
                            self.proCheckFailedUID = uid
                            self.proCheckFailedMessage = storeMessage
                            self.errorMessage = storeMessage
                        }
                    }
                }
                // Load optional Firestore goal & starter anchor best-effort outside identityTask error surface.
                Task { [weak self] in
                    guard let self else { return }
                    guard let profile = try? await Firestore.firestore().collection("users").document(uid).getDocument() else { return }
                    guard Auth.auth().currentUser?.uid == uid else { return }
                    let data = profile.data()
                    let remoteGoal = data?["goal"] as? String
                    self.savedGoal = remoteGoal
                    let remoteMs = (data?["starterStartedAt"] as? NSNumber)?.int64Value
                    let remoteDate = remoteMs.flatMap { $0 > 0 ? Date(timeIntervalSince1970: TimeInterval($0) / 1000.0) : nil }
                    let localDate = StarterAccessPolicy.ensureStarted(defaults: self.starterDefaults)
                    let mergedDate = StarterAccessPolicy.mergeAnchorDate(
                        local: localDate,
                        remote: remoteDate,
                        defaults: self.starterDefaults
                    )
                    self.refreshStarterAccess()
                    let shouldWriteBack = remoteDate == nil || mergedDate < (remoteDate ?? .distantFuture)
                    if shouldWriteBack {
                        let resolvedGoal = self.resolvedValidGoal(remoteGoal)
                        let anchorMs = Int64(mergedDate.timeIntervalSince1970 * 1000)
                        try? await Firestore.firestore().collection("users").document(uid).setData([
                            "goal": resolvedGoal,
                            "starterStartedAt": anchorMs,
                            "updatedAt": FieldValue.serverTimestamp()
                        ], merge: true)
                    }
                }
            } else if self.purchasesConfigured, !Purchases.shared.isAnonymous {
                _ = try? await Purchases.shared.logOut()
            }
            self.refreshStarterAccess()
        }
    }

    private func observeCustomerInfo(for uid: String) {
        customerInfoTask?.cancel()
        let generation = purchaseGeneration
        let stream = Purchases.shared.customerInfoStream
        customerInfoTask = Task { [weak self] in
            for await _ in stream {
                guard !Task.isCancelled, self?.purchaseGeneration == generation,
                      self?.currentPurchaseUID == uid else { return }
                // Stream values have no account ID and may contain the previous identity's
                // buffered result. Read the SDK's current account instead of applying the event.
                guard let info = try? await Purchases.shared.customerInfo(),
                      !Task.isCancelled, self?.purchaseGeneration == generation,
                      self?.currentPurchaseUID == uid else { continue }
                self?.apply(info)
            }
        }
    }

    private func apply(_ info: CustomerInfo, isCached: Bool = false) {
        guard let uid = currentPurchaseUID else { return }
        proExpiryTask?.cancel()
        // Only fresh network responses adjust clock skew; stale cached requestDate must never extend expired trials.
        if let offset = Self.resolvedClockOffset(requestDate: info.requestDate, now: Date(), isCached: isCached) {
            serverClockOffset = offset
        }
        // Not activeInCurrentEnvironment: RevenueCat guesses sandbox from the receipt path, which recent iOS
        // releases no longer expose, so App Review's sandbox purchases were filtered out (2.1 rejection).
        let entitlement = info.entitlements.active[entitlementID]
        proUID = uid
        proExpirationDate = entitlement?.expirationDate
        isPro = Self.proAccessIsValid(
            signedIn: isSignedIn, currentUID: uid, entitlementUID: proUID,
            // Purchases.configure runs without a verification mode, so a genuine entitlement reads
            // .notRequested and isVerified is always false. Only a failed signature is rejected.
            verifiedActive: info.entitlements.verification != .failed && entitlement != nil,
            expirationDate: proExpirationDate, now: Date().addingTimeInterval(serverClockOffset))
        isLifetimePro = isPro && (
            entitlement?.expirationDate == nil
            || entitlement?.store == .promotional
            || entitlement?.productIdentifier == Self.lifetimeProductID
        )
        if isPro && entitlement?.periodType != .trial {
            ProTrialReminder.cancel()
        }
        refreshStarterAccess()
        guard isPro, let expiry = proExpirationDate else { return }
        let generation = purchaseGeneration
        let waitSeconds = max(0, expiry.timeIntervalSince(Date().addingTimeInterval(serverClockOffset)))
        proExpiryTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(waitSeconds)) }
            catch { return }
            guard let self, self.purchaseGeneration == generation, self.currentPurchaseUID == uid else { return }
            self.isPro = self.hasProAccess
            await self.refresh(forceFetch: true, silent: true)
        }
    }

    nonisolated static func localizedAuthError(_ error: Error) -> String {
        if error is AccountError { return error.localizedDescription }
        let nsError = error as NSError
        if nsError.domain == AuthErrorDomain {
            switch AuthErrorCode(rawValue: nsError.code) {
            case .accountExistsWithDifferentCredential, .credentialAlreadyInUse, .emailAlreadyInUse:
                return NSLocalizedString("This sign-in method may belong to an existing account. Sign in using its original method, then link another method in Account & plan. Accounts and purchases are not merged automatically.", comment: "")
            case .invalidEmail:
                return NSLocalizedString("Enter a valid email address.", comment: "")
            case .wrongPassword, .invalidCredential:
                return NSLocalizedString("Incorrect email or password. Please try again.", comment: "")
            case .userNotFound:
                return NSLocalizedString("No account was found for that email address.", comment: "")
            case .userDisabled:
                return NSLocalizedString("This account has been disabled.", comment: "")
            case .weakPassword:
                return NSLocalizedString("Use a password with at least 8 characters.", comment: "")
            case .tooManyRequests:
                return NSLocalizedString("Too many attempts. Wait a moment and try again.", comment: "")
            case .networkError:
                return NSLocalizedString("Network error. Check your connection and try again.", comment: "")
            case .requiresRecentLogin:
                return NSLocalizedString("Please sign in again to continue.", comment: "")
            default:
                return NSLocalizedString("Sign-in failed. Please try again.", comment: "")
            }
        }
        if nsError.domain == kGIDSignInErrorDomain {
            return NSLocalizedString("Google sign-in couldn't be completed. Please try again.", comment: "")
        }
        if error is ASAuthorizationError {
            return NSLocalizedString("Apple sign-in couldn't be completed. Please try again.", comment: "")
        }
        if error is URLError || nsError.domain == NSURLErrorDomain {
            return NSLocalizedString("Network error. Check your connection and try again.", comment: "")
        }
        return NSLocalizedString("We could not complete that request. Please try again.", comment: "")
    }

    nonisolated static func localizedStoreError(_ error: Error) -> String {
        if error is AccountError { return error.localizedDescription }
        if let rcError = error as? ErrorCode {
            switch rcError {
            case .networkError, .offlineConnectionError:
                return NSLocalizedString("Network error. Check your connection and try again.", comment: "")
            case .purchaseNotAllowedError:
                return NSLocalizedString("Purchases are not allowed on this device.", comment: "")
            case .purchaseInvalidError:
                return NSLocalizedString("Purchase could not be verified. Please try again.", comment: "")
            case .productNotAvailableForPurchaseError:
                return NSLocalizedString("This plan isn't available right now.", comment: "")
            case .paymentPendingError:
                return NSLocalizedString("Purchase pending approval.", comment: "")
            case .storeProblemError:
                return NSLocalizedString("Couldn't reach the App Store. Please try again.", comment: "")
            case .receiptAlreadyInUseError, .productAlreadyPurchasedError:
                return NSLocalizedString("This subscription is already linked to another account. Restore purchases on the original account.", comment: "")
            default:
                return NSLocalizedString("Subscription service is unavailable right now. Please try again.", comment: "")
            }
        }
        if error is URLError || (error as NSError).domain == NSURLErrorDomain {
            return NSLocalizedString("Network error. Check your connection and try again.", comment: "")
        }
        return NSLocalizedString("Subscription service is unavailable right now. Please try again.", comment: "")
    }

    private enum AccountError: LocalizedError {
        case unavailable, invalidIdentity, verifyEmail, invalidEmail, invalidPassword, appleDeletionRequired
        var errorDescription: String? {
            switch self {
            case .unavailable: NSLocalizedString("This service is unavailable right now. Please try again later.", comment: "")
            case .invalidIdentity: NSLocalizedString("We could not verify this account. Please try again.", comment: "")
            case .verifyEmail: NSLocalizedString("Verify your email before saving account changes or making purchases.", comment: "")
            case .invalidEmail: NSLocalizedString("Enter a valid email address.", comment: "")
            case .invalidPassword: NSLocalizedString("Use a password with at least 8 characters.", comment: "")
            case .appleDeletionRequired: NSLocalizedString("Confirm with Apple to delete this linked account and revoke Apple access.", comment: "")
            }
        }
    }
}
