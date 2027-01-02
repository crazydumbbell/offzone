import AuthenticationServices
import RevenueCat
import GoogleSignInSwift
import SwiftUI

enum AccountViewPolicy {
    static func showsSignInMethods(hasProAccess: Bool, signInExpanded: Bool) -> Bool {
        !hasProAccess || signInExpanded
    }

    static func showsAccountStatusMessage(_ statusMessage: String?, matching restoreStatusMessage: String?) -> Bool {
        guard let statusMessage, !statusMessage.isEmpty else { return false }
        return statusMessage != restoreStatusMessage
    }

    static func showsManageSubscriptionOnOverview(hasProAccess: Bool, isLifetimePro: Bool = false) -> Bool {
        hasProAccess && !isLifetimePro
    }

    static func showsUpgradeOnOverview(hasProAccess: Bool, starterRemainingDays: Int) -> Bool {
        !hasProAccess
    }

    static func showsSignInButtonOnOverview(isSignedIn: Bool, isConfigured: Bool, hasProAccess: Bool) -> Bool {
        !isSignedIn && isConfigured && !hasProAccess
    }

    static func showsRestorePurchases(needsEmailVerification: Bool, offersEnabled: Bool, purchasesConfigured: Bool) -> Bool {
        !needsEmailVerification && (purchasesConfigured || offersEnabled)
    }

    static func shouldAutoDismissAccountSheet(hasProAccess: Bool, startedInManage: Bool) -> Bool {
        hasProAccess && startedInManage
    }

    static func showsSignInOutcomeBanner(_ outcome: AccountSignInOutcome) -> Bool {
        switch outcome {
        case .none: return false
        case .checking, .proRestored, .signedInNoPro, .signedInProCheckFailed, .error: return true
        }
    }

    static func showsInlineError(_ error: String, outcome: AccountSignInOutcome) -> Bool {
        switch outcome {
        case .error(let shown):
            return shown != error
        case .signedInProCheckFailed(_, let shown):
            return shown != error
        case .checking:
            return false
        case .none, .proRestored, .signedInNoPro:
            return true
        }
    }

    static func subscriptionStatusKey(hasProAccess: Bool, isLifetimePro: Bool = false) -> String {
        if hasProAccess {
            return isLifetimePro ? "pro_lifetime_sub" : "Your Pro subscription is active."
        }
        return "No active subscription."
    }

    static func showsJournalLink(hasProAccess: Bool, hasLocalJournalFile: Bool) -> Bool {
        hasProAccess || hasLocalJournalFile
    }
}

private enum AccountRoute: Hashable {
    case manage
}

struct RoomAccountView: View {
    let goal: FocusGoal
    var startInManage = false
    var clearOutcomeOnDismiss = true
    var onUpgrade: (() -> Void)? = nil
    @EnvironmentObject private var account: AccountStore
    @Environment(\.dismiss) private var dismiss
    @State private var path: [AccountRoute]
    @State private var feedbackPresented = false

    init(goal: FocusGoal, startInManage: Bool = false, clearOutcomeOnDismiss: Bool = true, onUpgrade: (() -> Void)? = nil) {
        self.goal = goal
        self.startInManage = startInManage
        self.clearOutcomeOnDismiss = clearOutcomeOnDismiss
        self.onUpgrade = onUpgrade
        _path = State(initialValue: startInManage ? [.manage] : [])
    }

    private var overviewTitle: String {
        if account.hasProAccess {
            return account.isLifetimePro
                ? "\(roomString("Offzone Pro")) · \(roomString("pro_lifetime"))"
                : roomString("Offzone Pro")
        }
        if account.isStarterAccessActive { return roomString("starter_title") }
        return roomString("Account")
    }

    private var overviewStatus: String {
        if account.hasProAccess {
            return roomString(AccountViewPolicy.subscriptionStatusKey(hasProAccess: true, isLifetimePro: account.isLifetimePro))
        }
        if account.isStarterAccessActive {
            return account.starterRemainingDays == 1
                ? roomString("starter_days_left_one")
                : roomString("starter_days_left_many", account.starterRemainingDays)
        }
        return roomString(AccountViewPolicy.subscriptionStatusKey(hasProAccess: false))
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    RoomSpirit(state: .welcome)
                        .frame(height: 124)
                        .frame(maxWidth: .infinity)
                        .editorialPanel(Color.roomAccentSoft, cornerRadius: 18)
                    VStack(alignment: .leading, spacing: 8) {
                        Text(overviewTitle)
                            .font(.suit(.largeTitle, weight: .bold))
                        Text(overviewStatus)
                            .font(.suit(.body))
                            .foregroundStyle(Color.roomInkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("account.subscriptionStatus")
                    }
                    AccountSignInOutcomeBanner(
                        outcome: account.signInOutcome,
                        onSeePlans: onUpgrade,
                        onRetry: { Task { await account.refresh(forceFetch: true) } }
                    )
                    if AccountViewPolicy.showsManageSubscriptionOnOverview(
                        hasProAccess: account.hasProAccess,
                        isLifetimePro: account.isLifetimePro
                    ) {
                        Link(destination: URL(string: "https://apps.apple.com/account/subscriptions")!) {
                            Text("Manage subscription")
                                .font(.suit(.headline, weight: .bold))
                                .foregroundStyle(Color.roomOnAccent)
                                .padding(.horizontal, 24).padding(.vertical, 14)
                                .frame(maxWidth: .infinity, minHeight: 54)
                                .background {
                                    ZStack {
                                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                                            .fill(Color.roomAccentLip)
                                            .offset(y: 4)
                                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                                            .fill(Color.roomAccent)
                                    }
                                }
                                .padding(.bottom, 4)
                        }
                        .accessibilityIdentifier("account.manageSubscription")
                    } else if AccountViewPolicy.showsUpgradeOnOverview(
                        hasProAccess: account.hasProAccess,
                        starterRemainingDays: account.starterRemainingDays
                    ), let onUpgrade {
                        Button(roomString("pro_see_plans"), action: onUpgrade)
                            .roomPrimaryAction()
                            .accessibilityIdentifier("account.seeProPlans")
                    }
                    if AccountViewPolicy.showsSignInButtonOnOverview(
                        isSignedIn: account.isSignedIn,
                        isConfigured: account.isConfigured,
                        hasProAccess: account.hasProAccess
                    ) {
                        if onUpgrade == nil {
                            Button(roomString("Sign in to Offzone")) {
                                path.append(.manage)
                            }
                            .roomPrimaryAction()
                            .accessibilityIdentifier("account.overviewSignIn")
                        } else {
                            Button(roomString("Sign in to Offzone")) {
                                path.append(.manage)
                            }
                            .roomSecondaryAction()
                            .accessibilityIdentifier("account.overviewSignIn")
                        }
                    }
                    Button {
                        feedbackPresented = true
                    } label: {
                        Label(roomString("feedback_open"), systemImage: "bubble.left.and.text.bubble.right")
                    }
                    .roomSecondaryAction()
                    .accessibilityIdentifier("account.feedback")
                    NavigationLink(value: AccountRoute.manage) {
                        HStack(spacing: 6) {
                            Text("Manage account")
                            Image(systemName: "chevron.right")
                                .font(.suit(.caption, weight: .semibold))
                                .accessibilityHidden(true)
                        }
                        .font(.suit(.subheadline, weight: .medium))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("account.manageAccount")
                }
                .font(.suit(.body)).foregroundStyle(Color.roomInk)
                .padding(24).frame(maxWidth: 560, alignment: .leading).frame(maxWidth: .infinity)
            }
            .background(Color.roomCanvas)
            .navigationTitle("Account & plan").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .navigationDestination(for: AccountRoute.self) { _ in
                AccountManageView(goal: goal, onUpgrade: onUpgrade, dismissSheet: { dismiss() })
            }
            .sheet(isPresented: $feedbackPresented) {
                FeedbackView().presentationCornerRadius(24)
            }
        }
        .tint(Color.roomAction)
        .task {
            await account.refresh(forceFetch: true, silent: true)
            await account.loadOfferings()
        }
        .onDisappear {
            if clearOutcomeOnDismiss {
                account.clearSignInOutcome()
            }
        }
    }
}

struct GoogleGMark: View {
    var size: CGFloat = 18

    var body: some View {
        Canvas { context, canvasSize in
            let w = canvasSize.width
            let h = canvasSize.height
            let s = min(w, h) / 24.0
            let tx = (w - 24 * s) / 2
            let ty = (h - 24 * s) / 2
            context.translateBy(x: tx, y: ty)
            context.scaleBy(x: s, y: s)

            // Blue bar & lower-right arc
            var blue = Path()
            blue.move(to: CGPoint(x: 22.56, y: 12.25))
            blue.addCurve(to: CGPoint(x: 22.36, y: 10), control1: CGPoint(x: 22.56, y: 11.47), control2: CGPoint(x: 22.49, y: 10.72))
            blue.addLine(to: CGPoint(x: 12, y: 10))
            blue.addLine(to: CGPoint(x: 12, y: 14.26))
            blue.addLine(to: CGPoint(x: 17.92, y: 14.26))
            blue.addCurve(to: CGPoint(x: 15.71, y: 17.57), control1: CGPoint(x: 17.66, y: 15.63), control2: CGPoint(x: 16.88, y: 16.79))
            blue.addLine(to: CGPoint(x: 15.71, y: 20.34))
            blue.addLine(to: CGPoint(x: 19.28, y: 20.34))
            blue.addCurve(to: CGPoint(x: 22.56, y: 12.25), control1: CGPoint(x: 21.36, y: 18.42), control2: CGPoint(x: 22.56, y: 15.6))
            blue.closeSubpath()
            context.fill(blue, with: .color(Color(red: 0x42/255.0, green: 0x85/255.0, blue: 0xF4/255.0)))

            // Green bottom arc
            var green = Path()
            green.move(to: CGPoint(x: 12, y: 23))
            green.addCurve(to: CGPoint(x: 19.28, y: 20.34), control1: CGPoint(x: 14.97, y: 23), control2: CGPoint(x: 17.46, y: 22.02))
            green.addLine(to: CGPoint(x: 15.71, y: 17.57))
            green.addCurve(to: CGPoint(x: 12, y: 19), control1: CGPoint(x: 14.73, y: 18.23), control2: CGPoint(x: 13.48, y: 18.63))
            green.addCurve(to: CGPoint(x: 5.84, y: 14.09), control1: CGPoint(x: 9.14, y: 19), control2: CGPoint(x: 6.71, y: 16.69))
            green.addLine(to: CGPoint(x: 2.18, y: 16.93))
            green.addCurve(to: CGPoint(x: 12, y: 23), control1: CGPoint(x: 3.99, y: 20.53), control2: CGPoint(x: 7.7, y: 23))
            green.closeSubpath()
            context.fill(green, with: .color(Color(red: 0x34/255.0, green: 0xA8/255.0, blue: 0x53/255.0)))

            // Yellow left arc
            var yellow = Path()
            yellow.move(to: CGPoint(x: 5.84, y: 14.09))
            yellow.addCurve(to: CGPoint(x: 5.49, y: 12), control1: CGPoint(x: 5.62, y: 13.43), control2: CGPoint(x: 5.49, y: 12.73))
            yellow.addCurve(to: CGPoint(x: 5.84, y: 9.91), control1: CGPoint(x: 5.49, y: 11.27), control2: CGPoint(x: 5.62, y: 10.57))
            yellow.addLine(to: CGPoint(x: 2.18, y: 7.07))
            yellow.addCurve(to: CGPoint(x: 1, y: 12), control1: CGPoint(x: 1.43, y: 8.55), control2: CGPoint(x: 1, y: 10.22))
            yellow.addCurve(to: CGPoint(x: 2.18, y: 16.93), control1: CGPoint(x: 1, y: 13.78), control2: CGPoint(x: 1.43, y: 15.45))
            yellow.closeSubpath()
            context.fill(yellow, with: .color(Color(red: 0xFB/255.0, green: 0xBC/255.0, blue: 0x05/255.0)))

            // Red top arc
            var red = Path()
            red.move(to: CGPoint(x: 12, y: 5.38))
            red.addCurve(to: CGPoint(x: 16.21, y: 7.02), control1: CGPoint(x: 13.62, y: 5.38), control2: CGPoint(x: 15.06, y: 5.94))
            red.addLine(to: CGPoint(x: 19.36, y: 3.87))
            red.addCurve(to: CGPoint(x: 12, y: 1), control1: CGPoint(x: 17.45, y: 2.09), control2: CGPoint(x: 14.97, y: 1))
            red.addCurve(to: CGPoint(x: 2.18, y: 7.07), control1: CGPoint(x: 7.7, y: 1), control2: CGPoint(x: 3.99, y: 3.47))
            red.addLine(to: CGPoint(x: 5.84, y: 9.91))
            red.addCurve(to: CGPoint(x: 12, y: 5.38), control1: CGPoint(x: 6.71, y: 7.31), control2: CGPoint(x: 9.14, y: 5.38))
            red.closeSubpath()
            context.fill(red, with: .color(Color(red: 0xEA/255.0, green: 0x43/255.0, blue: 0x35/255.0)))
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

struct AccountSignInOutcomeBanner: View {
    let outcome: AccountSignInOutcome
    var onSeePlans: (() -> Void)? = nil
    var onContinueFree: (() -> Void)? = nil
    var onRetry: (() -> Void)? = nil

    var body: some View {
        switch outcome {
        case .none:
            EmptyView()
        case .checking:
            HStack(spacing: 10) {
                ProgressView()
                Text(roomString("Please wait"))
                    .font(.suit(.subheadline, weight: .medium))
                    .foregroundStyle(Color.roomInkSecondary)
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .editorialPanel(Color.roomCard, cornerRadius: 16)
        case .proRestored:
            Label(roomString("pro_restored_banner"), systemImage: "checkmark.circle.fill")
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(Color.roomAccentInk)
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .editorialPanel(Color.roomAccentSoft, cornerRadius: 16, outlined: false)
                .accessibilityIdentifier("account.outcome.proRestored")
        case .signedInNoPro(let email):
            VStack(alignment: .leading, spacing: 10) {
                Label(roomString("sign_in_no_pro_banner", email), systemImage: "person.crop.circle.badge.exclamationmark")
                    .font(.suit(.subheadline, weight: .medium))
                    .foregroundStyle(Color.roomInk)
                    .fixedSize(horizontal: false, vertical: true)
                if onSeePlans != nil || onContinueFree != nil {
                    HStack(spacing: 12) {
                        if let onSeePlans {
                            Button(roomString("pro_see_plans"), action: onSeePlans)
                                .font(.suit(.subheadline, weight: .bold))
                                .foregroundStyle(Color.roomAccent)
                                .frame(minHeight: 44)
                        }
                        if let onContinueFree {
                            Button(roomString("continue_free_basics"), action: onContinueFree)
                                .font(.suit(.subheadline, weight: .semibold))
                                .foregroundStyle(Color.roomInkSecondary)
                                .frame(minHeight: 44)
                        }
                    }
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("account.outcome.noPro")
        case .signedInProCheckFailed(let email, let message):
            VStack(alignment: .leading, spacing: 8) {
                Label(roomString("pro_check_failed_title"), systemImage: "wifi.exclamationmark")
                    .font(.suit(.subheadline, weight: .bold))
                    .foregroundStyle(Color.roomWarning)
                    .fixedSize(horizontal: false, vertical: true)
                Text(roomString("sign_in_pro_check_failed_banner", email, message))
                    .font(.suit(.footnote))
                    .foregroundStyle(Color.roomInkSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                if let onRetry {
                    Button(roomString("Try again"), action: onRetry)
                        .font(.suit(.subheadline, weight: .bold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("account.outcome.retry")
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("account.outcome.proCheckFailed")
        case .error(let message):
            Label(message, systemImage: "exclamationmark.triangle.fill")
                .font(.suit(.subheadline, weight: .medium))
                .foregroundStyle(Color.roomWarning)
                .fixedSize(horizontal: false, vertical: true)
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
                .accessibilityIdentifier("account.outcome.error")
        }
    }
}

private struct AccountManageView: View {
    let goal: FocusGoal
    var onUpgrade: (() -> Void)? = nil
    let dismissSheet: () -> Void
    @EnvironmentObject private var account: AccountStore
    @Environment(\.colorScheme) private var colorScheme
    @State private var deleting = false
    @State private var journalPresented = false
    @State private var restored = false
    @State private var signInExpanded = false
    @State private var emailFlow: EmailAccountFlow?

    private var restoreStatusMessage: String? {
        guard account.isSignedIn, !account.needsEmailVerification, restored else { return nil }
        return account.hasProAccess
            ? roomString(AccountViewPolicy.subscriptionStatusKey(hasProAccess: true, isLifetimePro: account.isLifetimePro))
            : roomString("No active Pro subscription was found.")
    }

    private var showsJournalLink: Bool {
        AccountViewPolicy.showsJournalLink(
            hasProAccess: account.hasAppAccess,
            hasLocalJournalFile: FileManager.default.fileExists(atPath: ProJournalStore.defaultURL.path)
        )
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                if showsJournalLink {
                    Button { journalPresented = true } label: {
                        Label("Plan & reflect", systemImage: "book.closed")
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("account.manage.journal")
                    Divider().overlay(Color.roomLine)
                }
                AccountSignInOutcomeBanner(
                    outcome: account.signInOutcome,
                    onSeePlans: onUpgrade ?? { dismissSheet() },
                    onRetry: { Task { await account.refresh(forceFetch: true) } }
                )
                if account.isSignedIn {
                    Label(account.accountName, systemImage: "person.crop.circle.fill")
                        .font(.suit(.headline))
                    if AccountViewPolicy.showsRestorePurchases(
                        needsEmailVerification: account.needsEmailVerification,
                        offersEnabled: account.offersEnabled,
                        purchasesConfigured: account.purchasesConfigured
                    ) {
                        Button("Restore purchases") {
                            Task { await account.restorePurchases(); restored = account.errorMessage == nil }
                        }.frame(minHeight: 44).disabled(account.isBusy)
                        if let restoreStatusMessage {
                            Text(restoreStatusMessage)
                                .font(.suit(.subheadline))
                        }
                    }
                    if account.providerIDs.contains("password") && !account.emailVerified {
                        Text(account.needsEmailVerification
                             ? roomString("Verify your email to manage your account and purchases.")
                             : roomString("Verify your linked email address.")).font(.suit(.subheadline))
                        Button("Resend verification email") { Task { await account.sendEmailVerification() } }
                            .frame(minHeight: 44).disabled(account.isBusy)
                        Button("I verified my email") { Task { await account.reloadEmailVerification() } }
                            .frame(minHeight: 44).disabled(account.isBusy)
                    }
                    if !account.needsEmailVerification {
                        DisclosureGroup("Linked sign-in methods") {
                            Text("Link another sign-in method to keep this account and its purchases.")
                                .font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary).padding(.vertical, 8)
                            if account.providerIDs.contains("apple.com") {
                                Label("Apple linked", systemImage: "checkmark")
                            } else {
                                appleButton(deleting: false, linking: true)
                            }
                            if account.providerIDs.contains("google.com") {
                                Label("Google linked", systemImage: "checkmark")
                            } else if account.googleSignInConfigured {
                                unifiedGoogleButton(linking: true)
                            }
                            if account.providerIDs.contains("password") {
                                Label("Email linked", systemImage: "checkmark")
                                Button("Reset password") { Task { await account.sendPasswordReset(email: account.email) } }
                                    .frame(minHeight: 44).disabled(account.isBusy)
                            } else {
                                Button("Link email and password") { emailFlow = .link }
                                    .frame(minHeight: 44).disabled(account.isBusy)
                            }
                        }
                    }
                    Button("Sign out") { Task { await account.signOut() } }
                        .frame(minHeight: 44).disabled(account.isBusy)
                    if deleting {
                        Text("Delete your account? Your local rules stay here. Deleting an account does not cancel an App Store subscription.")
                            .font(.suit(.subheadline))
                        Link("Manage subscription", destination: URL(string: "https://apps.apple.com/account/subscriptions")!)
                            .foregroundStyle(Color.roomAccent).frame(minHeight: 44)
                        if account.providerIDs.contains("apple.com") {
                            Text("Confirm with Apple to delete your account.").font(.suit(.headline))
                            appleButton(deleting: true)
                        } else if account.providerIDs.contains("google.com") {
                            Text("Confirm with Google to delete your account.").font(.suit(.headline))
                            unifiedGoogleButton(deleting: true)
                        } else if account.providerIDs.contains("password") {
                            Button("Confirm with password") { emailFlow = .delete }
                                .frame(minHeight: 44).disabled(account.isBusy)
                        }
                        Button("Keep account") { deleting = false }.frame(minHeight: 44)
                    } else {
                        Button("Delete account", role: .destructive) { deleting = true }
                            .frame(minHeight: 44).disabled(account.isBusy)
                    }
                } else if account.isConfigured {
                    if AccountViewPolicy.showsSignInMethods(hasProAccess: account.hasProAccess, signInExpanded: signInExpanded) {
                        Text("Sign in to Offzone")
                            .font(.suit(.title2, weight: .bold))
                        Text("Sign in to manage your subscription and restore purchases across devices.")
                        VStack(spacing: 12) {
                            appleButton(deleting: false)
                            if account.googleSignInConfigured {
                                unifiedGoogleButton()
                            }
                            Button {
                                emailFlow = .signIn
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: "envelope.fill")
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(Color.roomInk)
                                        .accessibilityHidden(true)
                                    Text(roomString("Continue with email"))
                                        .font(.system(size: 17, weight: .semibold))
                                        .foregroundStyle(Color.roomInk)
                                }
                                .frame(maxWidth: .infinity, minHeight: 50, maxHeight: 50)
                                .background(Color.roomCard, in: RoundedRectangle(cornerRadius: 14))
                                .overlay {
                                    RoundedRectangle(cornerRadius: 14)
                                        .strokeBorder(Color.roomOutline, lineWidth: 1)
                                }
                            }
                            .buttonStyle(TactileButtonStyle())
                            .disabled(account.isBusy)
                        }
                        VStack(alignment: .leading, spacing: 10) {
                            Label(roomString("account_benefit_sync"), systemImage: "arrow.triangle.2.circlepath")
                                .font(.suit(.subheadline, weight: .medium))
                                .foregroundStyle(Color.roomInkSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                            Label(roomString("account_benefit_privacy"), systemImage: "lock.shield")
                                .font(.suit(.subheadline, weight: .medium))
                                .foregroundStyle(Color.roomInkSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .editorialPanel(Color.roomCard, cornerRadius: 16)
                    } else {
                        Button("Sign in to Offzone") {
                            signInExpanded = true
                        }
                        .roomSecondaryAction()
                        .disabled(account.isBusy)
                        .accessibilityIdentifier("account.expandSignIn")
                    }
                } else {
                    Text("Account sign-in isn’t available right now.")
                        .foregroundStyle(Color.roomInkSecondary)
                }
                if account.isBusy { ProgressView().frame(maxWidth: .infinity).accessibilityLabel("Please wait") }
                if AccountViewPolicy.showsAccountStatusMessage(account.statusMessage, matching: restoreStatusMessage),
                   let message = account.statusMessage {
                    Text(message).font(.suit(.subheadline)).accessibilityAddTraits(.updatesFrequently)
                }
                if let error = account.errorMessage,
                   AccountViewPolicy.showsInlineError(error, outcome: account.signInOutcome) {
                    Text(error).foregroundStyle(Color.roomWarning).font(.suit(.subheadline))
                }
                Divider().overlay(Color.roomLine)
                HStack(spacing: 20) {
                    if let terms = account.termsURL {
                        Link("Terms of use", destination: terms).foregroundStyle(Color.roomAccent).frame(minHeight: 44)
                    }
                    if let privacy = account.privacyURL {
                        Link("Privacy policy", destination: privacy).foregroundStyle(Color.roomAccent).frame(minHeight: 44)
                    }
                }
            }
            .font(.suit(.body)).foregroundStyle(Color.roomInk).roomTextActions()
            .padding(.horizontal, 24).padding(.vertical, 20).frame(maxWidth: 560, alignment: .leading).frame(maxWidth: .infinity)
        }
        .background(Color.roomCanvas)
        .navigationTitle("Manage account").navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismissSheet() } } }
        .sheet(item: $emailFlow) { EmailAccountView(mode: $0).presentationCornerRadius(24) }
        .sheet(isPresented: $journalPresented) {
            NavigationStack {
                ProJournalView(goal: goal)
            }
            .presentationCornerRadius(24)
        }
        .onChange(of: account.isSignedIn) { _, _ in
            deleting = false; restored = false; signInExpanded = false
        }
    }

    private func appleButton(deleting: Bool, linking: Bool = false) -> some View {
        SignInWithAppleButton(.continue) { request in
            account.prepareAppleRequest(request, deleting: deleting, linking: linking)
        } onCompletion: { result in
            Task { await account.completeAppleSignIn(result) }
        }
        .signInWithAppleButtonStyle(colorScheme == .dark ? .white : .black)
        .frame(maxWidth: .infinity, minHeight: 50, maxHeight: 50)
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .disabled(account.isBusy)
    }

    private func unifiedGoogleButton(deleting: Bool = false, linking: Bool = false) -> some View {
        Button {
            Task {
                if deleting {
                    await account.deleteAccountWithGoogle()
                } else {
                    await account.signInWithGoogle(linking: linking)
                }
            }
        } label: {
            HStack(spacing: 8) {
                GoogleGMark(size: 18)
                Text(roomString("Sign in with Google"))
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(Color.roomInk)
            }
            .frame(maxWidth: .infinity, minHeight: 50, maxHeight: 50)
            .background(Color.roomCard, in: RoundedRectangle(cornerRadius: 14))
            .overlay {
                RoundedRectangle(cornerRadius: 14)
                    .strokeBorder(Color.roomOutline, lineWidth: 1)
            }
        }
        .buttonStyle(TactileButtonStyle())
        .disabled(account.isBusy)
    }
}

struct FeedbackView: View {
    private enum Field { case message, contact }
    @EnvironmentObject private var account: AccountStore
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focusedField: Field?
    @State private var category: FeedbackCategory = .bug
    @State private var message = ""
    @State private var contact = ""
    @State private var sending = false
    @State private var sent = false
    @State private var error: String?

    private static let issuesURL = URL(string: "https://github.com/crazydumbbell/offzone/issues")!

    private var trimmedMessageCount: Int {
        message.trimmingCharacters(in: .whitespacesAndNewlines).count
    }

    private static func truncateScalars(_ value: String, maxScalars: Int) -> String {
        guard value.unicodeScalars.count > maxScalars else { return value }
        return String(value.unicodeScalars.prefix(maxScalars))
    }

    var body: some View {
        NavigationStack {
            Form {
                if sent {
                    Section {
                        VStack(alignment: .leading, spacing: 12) {
                            Text(roomString("feedback_sent_title"))
                                .font(.suit(.headline, weight: .bold))
                                .foregroundStyle(Color.roomInk)
                            Text(roomString("feedback_sent_body"))
                                .font(.suit(.body))
                                .foregroundStyle(Color.roomInkSecondary)
                        }
                        .padding(.vertical, 6)
                    }
                    .listRowBackground(Color.roomMint)
                } else {
                    Section {
                        Picker(roomString("feedback_category"), selection: $category) {
                            ForEach(FeedbackCategory.allCases) { item in
                                Text(roomString(item.titleKey)).tag(item)
                            }
                        }
                        .pickerStyle(.segmented)
                        .disabled(sending)
                        TextField(
                            roomString("feedback_placeholder"),
                            text: $message,
                            axis: .vertical
                        )
                        .focused($focusedField, equals: .message)
                        .lineLimit(4...8)
                        .disabled(sending)
                        .onChange(of: message) { _, value in
                            if value.unicodeScalars.count > FeedbackValidation.maxMessageLength {
                                message = Self.truncateScalars(value, maxScalars: FeedbackValidation.maxMessageLength)
                            }
                        }
                        if trimmedMessageCount > 0 && trimmedMessageCount < FeedbackValidation.minMessageLength {
                            Text(roomString("feedback_message_too_short"))
                                .font(.suit(.subheadline))
                                .foregroundStyle(Color.roomInkSecondary)
                        }
                        TextField(roomString("feedback_contact_placeholder"), text: $contact)
                            .focused($focusedField, equals: .contact)
                            .keyboardType(.emailAddress)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .disabled(sending)
                            .onChange(of: contact) { _, value in
                                if value.unicodeScalars.count > FeedbackValidation.maxContactLength {
                                    contact = Self.truncateScalars(value, maxScalars: FeedbackValidation.maxContactLength)
                                }
                            }
                    } footer: {
                        Text(roomString("feedback_privacy_note"))
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomInkSecondary)
                    }
                    .listRowBackground(Color.roomCard)

                    if let error {
                        Section {
                            Text(error)
                                .font(.suit(.subheadline))
                                .foregroundStyle(Color.roomWarning)
                        }
                        .listRowBackground(Color.roomCard)
                    }

                    Section {
                        Button {
                            guard !sending else { return }
                            focusedField = nil
                            error = nil
                            sending = true
                            Task {
                                let resultError = await account.submitFeedback(
                                    category: category,
                                    message: message,
                                    contact: contact
                                )
                                sending = false
                                if let resultError {
                                    error = resultError
                                } else {
                                    sent = true
                                }
                            }
                        } label: {
                            Group {
                                if sending {
                                    ProgressView().tint(Color.roomInkSecondary)
                                } else {
                                    Text(roomString("feedback_send"))
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .roomPrimaryAction()
                        .disabled(sending || FeedbackValidation.sanitize(message: message, contact: contact) == nil)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                    }
                }

                Section {
                    Link(roomString("feedback_open_github"), destination: Self.issuesURL)
                        .foregroundStyle(Color.roomAccent)
                        .frame(minHeight: 44)
                }
                .listRowBackground(Color.roomCard)
            }
            .font(.suit(.body))
            .foregroundStyle(Color.roomInk)
            .scrollContentBackground(.hidden)
            .scrollDismissesKeyboard(.interactively)
            .background(Color.roomCanvas)
            .navigationTitle(roomString("feedback_open"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(roomString("Done")) {
                        focusedField = nil
                        dismiss()
                    }
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button(roomString("Done")) { focusedField = nil }
                }
            }
        }
        .tint(Color.roomAction)
    }
}

private enum EmailAccountFlow: String, Identifiable {
    case signIn, create, link, delete
    var id: String { rawValue }
}

private struct EmailAccountView: View {
    @State var mode: EmailAccountFlow
    @EnvironmentObject private var account: AccountStore
    @Environment(\.dismiss) private var dismiss
    @State private var email = ""
    @State private var password = ""
    @State private var confirmation = ""
    @State private var validation: String?

    private var newPassword: Bool { mode == .create || mode == .link }
    private var title: String {
        switch mode {
        case .signIn: return roomString("Sign in with email")
        case .create: return roomString("Create account")
        case .link: return roomString("Link email and password")
        case .delete: return roomString("Delete account")
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if mode == .delete {
                        Text(account.email)
                        Text("Enter your password to delete your account. This does not cancel your App Store subscription.")
                    } else {
                        TextField("Email", text: $email)
                            .textContentType(.username).keyboardType(.emailAddress)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    SecureField("Password", text: $password)
                        .textContentType(newPassword ? .newPassword : .password)
                    if newPassword {
                        SecureField("Confirm password", text: $confirmation).textContentType(.newPassword)
                        Text("Use at least 8 characters.").font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                    }
                }
                .listRowBackground(Color.roomCard)
                if let message = validation ?? account.errorMessage {
                    Text(message).foregroundStyle(Color.roomWarning).listRowBackground(Color.roomCard)
                }
                if let message = account.statusMessage { Text(message).listRowBackground(Color.roomCard) }
                Section {
                    Button(title) {
                        validation = nil
                        guard !newPassword || password == confirmation else {
                            validation = roomString("Passwords do not match.")
                            return
                        }
                        Task {
                            let succeeded: Bool
                            switch mode {
                            case .signIn: succeeded = await account.signInWithEmail(email: email, password: password)
                            case .create: succeeded = await account.createEmailAccount(email: email, password: password)
                            case .link: succeeded = await account.linkEmailAccount(email: email, password: password)
                            case .delete: succeeded = await account.deleteAccountWithPassword(password)
                            }
                            if succeeded {
                                password = ""; confirmation = ""
                                dismiss()
                            } else if mode == .create && account.isSignedIn {
                                password = ""; confirmation = ""
                                dismiss()
                            }
                        }
                    }
                    .frame(minHeight: 44).disabled(account.isBusy)
                    if mode == .signIn {
                        Button("Forgot password?") {
                            validation = nil
                            Task { await account.sendPasswordReset(email: email) }
                        }.frame(minHeight: 44).disabled(account.isBusy)
                        Button("Create account") {
                            mode = .create; password = ""; confirmation = ""; validation = nil
                            account.errorMessage = nil
                        }.frame(minHeight: 44).disabled(account.isBusy)
                    }
                    if account.isBusy { ProgressView().accessibilityLabel("Please wait") }
                }
                .listRowBackground(Color.roomCard)
            }
            .font(.suit(.body))
            .scrollContentBackground(.hidden).background(Color.roomCanvas)
            .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(account.isBusy)
            } }
            .tint(Color.roomAction)
            .onAppear { account.errorMessage = nil }
        }
    }
}

struct BillingTerms {
    let action: String
    let introduction: String
    let renewal: String
    let firstBillingDate: Date?

    init(package: Package, eligibility: IntroEligibilityStatus?) {
        let product = package.storeProduct
        renewal = Self.renewal(for: product)
        if eligibility == .eligible, let intro = product.introductoryDiscount, intro.paymentMode == .freeTrial {
            firstBillingDate = Self.endDate(intro.subscriptionPeriod, count: intro.numberOfPeriods)
        } else { firstBillingDate = nil }
        guard eligibility == .eligible, let intro = product.introductoryDiscount else {
            action = roomString("Subscribe")
            introduction = eligibility == .unknown || eligibility == nil
                ? roomString("Apple will confirm any available offer before you subscribe.")
                : roomString("Your subscription starts when you confirm with Apple.")
            return
        }
        let duration = Self.duration(intro.subscriptionPeriod, count: intro.numberOfPeriods)
        switch intro.paymentMode {
        case .freeTrial:
            action = roomString("Try free for %@", duration)
            introduction = roomString("%@ free, then %@. Apple confirms the first billing date before you subscribe.", duration, renewal)
        case .payAsYouGo:
            action = roomString("Subscribe")
            introduction = roomString("Intro offer: %@ every %@ for %d payments. Then %@.", intro.localizedPriceString,
                                      Self.duration(intro.subscriptionPeriod), intro.numberOfPeriods, renewal)
        case .payUpFront:
            action = roomString("Subscribe")
            introduction = roomString("Intro offer: %@ for %@. Then %@.", intro.localizedPriceString, duration, renewal)
        @unknown default:
            action = roomString("Subscribe")
            introduction = roomString("Apple will confirm any available offer before you subscribe.")
        }
    }

    static func renewal(for product: StoreProduct) -> String {
        guard let period = product.subscriptionPeriod else { return product.localizedPriceString }
        return roomString("%@ every %@", product.localizedPriceString, duration(period))
    }

    static func duration(_ period: SubscriptionPeriod, count: Int = 1) -> String {
        let formatter = DateComponentsFormatter()
        formatter.unitsStyle = .full
        var components = DateComponents()
        let value = period.value * count
        switch period.unit {
        case .day: components.day = value; formatter.allowedUnits = .day
        case .week: components.weekOfMonth = value; formatter.allowedUnits = .weekOfMonth
        case .month: components.month = value; formatter.allowedUnits = .month
        case .year: components.year = value; formatter.allowedUnits = .year
        @unknown default: return ""
        }
        return formatter.string(from: components) ?? ""
    }

    static func endDate(_ period: SubscriptionPeriod, count: Int = 1, starting: Date = .now,
                        calendar: Calendar = .current) -> Date? {
        let component: Calendar.Component
        switch period.unit {
        case .day: component = .day
        case .week: component = .weekOfYear
        case .month: component = .month
        case .year: component = .year
        @unknown default: return nil
        }
        return calendar.date(byAdding: component, value: period.value * count, to: starting)
    }
}

extension View {
    func roomPrimaryAction() -> some View {
        buttonStyle(RoomPrimaryActionStyle())
    }

    func roomSecondaryAction() -> some View {
        buttonStyle(RoomSecondaryActionStyle())
    }

    func roomTextActions() -> some View {
        buttonStyle(RoomTextButtonStyle())
    }
}

// Text action: Pine label, system red for destructive. Used where an Ink container would otherwise recolor plain buttons.
private struct RoomTextButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: SwiftUI.ButtonStyleConfiguration) -> some View {
        configuration.label
            .foregroundStyle(configuration.role == .destructive ? Color.red : Color.roomAccent)
            .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.6 : 1)
            .contentShape(Rectangle())
    }
}

// Tactile 3D-press primary CTA button (Offzone Emerald face over 4pt depth lip).
struct RoomPrimaryButtonStyle: ButtonStyle {
    var inverted: Bool = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: SwiftUI.ButtonStyleConfiguration) -> some View {
        let pressed = isEnabled && configuration.isPressed
        let faceColor: Color = !isEnabled
            ? .roomDisabledFill
            : (inverted ? .roomFocusInk : .roomAccent)
        let lipColor: Color = !isEnabled
            ? .clear
            : (inverted ? .roomSecondaryLip : .roomAccentLip)
        let textColor: Color = !isEnabled
            ? .roomDisabledText
            : (inverted ? .roomFocusSanctuary : .roomOnAccent)

        configuration.label
            .font(.suit(.headline, weight: .bold))
            .multilineTextAlignment(.center)
            .foregroundStyle(textColor)
            .padding(.horizontal, 24)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, minHeight: 54)
            .background(faceColor, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .offset(y: pressed ? 3 : 0)
            .background {
                if isEnabled {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(lipColor)
                        .offset(y: 4)
                }
            }
            .padding(.bottom, 4)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.tactilePress, value: pressed)
            .sensoryFeedback(.impact(flexibility: .rigid, intensity: 0.5), trigger: pressed) { _, isPressed in
                isPressed
            }
    }
}

private struct RoomPrimaryActionStyle: ButtonStyle {
    func makeBody(configuration: SwiftUI.ButtonStyleConfiguration) -> some View {
        RoomPrimaryButtonStyle(inverted: false).makeBody(configuration: configuration)
    }
}

// Tactile 3D-press secondary button: Swiss card face, 1.5pt outline, 4pt neutral bottom lip.
struct RoomSecondaryActionStyle: ButtonStyle {
    var horizontalPadding: CGFloat = 24
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: SwiftUI.ButtonStyleConfiguration) -> some View {
        let pressed = isEnabled && configuration.isPressed

        configuration.label
            .font(.suit(.body, weight: .semibold))
            .multilineTextAlignment(.center)
            .foregroundStyle(isEnabled ? Color.roomInk : Color.roomDisabledText)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(
                isEnabled ? Color.roomCard : Color.roomDisabledFill,
                in: RoundedRectangle(cornerRadius: 16, style: .continuous)
            )
            .overlay {
                if isEnabled {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(Color.roomOutline, lineWidth: 1.5)
                }
            }
            .offset(y: pressed ? 3 : 0)
            .background {
                if isEnabled {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(Color.roomSecondaryLip)
                        .offset(y: 4)
                }
            }
            .padding(.bottom, 4)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.tactilePress, value: pressed)
            .sensoryFeedback(.impact(flexibility: .rigid, intensity: 0.35), trigger: pressed) { _, isPressed in
                isPressed
            }
    }
}
