import CoreLocation
import FamilyControls
import FirebaseAnalytics
import FirebaseCore
import MapKit
import StoreKit
import SwiftUI
import UIKit
import UserNotifications

private enum RoomScreen: Int {
    case permission
    case targets
    case schedule
    case home
}

private enum AppTab: Hashable {
    case focus
    case rules
    case insights
}

private enum FocusLauncherMode: String, CaseIterable, Identifiable {
    case single
    case intervals
    var id: String { rawValue }
}

enum AppRootGate: Equatable {
    case welcome
    case paywall
    case unlocked
}

enum HardPaywallPolicy {
    /// Days 1-14 grant full starter access. After expiry, show the summary paywall once,
    /// then let users continue with the Free Forever floor (1 Flexible rule, 25m timer, free recovery).
    static func rootGate(
        hasProAccess: Bool,
        starterAccessActive: Bool = false,
        shouldShowWelcome: Bool,
        welcomeDismissed: Bool,
        previewPaywall: Bool = false,
        holdingPaywallDone: Bool = false,
        expiredPaywallDismissed: Bool = false
    ) -> AppRootGate {
        if previewPaywall || holdingPaywallDone { return .paywall }
        if hasProAccess { return .unlocked }
        if shouldShowWelcome && !welcomeDismissed { return .welcome }
        if starterAccessActive { return .unlocked }
        return expiredPaywallDismissed ? .unlocked : .paywall
    }

    /// First setup step after Pro unlocks, or nil when Home should open directly.
    static func postUnlockStep(
        onboardingCompleted: Bool,
        hasRules: Bool,
        storageError: Bool,
        screenTimeAuthorized: Bool
    ) -> SetupStep? {
        guard !onboardingCompleted && !hasRules && !storageError else { return nil }
        return screenTimeAuthorized ? .targets : .permission
    }

    /// Active focus session recovery stays reachable over the hard paywall without a subscription.
    static func showsPaywallRestoreAccess(hasActiveSession: Bool) -> Bool {
        ProAccessGate.canRestoreActiveSession(hasActiveSession: hasActiveSession)
    }
}

enum SetupStep: Int, Equatable {
    case permission
    case targets
    case schedule
}

enum SetupFlowPolicy {
    static func progress(
        step: SetupStep,
        includesPermission: Bool,
        permissionOnly: Bool
    ) -> (current: Int, total: Int)? {
        if step == .permission && permissionOnly { return nil }
        let steps: [SetupStep] = includesPermission
            ? [.permission, .targets, .schedule]
            : [.targets, .schedule]
        guard let index = steps.firstIndex(of: step) else { return nil }
        return (index + 1, steps.count)
    }

    static func showsBackButton(
        step: SetupStep,
        includesPermission: Bool,
        canReturnHome: Bool
    ) -> Bool {
        switch step {
        case .permission: return canReturnHome
        case .targets: return includesPermission || canReturnHome
        case .schedule: return true
        }
    }
}

enum HomeViewPolicy {
    static func cardSuggestedRuleID(
        screenTimeAuthorized: Bool,
        rulesEmpty: Bool,
        ruleEnabled: Bool,
        safetyReleased: Bool,
        suggestedRuleID: UUID?
    ) -> UUID? {
        guard screenTimeAuthorized, !rulesEmpty, (!ruleEnabled || safetyReleased) else { return nil }
        return suggestedRuleID
    }

    static func showsRowActivateAction(
        ruleID: UUID,
        isActive: Bool,
        hasUnappliedChanges: Bool,
        canResume: Bool,
        cardSuggestedRuleID: UUID?
    ) -> Bool {
        guard !isActive || hasUnappliedChanges || canResume else { return false }
        return ruleID != cardSuggestedRuleID
    }

    static func showsTopBarRestoreAccess(
        onHomeScreen: Bool,
        hasActiveSession: Bool,
        quickFocusActive: Bool,
        ruleFocused: Bool,
        shouldShield: Bool,
        deepLockActive: Bool = false
    ) -> Bool {
        guard !deepLockActive else { return false }
        guard ProAccessGate.canRestoreActiveSession(hasActiveSession: hasActiveSession) else { return false }
        let cardShowsRestore = onHomeScreen && quickFocusActive && !ruleFocused && !shouldShield
        return !cardShowsRestore
    }
}

enum RoomSpiritState: Equatable {
    case welcome
    case idle
    case attentive
    case guiding
    case working
    case confirmed
    case focused
    case needsAction
    case failed
    case celebrating
    case recovered
    case returning
    case finished

    static func home(focused: Bool, needsAction: Bool, recovered: Bool = false, reaction: Self? = nil) -> Self {
        if needsAction { return .needsAction }
        if focused { return .focused }
        if recovered { return .recovered }
        return reaction ?? .idle
    }

    var allowsAmbientMotion: Bool {
        self == .idle || self == .attentive || self == .working
    }
}

struct ContentView: View {
    @ObservedObject var model: AppModel
    @EnvironmentObject private var account: AccountStore
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.requestReview) private var requestReview
    @State private var screen: RoomScreen
    @State private var selectedTab: AppTab = .focus
    @State private var launcherMode: FocusLauncherMode = .single
    @State private var quickDurationMinutes = 25
    @State private var intervalPreset: IntervalPreset = .pomo25
    @State private var intervalRounds = IntervalPreset.pomo25.defaultRounds
    @State private var selectedInsightDayKey: String?
    private enum PendingReleaseAction { case pause, disable, delete, applyChanges }
    @State private var pendingReleaseRuleID: UUID?
    @State private var pendingReleaseAction: PendingReleaseAction = .pause
    @State private var preserveSpanOnNextCenter = false
    @State private var reviewPromptPending = false
    @State private var permissionDestination: RoomScreen = .targets
    @State private var setupIncludesPermission = false
    @State private var isRequestingPermission = false
    @State private var placeMode: PlaceMode = .anywhere
    @State private var placeQuery = ""
    @State private var placeResults: [MKMapItem] = []
    @State private var placeSearch: MKLocalSearch?
    @State private var placeSearchID = UUID()
    @State private var placeSearchMessage: String?
    @State private var mapCenter: CLLocationCoordinate2D?
    @State private var mapSpan: MKCoordinateSpan?
    @State private var safetyReleasePresented = false
    @State private var notificationsPresented = false
    @State private var quickFocusPresented = false
    @State private var lockModeSheetPresented = false
    @State private var lockedRuleNotice: String?
    @State private var ruleToDelete: FocusRule?
    @State private var roomieReaction: RoomSpiritState?
    @State private var accountPresented = false
    @State private var accountStartInManage = false
    @State private var pendingUpgradePaywall = false
    @State private var upgradePaywallPresented = false
    @State private var feedbackPresented = false
    @State private var welcomeDismissed = false
    @State private var holdingPaywallDone = false
    @AppStorage("starter.expiredNoticeShown") private var expiredPaywallDismissed = false
    @Namespace private var focusStageNamespace
    @AppStorage(OnboardingProfile.completedKey) private var onboardingCompleted = false
    @AppStorage(OnboardingProfile.goalKey) private var goalRaw = FocusGoal.work.rawValue
    @AppStorage("roomie.lastVisit") private var lastVisit: Double = 0
    @State private var mapPosition: MapCameraPosition = .userLocation(
        followsHeading: false,
        fallback: .automatic
    )

    init(model: AppModel) {
        self.model = model
        let postStep = HardPaywallPolicy.postUnlockStep(
            onboardingCompleted: OnboardingProfile.isCompleted(),
            hasRules: !model.rules.isEmpty,
            storageError: SharedState.rulesStorageError,
            screenTimeAuthorized: model.screenTimeAuthorized
        )
        switch postStep {
        case .permission:
            _screen = State(initialValue: .permission)
            _setupIncludesPermission = State(initialValue: true)
            _permissionDestination = State(initialValue: .targets)
        case .targets:
            _screen = State(initialValue: .targets)
            _setupIncludesPermission = State(initialValue: false)
            _permissionDestination = State(initialValue: .targets)
        case .schedule:
            _screen = State(initialValue: .schedule)
            _setupIncludesPermission = State(initialValue: false)
            _permissionDestination = State(initialValue: .targets)
        case nil:
            _screen = State(initialValue: .home)
        }
    }

    private var isActiveSession: Bool {
        model.isFocused || model.quickEndsAt != nil || model.intervalState != nil || SharedState.shouldShield
    }

    private var previewPaywall: Bool {
#if DEBUG
        let args = ProcessInfo.processInfo.arguments
        guard args.contains("-offzonePreviewPaywall") else { return false }
        if args.contains("-offzonePreviewWelcome") && !welcomeDismissed { return false }
        return true
#else
        return false
#endif
    }

    private var shouldShowWelcome: Bool {
        OnboardingProfile.shouldShowWelcome(
            hasRules: !model.rules.isEmpty,
            storageError: SharedState.rulesStorageError,
            completed: onboardingCompleted
        )
    }

    private var rootGate: AppRootGate {
        HardPaywallPolicy.rootGate(
            hasProAccess: account.hasProAccess,
            starterAccessActive: account.isStarterAccessActive,
            shouldShowWelcome: shouldShowWelcome,
            welcomeDismissed: welcomeDismissed,
            previewPaywall: previewPaywall,
            holdingPaywallDone: holdingPaywallDone,
            expiredPaywallDismissed: expiredPaywallDismissed
        )
    }

    var body: some View {
        ZStack {
            Color.roomCanvas.ignoresSafeArea()

            Group {
                switch rootGate {
                case .welcome:
                    welcomeScreen
                case .paywall:
                    RoomPaywallView(
                        goal: goal,
                        activeSessionTitle: isActiveSession
                            ? roomString(model.quickEndsAt != nil ? "Quick focus" : "In focus")
                            : nil,
                        activeSessionRestore: HardPaywallPolicy.showsPaywallRestoreAccess(hasActiveSession: isActiveSession)
                            ? {
                                pendingReleaseRuleID = nil
                                safetyReleasePresented = true
                            }
                            : nil,
                        onContinueFree: account.isStarterExpired ? {
                            expiredPaywallDismissed = true
                            enterUnlockedDestination()
                        } : nil,
                        onHoldDone: { holdingPaywallDone = $0 },
                        onUnlocked: {
                            holdingPaywallDone = false
                            enterUnlockedDestination()
                        }
                    )
                case .unlocked:
                    Group {
                        switch screen {
                        case .permission:
                            permissionScreen
                        case .targets:
                            targetsScreen
                        case .schedule:
                            scheduleScreen
                        case .home:
                            mainTabView
                        }
                    }
                    .id(screen)
                    .transition(reduceMotion ? .identity : .opacity)
                }
            }
            .id(rootGate)
            .transition(reduceMotion ? .identity : .opacity)
        }
        .tint(Color.roomAccent)
        .safeAreaInset(edge: .top, spacing: 0) {
            if rootGate != .paywall && !(rootGate == .unlocked && screen == .home) && hasTopBarSessionControl(onHomeFocusTab: false) {
                HStack(spacing: 12) {
                    Spacer(minLength: 0)
                    topSessionBadgeOrRestore(onHomeFocusTab: false)
                }
                .padding(.horizontal, 24)
                .frame(minHeight: 48)
                .background(Color.roomCanvas)
            }
        }
        .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph, value: rootGate)
        .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.routePush, value: screen)
        .familyActivityPicker(
            headerText: roomString("Choose apps, categories, and websites to put aside."),
            footerText: roomString("Your selection stays on this iPhone."),
            isPresented: $model.isPickerPresented,
            selection: $model.selection
        )
        .sheet(isPresented: $safetyReleasePresented, onDismiss: {
            pendingReleaseRuleID = nil
            pendingReleaseAction = .pause
        }) {
            let targetRuleID = pendingReleaseRuleID
            let releaseAction = pendingReleaseAction
            let cooldown: Int = {
                if let targetRuleID {
                    guard !needsRecovery,
                          let entry = model.runtime(for: targetRuleID),
                          entry.rule.effectiveLockMode == .cooldown else { return 0 }
                    return FocusLockMode.cooldownSeconds
                }
                return !needsRecovery && rootGate == .unlocked ? model.activeCooldownSeconds : 0
            }()
            SafetyReleaseView(
                detail: (targetRuleID != nil || model.quickEndsAt != nil || model.intervalState != nil) ? nil : model.safetyReleaseDescription,
                cooldownSeconds: cooldown
            ) {
                if let targetRuleID {
                    switch releaseAction {
                    case .pause:
                        model.pauseRuleFocus(targetRuleID)
                    case .disable:
                        _ = model.setRuleEnabled(targetRuleID, enabled: false)
                    case .delete:
                        _ = model.deleteRule(targetRuleID)
                    case .applyChanges:
                        _ = model.applyRuleChanges(targetRuleID)
                    }
                } else {
                    model.safetyRelease(forcePause: !account.hasAppAccess)
                }
                roomieReaction = model.errorMessage == nil ? .recovered : nil
                if account.hasAppAccess {
                    screen = .home
                }
            }
            .presentationDetents([.large])
            .presentationCornerRadius(24)
        }
        .sheet(isPresented: $notificationsPresented) {
            ZoneNotificationSettingsView(model: model)
                .presentationDetents([.large])
                .presentationCornerRadius(24)
        }
        .sheet(isPresented: $quickFocusPresented) {
            QuickFocusView(model: model, onRequestUpgrade: {
                quickFocusPresented = false
                upgradePaywallPresented = true
            })
                .presentationDetents([.large])
        }
        .sheet(isPresented: $lockModeSheetPresented) {
            LockModeSheet(
                selection: $model.quickLockMode,
                hasFullAccess: account.hasAppAccess,
                onRequestUpgrade: {
                    lockModeSheetPresented = false
                    upgradePaywallPresented = true
                }
            )
            .presentationDetents([.medium])
            .presentationCornerRadius(24)
        }
        .sheet(isPresented: $accountPresented, onDismiss: {
            if pendingUpgradePaywall {
                pendingUpgradePaywall = false
                upgradePaywallPresented = true
            }
        }) {
            RoomAccountView(
                goal: goal,
                startInManage: accountStartInManage,
                onUpgrade: account.hasProAccess ? nil : {
                    pendingUpgradePaywall = true
                    accountPresented = false
                }
            )
            .presentationDetents([.large])
            .presentationCornerRadius(24)
        }
        .fullScreenCover(isPresented: $upgradePaywallPresented) {
            RoomPaywallView(
                goal: goal,
                onClose: { upgradePaywallPresented = false },
                onUnlocked: { upgradePaywallPresented = false }
            )
        }
        .sheet(isPresented: $feedbackPresented) {
            FeedbackView()
                .presentationDetents([.large])
                .presentationCornerRadius(24)
        }
        .confirmationDialog(
            "Delete rule?",
            isPresented: Binding(
                get: { ruleToDelete != nil },
                set: { if !$0 { ruleToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: ruleToDelete
        ) { rule in
            Button("Delete rule", role: .destructive) {
                let runtimeEntry = model.runtime(for: rule.id)
                let isShieldingThisRule = runtimeEntry.map { model.isRuntimeEntryShielding($0) } ?? false
                let activeLock = runtimeEntry?.rule.effectiveLockMode ?? rule.effectiveLockMode
                ruleToDelete = nil
                if isShieldingThisRule && activeLock == .cooldown && !needsRecovery {
                    pendingReleaseRuleID = rule.id
                    pendingReleaseAction = .delete
                    Task { @MainActor in safetyReleasePresented = true }
                } else {
                    model.deleteRule(rule.id)
                }
            }
            Button("Cancel", role: .cancel) { ruleToDelete = nil }
        } message: { rule in
            Text(roomString("Delete “%@”? Its active restrictions will end.", rule.name))
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                account.refreshStarterAccess()
                model.refresh()
                if !account.hasAppAccess { model.pauseAutomationWhenAccessExpired() }
                recordVisit()
            } else {
                roomieReaction = nil
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .offzoneDidTapStatusNotification)) { _ in
            model.refresh()
            if rootGate == .unlocked {
                screen = .home
                selectedTab = .focus
            }
        }
        .onChange(of: account.hasProAccess) { hadPro, hasPro in
            if hasPro && !hadPro && !holdingPaywallDone {
                pendingUpgradePaywall = false
                accountPresented = false
                upgradePaywallPresented = false
                model.autoArmSavedRuleIfNeeded()
                if rootGate != .unlocked {
                    enterUnlockedDestination()
                }
            }
        }
        .onChange(of: account.hasAppAccess) { hadAccess, hasAccess in
            if hasAccess && !hadAccess {
                if !holdingPaywallDone {
                    pendingUpgradePaywall = false
                    accountPresented = false
                    upgradePaywallPresented = false
                    model.autoArmSavedRuleIfNeeded()
                    enterUnlockedDestination()
                }
            } else if !hasAccess && hadAccess {
                holdingPaywallDone = false
                pendingUpgradePaywall = false
                upgradePaywallPresented = false
                quickFocusPresented = false
                lockModeSheetPresented = false
                notificationsPresented = false
                feedbackPresented = false
                ruleToDelete = nil
                model.isPickerPresented = false
                model.isQuickPickerPresented = false
                expiredPaywallDismissed = false
                welcomeDismissed = true
                if !ProAccessGate.canUseLockMode(model.quickLockMode, hasFullAccess: false) {
                    model.quickLockMode = .flexible
                }
                model.pauseAutomationWhenAccessExpired()
            }
        }
        .task(id: scenePhase == .active) {
            guard scenePhase == .active else { return }
            await account.refresh(forceFetch: true, silent: true)
            if rootGate != .paywall {
                await account.loadOfferings()
            }
        }
        .onAppear {
            recordVisit()
            if !model.rules.isEmpty { onboardingCompleted = true }
#if DEBUG
            let arguments = ProcessInfo.processInfo.arguments
            if arguments.contains("-offzonePreviewQuick") { quickFocusPresented = true }
            if arguments.contains("-offzonePreviewAccount") {
                accountStartInManage = arguments.contains("-offzonePreviewAccountManage")
                accountPresented = true
            }
            if arguments.contains("-offzonePreviewPlace") {
                model.beginNewRuleDraft()
                placeMode = .gps
                setupIncludesPermission = !model.screenTimeAuthorized || (!onboardingCompleted && model.rules.isEmpty)
                permissionDestination = .targets
                screen = .schedule
            }
            if arguments.contains("-offzonePreviewSchedule") {
                model.beginNewRuleDraft()
                placeMode = .anywhere
                model.days = RestrictionPolicy.weekdays
                setupIncludesPermission = !model.screenTimeAuthorized || (!onboardingCompleted && model.rules.isEmpty)
                permissionDestination = .targets
                screen = .schedule
            }
#endif
        }
        .onChange(of: screen) { _, value in
            if value != .home { roomieReaction = nil }
        }
        .onChange(of: selectedTab) { _, _ in
            RoomHaptics.selection()
        }
        .onChange(of: model.isFocused) { wasFocused, focused in
            if wasFocused && !focused && SharedState.ruleEnabled && !SharedState.scheduleActive
                && !SharedState.safetyReleased && !homeNeedsAction {
                RoomHaptics.success()
                roomieReaction = .finished
                if rootGate == .unlocked && ReviewPromptPolicy.recordPositiveMoment(markPrompted: false) {
                    reviewPromptPending = true
                }
            }
        }
        .onChange(of: model.quickEndsAt) { oldEnd, newEnd in
            if let oldEnd, newEnd == nil, model.intervalState == nil, Date.now >= oldEnd.addingTimeInterval(-1), rootGate == .unlocked {
                RoomHaptics.success()
                roomieReaction = .finished
                if ReviewPromptPolicy.recordPositiveMoment(markPrompted: false) {
                    reviewPromptPending = true
                }
            }
        }
        .onChange(of: model.intervalState) { oldInterval, newInterval in
            if let oldInterval,
               newInterval == nil,
               oldInterval.currentRound == oldInterval.totalRounds,
               oldInterval.phase == .focus,
               Date.now >= oldInterval.phaseEndsAt.addingTimeInterval(-1),
               rootGate == .unlocked {
                RoomHaptics.success()
                roomieReaction = .finished
                if ReviewPromptPolicy.recordPositiveMoment(markPrompted: false) {
                    reviewPromptPending = true
                }
            }
        }
        .task(id: roomieReaction) {
            guard roomieReaction != nil else { return }
            do { try await Task.sleep(for: .milliseconds(850)) }
            catch { return }
            roomieReaction = nil
        }
        .task(id: reviewPromptPending) {
            guard reviewPromptPending else { return }
            do { try await Task.sleep(for: .milliseconds(900)) }
            catch { return }
            reviewPromptPending = false
            guard scenePhase == .active, rootGate == .unlocked,
                  !safetyReleasePresented, !quickFocusPresented,
                  !accountPresented, !upgradePaywallPresented,
                  !feedbackPresented, !notificationsPresented,
                  !model.isPickerPresented, !model.isQuickPickerPresented,
                  ruleToDelete == nil,
                  model.errorMessage == nil else { return }
            ReviewPromptPolicy.markPrompted()
            requestReview()
        }
    }

    // MARK: - 3-Tab Shell

    private var mainTabView: some View {
        TabView(selection: $selectedTab) {
            Tab(roomString("tab_focus"), systemImage: "scope", value: .focus) {
                focusTab
            }
            Tab(roomString("tab_rules"), systemImage: "slider.horizontal.3", value: .rules) {
                rulesTab
            }
            Tab(roomString("tab_insights"), systemImage: "chart.bar.fill", value: .insights) {
                insightsTab
            }
        }
        .tint(Color.roomAccent)
    }

    private func hasTopBarSessionControl(onHomeFocusTab: Bool) -> Bool {
        let deepLockHealthy = model.isActiveDeepLock && !needsRecovery
        if HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: onHomeFocusTab,
            hasActiveSession: isActiveSession,
            quickFocusActive: model.quickEndsAt != nil || model.intervalState != nil,
            ruleFocused: model.isFocused,
            shouldShield: SharedState.shouldShield,
            deepLockActive: deepLockHealthy
        ) {
            return true
        }
        return isActiveSession && deepLockHealthy
    }

    @ViewBuilder
    private func topSessionBadgeOrRestore(onHomeFocusTab: Bool) -> some View {
        let deepLockHealthy = model.isActiveDeepLock && !needsRecovery
        if HomeViewPolicy.showsTopBarRestoreAccess(
            onHomeScreen: onHomeFocusTab,
            hasActiveSession: isActiveSession,
            quickFocusActive: model.quickEndsAt != nil || model.intervalState != nil,
            ruleFocused: model.isFocused,
            shouldShield: SharedState.shouldShield,
            deepLockActive: deepLockHealthy
        ) {
            Button {
                pendingReleaseRuleID = nil
                pendingReleaseAction = .pause
                safetyReleasePresented = true
            } label: {
                Label(roomString("Restore access"), systemImage: "arrow.counterclockwise")
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomInk)
                    .fixedSize(horizontal: true, vertical: false)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .frame(minHeight: 44)
            }
        } else if isActiveSession && deepLockHealthy {
            Label(roomString("lock_mode_deep_title"), systemImage: "lock.fill")
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(Color.roomAccent)
                .fixedSize(horizontal: true, vertical: false)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(Color.roomMint, in: Capsule())
                .accessibilityLabel(roomString("lock_mode_deep_title"))
        }
    }

    // MARK: - Tab 1: Focus

    private var focusTab: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    if dynamicTypeSize.isAccessibilitySize {
                        topSessionBadgeOrRestore(onHomeFocusTab: true)
                    }

                    if StarterAccessPolicy.showsExpiryReminderBanner(
                        hasProAccess: account.hasProAccess,
                        remainingDays: account.starterRemainingDays
                    ) {
                        starterReminderBanner
                    }

                    actionFeedback

                    focusStageCard

                    if !model.activeRuntimes.isEmpty {
                        armedRulesStrip
                    }
                }
                .frame(maxWidth: 560, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.top, 8)
                .padding(.bottom, 32)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .background(Color.roomCanvas)
            .navigationTitle(roomString("tab_focus"))
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if !dynamicTypeSize.isAccessibilitySize {
                        topSessionBadgeOrRestore(onHomeFocusTab: true)
                    }
                    Button { notificationsPresented = true } label: {
                        Image(systemName: "bell")
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .foregroundStyle(Color.roomInk)
                    .accessibilityLabel("Zone notifications")

                    Button {
                        accountStartInManage = false
                        accountPresented = true
                    } label: {
                        Image(systemName: "person.crop.circle")
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .foregroundStyle(Color.roomInk)
                    .accessibilityLabel("Account & plan")
                }
            }
            .familyActivityPicker(
                headerText: roomString("Choose apps, categories, and websites to put aside."),
                footerText: roomString("Your selection stays on this iPhone."),
                isPresented: Binding(
                    get: { model.isQuickPickerPresented && !quickFocusPresented },
                    set: { if !$0 { model.isQuickPickerPresented = false } }
                ),
                selection: $model.quickSelection
            )
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph, value: model.isFocused)
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph, value: model.quickEndsAt != nil)
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph, value: model.intervalState?.phase)
        }
    }

    private var starterReminderBanner: some View {
        HStack(spacing: 12) {
            Text(
                account.starterRemainingDays == 1
                    ? roomString("starter_days_left_one")
                    : roomString("starter_days_left_many", account.starterRemainingDays)
            )
            .font(.suit(.subheadline, weight: .semibold))
            .foregroundStyle(Color.roomInk)
            Spacer(minLength: 8)
            Button(roomString("pro_see_plans")) {
                upgradePaywallPresented = true
            }
            .font(.suit(.subheadline, weight: .bold))
            .foregroundStyle(Color.roomAccent)
            .frame(minHeight: 44)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 10)
        .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
    }

    private var focusStageCard: some View {
        let interval = model.intervalState
        let isBreak = interval?.phase == .rest
        let isSessionActive = model.isFocused || model.quickEndsAt != nil || interval != nil
        let isBlockingSurface = !homeNeedsAction && !isBreak && (model.quickEndsAt != nil || (model.isFocused && !SharedState.safetyReleased))
        let foreground: Color = isBlockingSurface ? .roomFocusInk : .roomInk
        let cardTint = heroCardTint(isBreak: isBreak, isBlocking: isBlockingSurface)

        let activeInterval: (start: Date, end: Date)? = {
            if let interval {
                return (interval.phaseStartedAt, interval.phaseEndsAt)
            }
            if let start = model.quickStartedAt, let end = model.quickEndsAt {
                return (start, end)
            }
            if isBlockingSurface {
                return model.activeRuleSessionInterval
            }
            return nil
        }()

        let activeLockBadge: FocusLockMode? = {
            if let interval, interval.phase == .focus { return interval.lockMode }
            if model.quickEndsAt != nil { return QuickFocus.lockMode }
            if isBlockingSurface { return model.activeSessionLockMode }
            return nil
        }()

        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 14))

        return VStack(alignment: .leading, spacing: 18) {
            if isBreak {
                HStack(spacing: 8) {
                    Label(roomString("interval_phase_break"), systemImage: "cup.and.saucer.fill")
                        .font(.suit(.subheadline, weight: .semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(Color.roomAccent.opacity(0.14), in: Capsule())
                        .foregroundStyle(Color.roomAccent)
                    Spacer(minLength: 0)
                }
            } else if let activeLockBadge {
                HStack(spacing: 8) {
                    Label(lockModeShortLabel(activeLockBadge), systemImage: lockModeSymbol(activeLockBadge))
                        .font(.suit(.subheadline, weight: .semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(Color.roomFocusInk.opacity(0.16), in: Capsule())
                    if let count = heroTargetCount, count > 0 {
                        Text(roomString("focus_targets_paused", count))
                            .font(.suit(.subheadline, weight: .medium))
                            .monospacedDigit()
                            .opacity(0.84)
                    }
                    Spacer(minLength: 0)
                }
            }

            layout {
                VStack(alignment: .leading, spacing: 6) {
                    if let subtitle = heroTopLabel {
                        Text(subtitle)
                            .font(.suit(.subheadline, weight: .medium))
                            .opacity(isBlockingSurface ? 0.86 : 1)
                            .foregroundStyle(isBlockingSurface ? Color.roomFocusInk : Color.roomInkSecondary)
                    }
                    Text(model.currentStatusTitle)
                        .font(.suit(.title2, weight: .bold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)

                    if let activeInterval, activeInterval.end > .now {
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Text(timerInterval: Date.now...activeInterval.end, countsDown: true)
                                .font(.system(size: 40, weight: .bold, design: .rounded))
                                .monospacedDigit()
                                .contentTransition(.numericText(countsDown: true))
                            Text(roomString("Until %@", activeInterval.end.formatted(date: .omitted, time: .shortened)))
                                .font(.suit(.subheadline, weight: .medium))
                                .monospacedDigit()
                                .opacity(isBlockingSurface ? 0.84 : 0.78)
                        }
                    } else if let detail = model.currentStatusDetail {
                        Text(detail)
                            .font(.suit(.subheadline, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(isBlockingSurface ? Color.roomFocusInk.opacity(0.85) : Color.roomInkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                if !dynamicTypeSize.isAccessibilitySize {
                    RoomSpirit(state: homeSpiritState, interactive: true)
                        .frame(width: isBlockingSurface ? 76 : 64, height: isBlockingSurface ? 84 : 72)
                }
            }

            if let activeInterval, activeInterval.end > activeInterval.start {
                SessionProgressBar(
                    start: activeInterval.start,
                    end: activeInterval.end,
                    trackColor: isBlockingSurface ? Color.roomFocusInk.opacity(0.24) : Color.roomLine,
                    fillColor: isBlockingSurface ? Color.roomFocusInk : Color.roomAccent
                )
            }

            if !model.screenTimeAuthorized || isSessionActive {
                heroContextualAction(isBreak: isBreak, isBlocking: isBlockingSurface)
            } else {
                compactFocusControls
            }
        }
        .foregroundStyle(foreground)
        .padding(22)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            if isBlockingSurface {
                ThresholdGlowView()
                    .clipShape(RoundedRectangle(cornerRadius: 24))
                    .matchedGeometryEffect(id: "focusStageBG", in: focusStageNamespace)
            } else {
                RoundedRectangle(cornerRadius: 24)
                    .fill(cardTint)
                    .matchedGeometryEffect(id: "focusStageBG", in: focusStageNamespace)
            }
        }
        .overlay {
            if !isBlockingSurface && cardTint == .roomCard {
                RoundedRectangle(cornerRadius: 24)
                    .strokeBorder(Color.roomLine, lineWidth: 1)
            }
        }
    }

    private var compactFocusControls: some View {
        let durationColumns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 120 : 68), spacing: 8)]
        let presetColumns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 160 : 94), spacing: 8)]
        let hasFull = account.hasAppAccess
        let effectiveQuickLock = hasFull ? model.quickLockMode : .flexible
        let effectiveDuration = hasFull ? quickDurationMinutes : ProAccessGate.freeQuickDurationMinutes
        let effectiveIsInterval = hasFull && launcherMode == .intervals

        return VStack(alignment: .leading, spacing: 14) {
            SlidingSegmentPicker(
                options: FocusLauncherMode.allCases,
                selection: $launcherMode,
                label: { roomString($0 == .single ? "focus_mode_single" : "focus_mode_intervals") },
                locked: { $0 == .intervals && !hasFull },
                onSelect: { mode in
                    if mode == .intervals && !hasFull {
                        upgradePaywallPresented = true
                    }
                }
            )

            if launcherMode == .single || !hasFull {
                LazyVGrid(columns: durationColumns, spacing: 8) {
                    ForEach(QuickFocus.durations, id: \.self) { option in
                        let locked = !hasFull && option != ProAccessGate.freeQuickDurationMinutes
                        let selected = effectiveDuration == option
                        Button {
                            RoomHaptics.selection()
                            if locked {
                                upgradePaywallPresented = true
                            } else {
                                quickDurationMinutes = option
                            }
                        } label: {
                            HStack(spacing: 3) {
                                Text(roomString("%d min", option))
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.8)
                                if locked {
                                    Image(systemName: "lock.fill")
                                        .font(.system(size: 10, weight: .semibold))
                                        .accessibilityHidden(true)
                                }
                            }
                            .font(.suit(.subheadline, weight: .semibold))
                            .monospacedDigit()
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(selected ? Color.roomAccent : Color.roomCanvas, in: Capsule())
                            .overlay {
                                if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                            }
                            .foregroundStyle(selected ? Color.roomOnAccent : Color.roomInk)
                        }
                        .buttonStyle(TactileButtonStyle(emitsHaptic: false))
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
            } else {
                VStack(alignment: .leading, spacing: 10) {
                    LazyVGrid(columns: presetColumns, spacing: 8) {
                        ForEach(IntervalPreset.allCases) { preset in
                            let selected = intervalPreset == preset
                            Button {
                                RoomHaptics.selection()
                                intervalPreset = preset
                                intervalRounds = preset.defaultRounds
                            } label: {
                                Text(roomString("interval_preset_format", preset.focusMinutes, preset.breakMinutes))
                                    .font(.suit(.subheadline, weight: .semibold))
                                    .monospacedDigit()
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.8)
                                    .frame(maxWidth: .infinity, minHeight: 44)
                                    .background(selected ? Color.roomAccent : Color.roomCanvas, in: Capsule())
                                    .overlay {
                                        if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                                    }
                                    .foregroundStyle(selected ? Color.roomOnAccent : Color.roomInk)
                            }
                            .buttonStyle(TactileButtonStyle(emitsHaptic: false))
                            .accessibilityAddTraits(selected ? .isSelected : [])
                        }
                    }

                    Stepper(value: $intervalRounds, in: intervalPreset.roundRange) {
                        Text(roomString("interval_rounds_label", intervalRounds))
                            .font(.suit(.subheadline, weight: .semibold))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomInk)
                    }
                    .frame(minHeight: 44)
                    .onChange(of: intervalRounds) { _, _ in
                        RoomHaptics.selection()
                    }
                }
            }

            HStack(spacing: 10) {
                Button {
                    model.requestQuickSelection()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "square.stack.3d.up.fill")
                            .foregroundStyle(Color.roomAccent)
                            .accessibilityHidden(true)
                        Text(model.quickSelectionCount == 0
                             ? roomString("Choose apps")
                             : roomString("%d selected", model.quickSelectionCount))
                            .monospacedDigit()
                            .lineLimit(1)
                            .minimumScaleFactor(0.82)
                        Image(systemName: "chevron.down")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(Color.roomInkSecondary)
                            .accessibilityHidden(true)
                    }
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomInk)
                    .padding(.horizontal, 14)
                    .frame(maxWidth: .infinity, minHeight: 46)
                    .background(Color.roomMint, in: Capsule())
                }
                .buttonStyle(TactileButtonStyle())

                Button {
                    lockModeSheetPresented = true
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: lockModeSymbol(effectiveQuickLock))
                            .foregroundStyle(Color.roomAccent)
                            .accessibilityHidden(true)
                        Text(lockModeShortLabel(effectiveQuickLock))
                            .lineLimit(1)
                            .minimumScaleFactor(0.82)
                        Image(systemName: "chevron.down")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(Color.roomInkSecondary)
                            .accessibilityHidden(true)
                    }
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomInk)
                    .padding(.horizontal, 14)
                    .frame(maxWidth: .infinity, minHeight: 46)
                    .background(Color.roomCanvas, in: Capsule())
                    .overlay { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                }
                .buttonStyle(TactileButtonStyle())
            }

            if model.quickSelectionCount == 0 {
                Text(roomString("quick_focus_select_apps_hint"))
                    .font(.suit(.footnote))
                    .foregroundStyle(Color.roomInkSecondary)
            }

            RoomPrimaryButton(
                title: effectiveQuickLock == .deepLock ? roomString("lock_start_deep_lock") : roomString("Start focus"),
                enabled: model.quickSelectionCount > 0 && !model.isCheckingPlace
            ) {
                guard ProAccessGate.canStartQuickFocus(
                    hasFullAccess: account.hasAppAccess,
                    isInterval: effectiveIsInterval,
                    minutes: effectiveDuration,
                    lockMode: effectiveQuickLock
                ) else {
                    account.refreshStarterAccess()
                    upgradePaywallPresented = true
                    return
                }
                if !effectiveIsInterval {
                    if model.startQuickFocus(minutes: effectiveDuration, lockMode: effectiveQuickLock) {
                        if FirebaseApp.app() != nil {
                            Analytics.logEvent("quick_focus_started", parameters: nil)
                        }
                    }
                } else {
                    if model.startIntervalFocus(preset: intervalPreset, rounds: intervalRounds, lockMode: effectiveQuickLock) {
                        if FirebaseApp.app() != nil {
                            Analytics.logEvent("interval_focus_started", parameters: nil)
                        }
                    }
                }
            }
        }
    }

    private var heroTargetCount: Int? {
        if model.quickEndsAt != nil || model.intervalState != nil {
            return model.quickSelectionCount
        }
        return model.primaryShieldingRuntime?.rule.targetCount ?? model.activeRule?.targetCount
    }

    private var heroTopLabel: String? {
        if let interval = model.intervalState {
            return roomString("interval_preset_format", interval.preset.focusMinutes, interval.preset.breakMinutes)
        }
        if model.quickEndsAt != nil {
            return roomString("Quick focus")
        }
        if let primary = model.primaryShieldingRuntime ?? model.activeRuntimes.first {
            return primary.rule.name
        }
        return nil
    }

    private func heroCardTint(isBreak: Bool, isBlocking: Bool) -> Color {
        if homeNeedsAction { return .roomButter }
        if isBreak { return .roomMint }
        if isBlocking { return .roomFocusSanctuary }
        if SharedState.runtime.recoveryPaused && model.activeRuntimes.isEmpty { return .roomCard }
        if SharedState.safetyReleased { return .roomMint }
        return .roomCard
    }

    @ViewBuilder
    private func heroContextualAction(isBreak: Bool, isBlocking: Bool) -> some View {
        if !model.screenTimeAuthorized {
            primaryButton(roomString("Check Screen Time Settings"), inverted: isBlocking) {
                setupIncludesPermission = false
                permissionDestination = .home
                screen = .permission
            }
        } else if let interval = model.intervalState {
            if interval.phase == .rest {
                VStack(spacing: 8) {
                    primaryButton(roomString("interval_skip_break")) {
                        model.skipIntervalBreak()
                    }
                    if interval.lockMode != .deepLock {
                        Button(roomString("interval_end_cycle")) {
                            model.endIntervalCycle()
                        }
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(maxWidth: .infinity, minHeight: 44)
                    }
                }
            } else if interval.lockMode == .deepLock && !needsRecovery {
                Label(roomString("lock_quick_active_footer", interval.phaseEndsAt.formatted(date: .omitted, time: .shortened)), systemImage: "lock.fill")
                    .font(.suit(.subheadline, weight: .medium))
                    .opacity(0.88)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                primaryButton(roomString("Restore access"), inverted: true) {
                    if interval.lockMode == .cooldown && !needsRecovery {
                        pendingReleaseRuleID = nil
                        pendingReleaseAction = .pause
                        safetyReleasePresented = true
                    } else {
                        model.endIntervalCycle()
                        roomieReaction = model.errorMessage == nil ? .recovered : nil
                    }
                }
            }
        } else if let end = model.quickEndsAt {
            let lockMode = QuickFocus.lockMode
            if lockMode == .deepLock && !needsRecovery {
                Label(roomString("lock_quick_active_footer", end.formatted(date: .omitted, time: .shortened)), systemImage: "lock.fill")
                    .font(.suit(.subheadline, weight: .medium))
                    .opacity(0.88)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                primaryButton(roomString("Restore access"), inverted: true) {
                    if lockMode == .cooldown && !needsRecovery {
                        pendingReleaseRuleID = nil
                        pendingReleaseAction = .pause
                        safetyReleasePresented = true
                    } else {
                        model.endQuickFocus()
                        roomieReaction = model.errorMessage == nil ? .recovered : nil
                    }
                }
            }
        } else if model.isFocused {
            if model.isActiveDeepLock && !needsRecovery {
                Label(roomString("lock_active_footer"), systemImage: "lock.fill")
                    .font(.suit(.subheadline, weight: .medium))
                    .opacity(0.88)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                primaryButton(roomString("Restore access"), inverted: true) {
                    pendingReleaseRuleID = nil
                    pendingReleaseAction = .pause
                    safetyReleasePresented = true
                }
            }
        } else if model.rules.isEmpty {
            primaryButton(roomString("Create a rule")) { addRule() }
        } else if let startable = model.activeRuntimes.first(where: { model.canStartRuleFocus($0) }) {
            let isDeep = startable.rule.effectiveLockMode == .deepLock
            primaryButton(isDeep ? roomString("lock_start_deep_lock") : roomString("Start focus")) {
                guard ProAccessGate.canStartRuleFocus(
                    hasFullAccess: account.hasAppAccess,
                    lockMode: startable.rule.effectiveLockMode,
                    placeMode: startable.rule.placeMode
                ) else {
                    account.refreshStarterAccess()
                    upgradePaywallPresented = true
                    return
                }
                model.startRuleFocus(startable.rule.id)
            }
        } else if let rule = suggestedRule, model.activeRuntimes.isEmpty || SharedState.safetyReleased {
            primaryButton(rule.placeMode != .nfc ? roomString("Activate %@", rule.name) : roomString("Choose a place")) {
                activate(rule)
            }
        }
    }

    private var armedRulesStrip: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(spacing: 0) {
                ForEach(Array(model.activeRuntimes.enumerated()), id: \.element.rule.id) { index, entry in
                    if index > 0 { Divider().overlay(Color.roomLine) }
                    armedRuleRow(entry)
                }
            }
            .padding(.horizontal, 18)
            .editorialPanel(.roomCard, cornerRadius: 20)

            let hasArmedGPSNotShielding = model.activeRuntimes.contains {
                $0.rule.placeMode == .gps && !model.isRuntimeEntryShielding($0)
            }
            if hasArmedGPSNotShielding {
                VStack(alignment: .leading, spacing: 10) {
                    if let arrivalText = model.placeArrivalText {
                        Text(arrivalText)
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomInkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Button { model.checkPlaceArrival() } label: {
                        Label(model.isCheckingPlace ? roomString("Checking location…") : roomString("Check location"), systemImage: "location")
                            .frame(minHeight: 44)
                    }
                    .disabled(model.isCheckingPlace)
                }
            }

            if !model.hasRequiredLocationPermission && model.activeRuntimes.contains(where: { $0.rule.placeMode == .gps }) {
                if model.gpsNeedsSettings || model.placeMonitoringNeedsAttention {
                    if let settingsURL = URL(string: UIApplication.openSettingsURLString) {
                        Link("Open Location Settings", destination: settingsURL)
                            .font(.suit(.subheadline, weight: .semibold))
                            .foregroundStyle(Color.roomWarning)
                            .frame(minHeight: 44)
                    }
                } else {
                    Button(roomString("Allow location")) {
                        model.requestPlaceAuthorization()
                    }
                    .roomSecondaryAction()
                }
            }
        }
    }

    private func armedRuleRow(_ entry: AppliedRuleRuntime) -> some View {
        let rule = entry.rule
        let shielding = model.isRuntimeEntryShielding(entry)
        let isLocked = model.isRuleLocked(rule.id)
        let canStart = model.canStartRuleFocus(entry)

        return HStack(spacing: 12) {
            Image(systemName: ruleKindIcon(rule))
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(shielding ? Color.roomCanvas : Color.roomAccent)
                .frame(width: 36, height: 36)
                .background(shielding ? Color.roomAccent : Color.roomMint, in: RoundedRectangle(cornerRadius: 12))
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 3) {
                Text(rule.name)
                    .font(.suit(.headline, weight: .bold))
                    .foregroundStyle(Color.roomInk)
                    .lineLimit(1)
                Text(armedRuleStatusText(entry, shielding: shielding))
                    .font(.suit(.subheadline))
                    .monospacedDigit()
                    .foregroundStyle(Color.roomInkSecondary)
                    .lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if isLocked {
                Image(systemName: "lock.fill")
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomAccent)
                    .frame(minWidth: 44, minHeight: 44)
                    .accessibilityLabel(roomString("lock_mode_deep_title"))
            } else if shielding {
                Button {
                    if entry.rule.effectiveLockMode == .cooldown && !needsRecovery {
                        pendingReleaseRuleID = rule.id
                        pendingReleaseAction = .pause
                        safetyReleasePresented = true
                    } else {
                        model.pauseRuleFocus(rule.id)
                    }
                } label: {
                    Text(roomString("action_pause"))
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomAccent)
                        .padding(.horizontal, 12)
                        .frame(minWidth: 44, minHeight: 44)
                        .background(Color.roomMint, in: Capsule())
                }
                .buttonStyle(.plain)
            } else if canStart {
                Button {
                    guard ProAccessGate.canStartRuleFocus(
                        hasFullAccess: account.hasAppAccess,
                        lockMode: rule.effectiveLockMode,
                        placeMode: rule.placeMode
                    ) else {
                        account.refreshStarterAccess()
                        upgradePaywallPresented = true
                        return
                    }
                    model.startRuleFocus(rule.id)
                } label: {
                    Text(roomString("Start"))
                        .font(.suit(.subheadline, weight: .bold))
                        .foregroundStyle(Color.roomOnAccent)
                        .padding(.horizontal, 14)
                        .frame(minWidth: 44, minHeight: 44)
                        .background(Color.roomAccent, in: Capsule())
                }
                .buttonStyle(TactileButtonStyle())
            }
        }
        .padding(.vertical, 12)
    }

    private func armedRuleStatusText(_ entry: AppliedRuleRuntime, shielding: Bool) -> String {
        let rule = entry.rule
        if let until = entry.safetyReleaseUntil, until > .now {
            return roomString("Access restored")
        }
        if rule.effectiveKind == .dailyLimit {
            return shielding
                ? roomString("rule_limit_reached_today")
                : roomString("rule_limit_under", rule.effectiveDailyLimitMinutes)
        }
        if shielding {
            return roomString("Until %@", AppModel.date(minutes: rule.endMinutes).formatted(date: .omitted, time: .shortened))
        }
        if !RestrictionPolicy.isScheduleActive(at: .now, rule: rule) {
            if let next = RestrictionPolicy.nextScheduleStart(after: .now, rule: rule) {
                let time = next.formatted(date: .omitted, time: .shortened)
                return Calendar.current.isDateInToday(next)
                    ? roomString("Starts at %@", time)
                    : roomString("Starts %@ at %@", next.formatted(.dateTime.weekday(.abbreviated)), time)
            }
            return roomString("Scheduled")
        }
        if rule.placeMode == .gps && !entry.insidePlace {
            return roomString("Check your location")
        }
        return roomString("Ready")
    }

    // MARK: - Tab 2: Rules

    private var rulesTab: some View {
        NavigationStack {
            List {
                if dynamicTypeSize.isAccessibilitySize {
                    Section {
                        topSessionBadgeOrRestore(onHomeFocusTab: false)
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 4, trailing: 20))
                }

                if model.errorMessage != nil {
                    Section {
                        actionFeedback
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 8, trailing: 20))
                }

                if let lockedRuleNotice {
                    Section {
                        Text(lockedRuleNotice)
                            .font(.suit(.subheadline, weight: .semibold))
                            .foregroundStyle(Color.roomInk)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(14)
                            .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 8, trailing: 20))
                }

                Section {
                    smartTemplatesStrip
                }
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                .listRowInsets(EdgeInsets(top: 8, leading: 20, bottom: 16, trailing: 20))

                if model.enabledRuleIDs.count >= SharedState.maxConcurrentRules {
                    Section {
                        Text(roomString("rule_limit_slots_full"))
                            .font(.suit(.subheadline, weight: .semibold))
                            .foregroundStyle(Color.roomInk)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(16)
                            .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
                    }
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 12, trailing: 20))
                }

                Section {
                    if model.rules.isEmpty {
                        VStack(alignment: .leading, spacing: 16) {
                            if !dynamicTypeSize.isAccessibilitySize {
                                RoomSpirit(state: .idle)
                                    .frame(width: 72, height: 80)
                                    .accessibilityHidden(true)
                            }
                            Text("No rules yet")
                                .font(.suit(.headline, weight: .bold))
                                .foregroundStyle(Color.roomInk)
                            primaryButton(roomString("Create a rule")) { addRule() }
                        }
                        .padding(20)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .editorialPanel(.roomCard, cornerRadius: 20)
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                        .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 12, trailing: 20))
                    } else {
                        ForEach(model.rules) { rule in
                            let isLocked = model.isRuleLocked(rule.id)
                            ruleRow(rule)
                                .padding(.horizontal, 16)
                                .background(Color.roomCard, in: RoundedRectangle(cornerRadius: 18))
                                .overlay {
                                    RoundedRectangle(cornerRadius: 18)
                                        .strokeBorder(Color.roomLine, lineWidth: 1)
                                }
                                .listRowBackground(Color.clear)
                                .listRowSeparator(.hidden)
                                .listRowInsets(EdgeInsets(top: 5, leading: 20, bottom: 5, trailing: 20))
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    if !isLocked {
                                        Button(role: .destructive) {
                                            ruleToDelete = rule
                                        } label: {
                                            Label(roomString("Delete rule"), systemImage: "trash")
                                        }
                                    }
                                }
                                .contextMenu {
                                    if !isLocked {
                                        Button {
                                            editRule(rule)
                                        } label: {
                                            Label(roomString("Edit"), systemImage: "pencil")
                                        }
                                        Button(role: .destructive) {
                                            ruleToDelete = rule
                                        } label: {
                                            Label(roomString("Delete rule"), systemImage: "trash")
                                        }
                                    }
                                }
                        }
                    }
                } header: {
                    HStack {
                        Text("Your rules")
                            .font(.suit(.title2, weight: .bold))
                            .foregroundStyle(Color.roomInk)
                            .textCase(nil)
                            .accessibilityAddTraits(.isHeader)
                        Spacer()
                        Text(roomString("%d saved", model.rules.count))
                            .font(.suit(.subheadline))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomInkSecondary)
                            .textCase(nil)
                    }
                    .padding(.horizontal, 4)
                    .padding(.bottom, 4)
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(Color.roomCanvas)
            .navigationTitle(roomString("tab_rules"))
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                if !dynamicTypeSize.isAccessibilitySize && hasTopBarSessionControl(onHomeFocusTab: false) {
                    ToolbarItem(placement: .topBarLeading) {
                        topSessionBadgeOrRestore(onHomeFocusTab: false)
                    }
                    .hideSharedBackgroundIfAvailable()
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { addRule() } label: {
                        Label(roomString("New rule"), systemImage: "plus")
                            .labelStyle(.titleAndIcon)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomAction)
                    .frame(minWidth: 44, minHeight: 44)
                }
            }
        }
    }

    private var smartTemplatesStrip: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(roomString("template_section_title"))
                .font(.suit(.title3, weight: .bold))
                .foregroundStyle(Color.roomInk)
                .accessibilityAddTraits(.isHeader)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(SmartRuleTemplate.all) { template in
                        Button {
                            openEditor(from: template)
                        } label: {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    Image(systemName: template.symbol)
                                        .font(.suit(.body, weight: .semibold))
                                        .foregroundStyle(Color.roomAccent)
                                        .frame(width: 36, height: 36)
                                        .background(Color.roomMint, in: RoundedRectangle(cornerRadius: 12))
                                        .accessibilityHidden(true)
                                    Spacer(minLength: 4)
                                    Image(systemName: "plus.circle.fill")
                                        .font(.suit(.title3))
                                        .foregroundStyle(Color.roomAccent)
                                        .accessibilityHidden(true)
                                }

                                Text(roomString(template.nameKey))
                                    .font(.suit(.headline, weight: .bold))
                                    .foregroundStyle(Color.roomInk)
                                    .lineLimit(1)

                                Text(templateSummary(template))
                                    .font(.suit(.subheadline))
                                    .monospacedDigit()
                                    .foregroundStyle(Color.roomInkSecondary)
                                    .lineLimit(2)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .padding(16)
                            .frame(width: dynamicTypeSize.isAccessibilitySize ? 236 : 178, alignment: .leading)
                            .frame(minHeight: 124, alignment: .topLeading)
                            .editorialPanel(.roomCard, cornerRadius: 20)
                        }
                        .buttonStyle(TactileButtonStyle())
                    }
                }
            }
        }
    }

    private func templateSummary(_ template: SmartRuleTemplate) -> String {
        let detail: String
        if template.kind == .dailyLimit {
            detail = roomString("rule_daily_limit_minutes", template.dailyLimitMinutes)
        } else {
            let start = AppModel.date(minutes: template.startMinutes).formatted(date: .omitted, time: .shortened)
            let end = AppModel.date(minutes: template.endMinutes).formatted(date: .omitted, time: .shortened)
            detail = "\(start)–\(end)"
        }
        return "\(detail) · \(lockModeShortLabel(template.lockMode))"
    }

    // MARK: - Tab 3: Insights

    private var insightsTab: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if dynamicTypeSize.isAccessibilitySize {
                        topSessionBadgeOrRestore(onHomeFocusTab: false)
                    }

                    insightsMetricsGrid

                    weeklyFocusChartCard

                    if !model.dailyLimitRules.isEmpty {
                        dailyBudgetsCard
                    }

                    ProJournalContent(
                        goal: goal,
                        isEmbedded: true,
                        onRequestUpgrade: { upgradePaywallPresented = true }
                    )
                }
                .frame(maxWidth: 560, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.top, 8)
                .padding(.bottom, 32)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .background(Color.roomCanvas)
            .navigationTitle(roomString("tab_insights"))
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                if !dynamicTypeSize.isAccessibilitySize && hasTopBarSessionControl(onHomeFocusTab: false) {
                    ToolbarItem(placement: .topBarLeading) {
                        topSessionBadgeOrRestore(onHomeFocusTab: false)
                    }
                    .hideSharedBackgroundIfAvailable()
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button {
                        accountStartInManage = false
                        accountPresented = true
                    } label: {
                        Image(systemName: "person.crop.circle")
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .foregroundStyle(Color.roomInk)
                    .accessibilityLabel("Account & plan")
                }
            }
        }
    }

    private var insightsMetricsGrid: some View {
        let stats = model.insightsSnapshot
        let columns = dynamicTypeSize.isAccessibilitySize
            ? [GridItem(.flexible())]
            : [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)]
        let completionText = stats.completionRatePercent.map { "\($0)%" } ?? "—"

        return LazyVGrid(columns: columns, spacing: 12) {
            insightMetricTile(
                value: formatFocusMinutes(stats.todayMinutes),
                label: roomString("stats_today_label"),
                symbol: "clock.fill"
            )
            insightMetricTile(
                value: formatFocusMinutes(stats.weekMinutes),
                label: roomString("insights_week_label"),
                symbol: "calendar"
            )
            insightMetricTile(
                value: roomString("stats_streak_days", stats.streakDays),
                label: roomString("stats_streak_label"),
                symbol: "flame.fill"
            )
            insightMetricTile(
                value: completionText,
                label: roomString("insights_completion_label"),
                symbol: "checkmark.circle.fill"
            )
        }
    }

    private func insightMetricTile(value: String, label: String, symbol: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Image(systemName: symbol)
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomAccent)
                    .accessibilityHidden(true)
                Text(label)
                    .font(.suit(.subheadline, weight: .medium))
                    .foregroundStyle(Color.roomInkSecondary)
                    .lineLimit(1)
            }
            Text(value)
                .font(.suit(.title2, weight: .bold))
                .monospacedDigit()
                .contentTransition(.numericText())
                .foregroundStyle(Color.roomInk)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .editorialPanel(.roomCard, cornerRadius: 20)
        .accessibilityElement(children: .combine)
    }

    private var weeklyFocusChartCard: some View {
        let points = model.insightsSnapshot.last7Days
        let hasData = points.contains { $0.minutes > 0 }
        let maxMinutes = max(1, points.map(\.minutes).max() ?? 1)
        let activePoint = points.first(where: { $0.dayKey == selectedInsightDayKey }) ?? points.last

        return VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .firstTextBaseline) {
                Text(roomString("insights_chart_title"))
                    .font(.suit(.headline, weight: .bold))
                    .foregroundStyle(Color.roomInk)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                if hasData, let activePoint {
                    Text("\(activePoint.date.formatted(.dateTime.month(.abbreviated).day())) · \(formatFocusMinutes(activePoint.minutes)) · \(activePoint.sessions)")
                        .font(.suit(.subheadline, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(Color.roomAccent)
                }
            }

            if !hasData {
                HStack(spacing: 14) {
                    if !dynamicTypeSize.isAccessibilitySize {
                        RoomSpirit(state: .working)
                            .frame(width: 60, height: 68)
                            .accessibilityHidden(true)
                    }
                    Text(roomString("insights_chart_empty"))
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 8)
            } else {
                HStack(alignment: .bottom, spacing: 6) {
                    ForEach(points) { point in
                        let isSelected = point.dayKey == activePoint?.dayKey
                        let fraction = CGFloat(point.minutes) / CGFloat(maxMinutes)
                        Button {
                            RoomHaptics.selection()
                            withAnimation(reduceMotion ? nil : .snappy(duration: 0.22)) {
                                selectedInsightDayKey = point.dayKey
                            }
                        } label: {
                            VStack(spacing: 8) {
                                ZStack(alignment: .bottom) {
                                    Capsule()
                                        .fill(Color.roomLine.opacity(0.6))
                                        .frame(width: 18, height: 104)
                                    Capsule()
                                        .fill(isSelected ? Color.roomAccent : (point.minutes > 0 ? Color.roomAccent.opacity(0.45) : Color.roomOutline))
                                        .frame(width: 18, height: 104)
                                        .scaleEffect(
                                            x: 1,
                                            y: point.minutes > 0 ? max(0.10, fraction) : 0.06,
                                            anchor: .bottom
                                        )
                                        .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph, value: point.minutes)
                                }
                                Text(point.shortWeekday)
                                    .font(.suit(.caption, weight: isSelected ? .bold : .medium))
                                    .foregroundStyle(isSelected ? Color.roomInk : Color.roomInkSecondary)
                                    .lineLimit(1)
                            }
                            .frame(maxWidth: .infinity, minHeight: 136, alignment: .bottom)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("\(point.date.formatted(.dateTime.weekday(.wide).month(.abbreviated).day())), \(formatFocusMinutes(point.minutes))")
                        .accessibilityAddTraits(isSelected ? .isSelected : [])
                    }
                }
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .editorialPanel(.roomCard, cornerRadius: 20)
    }

    private var dailyBudgetsCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(roomString("insights_budgets_title"))
                .font(.suit(.headline, weight: .bold))
                .foregroundStyle(Color.roomInk)
                .accessibilityAddTraits(.isHeader)

            ForEach(Array(model.dailyLimitRules.enumerated()), id: \.element.id) { idx, rule in
                if idx > 0 { Divider().overlay(Color.roomLine) }
                let entry = model.runtime(for: rule.id)
                let todayKey = FocusStatsStore.dayKey(for: .now)
                let reached = entry?.isDailyLimitReached(at: .now) == true
                let used = entry?.budgetDayKey == todayKey ? (entry?.budgetUsedMinutesToday ?? 0) : 0
                let limit = rule.effectiveDailyLimitMinutes
                let fraction: Double = reached
                    ? 1.0
                    : (used > 0 ? min(1.0, Double(used) / Double(limit)) : 0.0)

                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(rule.name)
                            .font(.suit(.subheadline, weight: .bold))
                            .foregroundStyle(Color.roomInk)
                        Spacer(minLength: 8)
                        Text(roomString("rule_daily_limit_minutes", limit))
                            .font(.suit(.subheadline, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomInkSecondary)
                    }
                    ProgressView(value: fraction)
                        .progressViewStyle(RoomProgressStyle())
                    Text(dailyBudgetStatusLine(entry: entry, rule: rule, reached: reached, used: used, limit: limit))
                        .font(.suit(.caption))
                        .monospacedDigit()
                        .foregroundStyle(reached ? Color.roomWarning : Color.roomInkSecondary)
                }
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .editorialPanel(.roomCard, cornerRadius: 20)
    }

    private func dailyBudgetStatusLine(
        entry: AppliedRuleRuntime?,
        rule: FocusRule,
        reached: Bool,
        used: Int,
        limit: Int
    ) -> String {
        guard entry != nil else { return roomString("Paused") }
        if reached { return roomString("rule_limit_reached_today") }
        if used > 0 {
            return "\(formatFocusMinutes(used)) / \(formatFocusMinutes(limit))"
        }
        return roomString("rule_limit_under", limit)
    }

    // MARK: - Welcome & Setup Screens

    private var welcomeScreen: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                VStack(alignment: .leading, spacing: 12) {
                    Text(roomString("welcome_headline"))
                        .font(.suit(dynamicTypeSize.isAccessibilitySize ? .title : .largeTitle, weight: .bold))
                        .foregroundStyle(Color.roomInk)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Text(roomString("welcome_subtitle"))
                        .font(.suit(.body))
                        .foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                WelcomeProofChips()

                WelcomeHeroPreview()
            }
            .frame(maxWidth: 560, alignment: .leading)
            .padding(.horizontal, 24).padding(.vertical, 28)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 4) {
                primaryButton(roomString("Get started")) {
                    if FirebaseApp.app() != nil {
                        Analytics.logEvent("welcome_started", parameters: nil)
                    }
                    welcomeDismissed = true
                    if account.hasAppAccess || expiredPaywallDismissed {
                        enterUnlockedDestination()
                    }
                }
                Button(roomString("Already subscribed? Sign in")) {
                    accountStartInManage = true
                    accountPresented = true
                }
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(Color.roomAccent)
                .frame(minHeight: 44)
            }.bottomBarStyle()
        }
    }

    private var goal: FocusGoal { FocusGoal(rawValue: goalRaw) ?? .work }

    private var permissionScreen: some View {
        setupScreen(
            title: model.screenTimeAuthorized ? roomString("You’re connected.") : roomString("Connect Screen Time"),
            detail: model.screenTimeAuthorized ? nil : roomString("Allow Screen Time to block your selected apps."),
            actionTitle: permissionActionTitle,
            actionEnabled: !isRequestingPermission,
            action: handlePermissionAction
        ) {
            HStack(spacing: 14) {
                Image(systemName: model.screenTimeAuthorized ? "checkmark.circle" : "shield.lefthalf.filled")
                    .font(.suit(.title2))
                    .foregroundStyle(Color.roomAction)
                    .accessibilityHidden(true)
                Text(model.screenTimeAuthorized ? roomString("Connected") : model.screenTimeStatusText)
                    .font(.suit(.headline)).foregroundStyle(Color.roomInk)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(22)
            .editorialPanel(model.screenTimeAuthorized ? .roomMint : .roomButter, outlined: false)
            if !model.screenTimeAuthorized && model.screenTimeStatus == .denied,
               let settingsURL = URL(string: UIApplication.openSettingsURLString) {
                Link("Open Settings", destination: settingsURL)
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomAccent)
                    .frame(minHeight: 44)
            }
            actionFeedback
        }
    }

    private var targetsScreen: some View {
        setupScreen(
            title: roomString("Choose apps to put aside"),
            detail: roomString("Keep essentials like calls, maps, banking, and authentication available. Review category selections too."),
            actionTitle: model.selectionCount == 0
                ? roomString("Choose apps first")
                : roomString("Continue"),
            actionEnabled: model.selectionCount > 0,
            action: { screen = .schedule }
        ) {
            Button {
                model.requestTargetSelection()
            } label: {
                HStack(spacing: 16) {
                    Image(systemName: "square.stack.3d.up.fill")
                        .font(.suit(.title2))
                        .foregroundStyle(Color.roomInk)
                        .frame(width: 46, height: 46)
                        .background(Color.roomMint)
                        .clipShape(RoundedRectangle(cornerRadius: 16))

                    VStack(alignment: .leading, spacing: 4) {
                        Text(model.selectionCount == 0
                            ? roomString("Choose apps")
                            : roomString("Choose again"))
                            .font(.suit(.headline))
                            .foregroundStyle(Color.roomInk)
                        Text(model.selectionCount == 0
                            ? roomString("Nothing selected yet")
                            : model.selectionCount == 1
                                ? roomString("1 selected item")
                                : roomString("%d selected items", model.selectionCount))
                            .font(.suit(.subheadline))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomInkSecondary)
                    }

                    Spacer(minLength: 8)
                    Image(systemName: "chevron.right")
                        .font(.suit(.subheadline, weight: .bold))
                        .foregroundStyle(Color.roomInkTertiary)
                }
                .padding(18)
                .editorialPanel(cornerRadius: 16)
            }
            .buttonStyle(.plain)
        }
    }

    private var placeMapPicker: some View {
        let mapButtons = Group {
            Button {
                guard let coordinate = mapCenter else { return }
                model.selectPlace(coordinate)
            } label: {
                Label("Use map center", systemImage: "scope")
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }.disabled(mapCenter == nil)
            Button {
                mapPosition = .userLocation(followsHeading: false, fallback: mapPosition)
                model.requestCurrentPlace()
            } label: {
                Label(roomString("Current location"), systemImage: "location")
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
        }
        return VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    TextField("Search places or addresses", text: $placeQuery)
                        .foregroundStyle(Color.roomInk)
                        .submitLabel(.search)
                        .onSubmit { searchPlaces() }
                    Button { searchPlaces() } label: {
                        Image(systemName: "magnifyingglass").frame(minWidth: 44, minHeight: 44)
                    }
                    .accessibilityLabel("Search places")
                    .disabled(placeQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .font(.suit(.body))
                .padding(.leading, 14)
                .roomField()
                .onChange(of: placeQuery) {
                    placeSearch?.cancel()
                    placeSearchID = UUID()
                    placeResults = []
                    placeSearchMessage = nil
                }
                if let placeSearchMessage {
                    Text(placeSearchMessage).font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                }
                ForEach(placeResults.indices, id: \.self) { index in
                    let item = placeResults[index]
                    Button {
                        model.selectPlace(item.placemark.coordinate)
                        centerMap(on: item.placemark.coordinate)
                        placeResults = []
                        placeSearchMessage = nil
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(item.name ?? roomString("Focus place")).font(.suit(.headline))
                            if let address = item.placemark.title {
                                Text(address).font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                            }
                        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }.buttonStyle(.plain)
                }
            }.padding(16)
            MapReader { proxy in
                Map(position: $mapPosition) {
                    UserAnnotation()
                    if let coordinate = model.draftPlaceCoordinate {
                        MapCircle(center: coordinate, radius: 150)
                            .foregroundStyle(Color.roomAccent.opacity(0.18))
                            .stroke(Color.roomAccent, lineWidth: 2)
                        Marker(roomString("Focus place"), coordinate: coordinate)
                            .tint(Color.roomAccent)
                    }
                }
                .mapStyle(.standard(elevation: .flat))
                .onMapCameraChange(frequency: .onEnd) { context in
                    mapCenter = context.region.center
                    mapSpan = context.region.span
                }
                .overlay {
                    Image(systemName: "plus").foregroundStyle(Color.roomInk)
                        .padding(6).background(.regularMaterial, in: Circle())
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
                .mapControls {
                    MapCompass()
                    MapScaleView()
                }
                .simultaneousGesture(
                    SpatialTapGesture().onEnded { value in
                        guard let coordinate = proxy.convert(value.location, from: .local) else { return }
                        preserveSpanOnNextCenter = true
                        model.selectPlace(coordinate)
                        centerMap(on: coordinate, preserveSpan: true)
                    }
                )
                .accessibilityLabel(roomString("Focus place map"))
                .accessibilityHint(roomString("Tap the map or use your current location."))
            }
            .frame(height: 260)

            VStack(alignment: .leading, spacing: 14) {
                Label(model.placeConfigured ? roomString("150 m place selected") : roomString("Tap the map to choose"),
                      systemImage: model.placeConfigured ? "checkmark.circle" : "hand.tap")
                    .font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                Group {
                    if dynamicTypeSize.isAccessibilitySize {
                        VStack(alignment: .leading, spacing: 12) { mapButtons }
                    } else {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 12) { mapButtons }
                            VStack(alignment: .leading, spacing: 12) { mapButtons }
                        }
                    }
                }.font(.suit(.body, weight: .medium)).buttonStyle(RoomSecondaryActionStyle(horizontalPadding: 8))
            }.padding(16).background(Color.roomCard)
        }
        .editorialPanel()
        .onDisappear { placeSearch?.cancel(); placeSearchID = UUID() }
        .onAppear {
            if let coordinate = model.draftPlaceCoordinate {
                centerMap(on: coordinate)
            }
        }
        .onChange(of: draftPlaceCoordinateSignature) {
            if let coordinate = model.draftPlaceCoordinate {
                centerMap(on: coordinate, preserveSpan: preserveSpanOnNextCenter)
                preserveSpanOnNextCenter = false
            }
        }
    }

    private func searchPlaces() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
        let query = placeQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return }
        placeSearch?.cancel()
        let requestID = UUID()
        placeSearchID = requestID
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        if let center = mapCenter {
            request.region = MKCoordinateRegion(center: center, latitudinalMeters: 10_000, longitudinalMeters: 10_000)
        }
        let search = MKLocalSearch(request: request)
        placeSearch = search
        placeResults = []
        placeSearchMessage = roomString("Searching…")
        Task { @MainActor in
            do {
                let response = try await search.start()
                guard placeSearchID == requestID else { return }
                placeResults = Array(response.mapItems.prefix(6))
                placeSearchMessage = placeResults.isEmpty ? roomString("No places found. Try another name or address.") : nil
            } catch {
                guard placeSearchID == requestID else { return }
                placeSearchMessage = roomString("Search unavailable. Try again or choose on the map.")
            }
        }
    }

    private var draftPlaceCoordinateSignature: String? {
        model.draftPlaceCoordinate.map { "\($0.latitude),\($0.longitude)" }
    }

    private func centerMap(on coordinate: CLLocationCoordinate2D, preserveSpan: Bool = false) {
        if preserveSpan, let mapSpan {
            mapPosition = .region(MKCoordinateRegion(center: coordinate, span: mapSpan))
            return
        }
        mapPosition = .region(MKCoordinateRegion(
            center: coordinate,
            latitudinalMeters: 700,
            longitudinalMeters: 700
        ))
    }

    private func resetPlaceSearchState() {
        placeSearch?.cancel()
        placeSearch = nil
        placeSearchID = UUID()
        placeQuery = ""
        placeResults = []
        placeSearchMessage = nil
        mapCenter = nil
        mapSpan = nil
        mapPosition = .userLocation(followsHeading: false, fallback: .automatic)
    }

    private var scheduleScreen: some View {
        let canSave: Bool = {
            guard model.days != 0 else { return false }
            if model.ruleKind == .dailyLimit {
                return (5...720).contains(model.dailyLimitMinutes)
            }
            return scheduleIsValid && (placeMode == .anywhere || model.placeConfigured)
        }()

        return ScrollViewReader { scrollProxy in
            setupScreen(
                title: roomString("Choose your schedule"),
                actionTitle: roomString("Save rule"),
                actionEnabled: canSave,
                action: saveAndFinish
            ) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Rule name")
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomInkSecondary)
                    TextField("e.g. Work time or Wind-down", text: $model.ruleName)
                        .textInputAutocapitalization(.words)
                        .font(.suit(.body))
                        .foregroundStyle(Color.roomInk)
                        .padding(16)
                        .roomField()
                }

                Picker(roomString("rule_kind_schedule"), selection: $model.ruleKind) {
                    Text(roomString("rule_kind_schedule")).tag(RuleKind.schedule)
                    Text(roomString("rule_kind_daily_limit")).tag(RuleKind.dailyLimit)
                }
                .pickerStyle(.segmented)
                .onChange(of: model.ruleKind) { _, newKind in
                    RoomHaptics.selection()
                    if newKind == .dailyLimit {
                        placeMode = .anywhere
                        model.autoStart = false
                    }
                }

                dayPicker

                if model.days == 0 {
                    Label("Choose at least one day.", systemImage: "exclamationmark.circle.fill")
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomWarning)
                }

                if model.ruleKind == .schedule {
                    VStack(spacing: 0) {
                        DatePicker("Start", selection: $model.startTime, displayedComponents: .hourAndMinute)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 12)
                        Divider().overlay(Color.roomLine)
                        DatePicker("End", selection: $model.endTime, displayedComponents: .hourAndMinute)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 12)
                    }
                    .font(.suit(.body, weight: .semibold))
                    .foregroundStyle(Color.roomInk)
                    .editorialPanel()

                    if !scheduleIsValid && model.days != 0 {
                        Label("Choose a focus window of at least 15 minutes.", systemImage: "exclamationmark.circle.fill")
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomWarning)
                    }
                    if AppModel.minutes(from: model.endTime) < AppModel.minutes(from: model.startTime) {
                        Text("Ends the next day.")
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomInkSecondary)
                    }

                    VStack(alignment: .leading, spacing: 12) {
                        Toggle("Trigger at a place (optional)", isOn: Binding(
                            get: { placeMode == .gps },
                            set: { enabled in
                                RoomHaptics.selection()
                                if enabled && !ProAccessGate.canUsePlaceMode(hasFullAccess: account.hasAppAccess) {
                                    upgradePaywallPresented = true
                                    return
                                }
                                withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                                    placeMode = enabled ? .gps : .anywhere
                                    if enabled { model.autoStart = false }
                                }
                                if enabled {
                                    Task { @MainActor in
                                        try? await Task.sleep(for: .milliseconds(120))
                                        withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.routePush) {
                                            scrollProxy.scrollTo("schedule.placeSection", anchor: .top)
                                        }
                                    }
                                }
                            }
                        ))
                        .font(.suit(.body, weight: .semibold))
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                        .editorialPanel(placeMode == .gps ? .roomMint : .roomCard, cornerRadius: 16)
                        .id("schedule.placeSection")

                        if placeMode == .gps {
                            if !model.placeConfigured {
                                Label(roomString("Choose a place before saving this rule."), systemImage: "mappin.and.ellipse")
                                    .font(.suit(.subheadline, weight: .medium))
                                    .foregroundStyle(Color.roomWarning)
                            }
                            placeMapPicker
                                .transition(reduceMotion ? .identity : .opacity.combined(with: .move(edge: .top)))
                            if !model.hasRequiredLocationPermission {
                                Text("Requires Always and Precise Location. Detection timing varies.")
                                    .font(.suit(.subheadline))
                                    .foregroundStyle(Color.roomInkSecondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            if model.placeConfigured && !model.gpsPlaceReady {
                                Button(model.gpsNeedsSettings ? roomString("Open Location Settings") : roomString("Allow location")) {
                                    if model.gpsNeedsSettings {
                                        if let url = URL(string: UIApplication.openSettingsURLString) {
                                            UIApplication.shared.open(url)
                                        }
                                    } else {
                                        model.requestPlaceAuthorization()
                                    }
                                }
                                .roomSecondaryAction()
                            }
                        } else {
                            Toggle(roomString("rule_auto_start_toggle"), isOn: $model.autoStart)
                                .font(.suit(.body, weight: .semibold))
                                .padding(.horizontal, 16)
                                .padding(.vertical, 12)
                                .editorialPanel(model.autoStart ? .roomMint : .roomCard, cornerRadius: 16)
                                .onChange(of: model.autoStart) { _, _ in
                                    RoomHaptics.selection()
                                }
                        }
                    }
                } else {
                    dailyLimitBudgetSection
                }

                LockModePicker(
                    selection: $model.lockMode,
                    includeAppDeletionNote: true,
                    hasFullAccess: account.hasAppAccess,
                    onRequestUpgrade: { upgradePaywallPresented = true }
                )
                    .onChange(of: model.lockMode) { oldMode, newMode in
                        if oldMode == .deepLock && newMode != .deepLock {
                            model.preventAppRemoval = false
                        }
                    }

                if model.lockMode != .deepLock {
                    VStack(alignment: .leading, spacing: 10) {
                        Toggle("Prevent app deletion during blocking", isOn: $model.preventAppRemoval)
                            .font(.suit(.body, weight: .semibold))
                        if model.preventAppRemoval {
                            Text("Restricts deleting any app while this rule is blocking. This does not lock your iPhone. You can revoke Screen Time access in Settings. Emergency recovery is free.")
                                .font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .padding(18).editorialPanel(Color.roomButter, outlined: false)
                }

                actionFeedback
            }
        }
    }

    private var dailyLimitBudgetSection: some View {
        let presets = [15, 30, 45, 60, 90, 120]
        let columns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 104 : 74), spacing: 8)]
        return VStack(alignment: .leading, spacing: 14) {
            Text(roomString("rule_daily_limit_minutes", model.dailyLimitMinutes))
                .font(.suit(.headline, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(Color.roomInk)

            LazyVGrid(columns: columns, spacing: 8) {
                ForEach(presets, id: \.self) { option in
                    let selected = model.dailyLimitMinutes == option
                    Button {
                        RoomHaptics.selection()
                        model.dailyLimitMinutes = option
                    } label: {
                        Text(roomString("%d min", option))
                            .font(.suit(.subheadline, weight: .semibold))
                            .monospacedDigit()
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(selected ? Color.roomAccent : Color.roomCanvas, in: Capsule())
                            .overlay {
                                if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                            }
                            .foregroundStyle(selected ? Color.roomCanvas : Color.roomInk)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }

            Stepper(value: $model.dailyLimitMinutes, in: 5...720, step: 5) {
                Text(roomString("%d min", model.dailyLimitMinutes))
                    .font(.suit(.body, weight: .semibold))
                    .monospacedDigit()
            }
            .frame(minHeight: 44)
            .onChange(of: model.dailyLimitMinutes) { _, _ in
                RoomHaptics.selection()
            }
        }
        .padding(18)
        .editorialPanel(.roomCard, cornerRadius: 20)
    }

    private var dayPicker: some View {
        let symbols = Calendar.current.shortWeekdaySymbols
        let columns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 96 : 40), spacing: 8)]
        return VStack(alignment: .leading, spacing: 10) {
            Text("Days").font(.suit(.subheadline, weight: .semibold)).foregroundStyle(Color.roomInkSecondary)
            LazyVGrid(columns: columns, spacing: 8) {
                ForEach(Self.mondayFirstWeekdays, id: \.self) { weekday in
                    let bit = RestrictionPolicy.dayBit(weekday: weekday)
                    let on = model.days & bit != 0
                    Button {
                        RoomHaptics.selection()
                        model.days ^= bit
                    } label: {
                        Text(symbols[weekday - 1])
                            .font(.suit(.subheadline, weight: .semibold))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(on ? Color.roomAccent : Color.roomCard, in: Capsule())
                            .overlay { if !on { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) } }
                            .foregroundStyle(on ? Color.roomCanvas : Color.roomInk)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Calendar.current.weekdaySymbols[weekday - 1])
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
        }
    }

    private static let mondayFirstWeekdays = [2, 3, 4, 5, 6, 7, 1]

    private func daysSummary(_ days: Int) -> String {
        switch days {
        case RestrictionPolicy.everyDay: return roomString("Every day")
        case RestrictionPolicy.weekdays: return roomString("Weekdays")
        case RestrictionPolicy.everyDay ^ RestrictionPolicy.weekdays: return roomString("Weekends")
        default:
            let symbols = Calendar.current.shortWeekdaySymbols
            return Self.mondayFirstWeekdays.filter { days & RestrictionPolicy.dayBit(weekday: $0) != 0 }
                .map { symbols[$0 - 1] }.joined(separator: ", ")
        }
    }

    // MARK: - Helpers & Rule Row

    private func formatFocusMinutes(_ minutes: Int) -> String {
        if minutes >= 60 {
            let hours = minutes / 60
            let rem = minutes % 60
            return rem == 0 ? roomString("stats_hours_short", hours) : roomString("stats_hours_minutes_short", hours, rem)
        }
        return roomString("%d min", minutes)
    }

    private var suggestedRule: FocusRule? {
        model.rules.first(where: { $0.id == model.activeRuleID }) ?? model.rules.first
    }

    private var homeSpiritState: RoomSpiritState {
        if model.errorMessage != nil { return .failed }
        if model.isCheckingPlace { return .working }
        if model.intervalState?.phase == .rest { return .recovered }
        return .home(
            focused: model.isFocused || model.quickEndsAt != nil,
            needsAction: homeNeedsAction,
            recovered: SharedState.safetyReleased && !model.activeRuntimes.isEmpty,
            reaction: roomieReaction
        )
    }

    @discardableResult
    private func activate(_ rule: FocusRule) -> Bool {
        guard rule.placeMode != .nfc else { editRule(rule); return false }
        guard ProAccessGate.canEnableRule(
            hasFullAccess: account.hasAppAccess,
            enabledCount: model.enabledRuleIDs.count,
            isAlreadyEnabled: model.enabledRuleIDs.contains(rule.id),
            lockMode: rule.effectiveLockMode,
            placeMode: rule.placeMode
        ) else {
            account.refreshStarterAccess()
            upgradePaywallPresented = true
            return false
        }
        let activated = model.setRuleEnabled(rule.id, enabled: true)
        if activated {
            placeMode = rule.placeMode
            roomieReaction = .confirmed
        }
        return activated
    }

    private func recordVisit() {
        let now = Date().timeIntervalSince1970
        if lastVisit > 0 && now - lastVisit >= 48 * 60 * 60 && !model.rules.isEmpty {
            roomieReaction = .returning
        }
        lastVisit = now
    }

    @ViewBuilder
    private var actionFeedback: some View {
        if let error = model.errorMessage {
            Text(error)
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(Color.roomInk)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
                .editorialPanel(Color.roomButter, outlined: false)
        }
    }

    private func ruleKindIcon(_ rule: FocusRule) -> String {
        if rule.effectiveKind == .dailyLimit { return "hourglass" }
        return rule.placeMode == .anywhere ? "clock.fill" : "location.fill"
    }

    private func ruleRow(_ rule: FocusRule) -> some View {
        let entry = model.runtime(for: rule.id)
        let isEnabled = entry != nil
        let isLocked = model.isRuleLocked(rule.id)
        let hasChanges = model.hasUnappliedChanges(rule.id)
        let isPaused = entry?.safetyReleaseUntil.map { $0 > .now } ?? false
        let tint: Color = hasChanges || rule.placeMode == .nfc ? .roomButter : isEnabled ? .roomMint : .roomCard

        return VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .center, spacing: 12) {
                Button {
                    if isLocked {
                        RoomHaptics.warning()
                        lockedRuleNotice = roomString("lock_mode_active_edit_blocked")
                    } else {
                        lockedRuleNotice = nil
                        editRule(rule)
                    }
                } label: {
                    HStack(alignment: .top, spacing: 14) {
                        Image(systemName: ruleKindIcon(rule))
                            .font(.suit(.body, weight: .semibold))
                            .foregroundStyle(Color.roomInk)
                            .frame(width: 40, height: 40)
                            .background(tint)
                            .clipShape(RoundedRectangle(cornerRadius: 14))
                            .overlay {
                                RoundedRectangle(cornerRadius: 14)
                                    .strokeBorder(Color.roomOutline, lineWidth: 1)
                            }
                            .accessibilityHidden(true)

                        VStack(alignment: .leading, spacing: 4) {
                            Text(rule.name)
                                .font(.suit(.headline, weight: .bold))
                                .foregroundStyle(Color.roomInk)
                                .fixedSize(horizontal: false, vertical: true)
                            if rule.placeMode == .nfc {
                                Text("Choose a place to use this rule")
                                    .font(.suit(.subheadline))
                                    .foregroundStyle(Color.roomWarning)
                            } else if hasChanges || isEnabled {
                                Text(hasChanges ? roomString("Unapplied changes") : isPaused ? roomString("Paused") : roomString("Active"))
                                    .font(.suit(.subheadline, weight: .bold))
                                    .foregroundStyle(hasChanges ? Color.roomWarning : Color.roomAccent)
                            }
                            Text("\(ruleSummaryText(rule)) · \(lockModeShortLabel(rule.effectiveLockMode))")
                                .font(.suit(.subheadline, weight: .medium))
                                .monospacedDigit()
                                .foregroundStyle(Color.roomInkSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint(isLocked ? roomString("lock_mode_active_edit_blocked") : roomString("Edit this saved rule. Changes are applied separately."))

                if isLocked {
                    Image(systemName: "lock.fill")
                        .font(.suit(.subheadline, weight: .bold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minWidth: 44, minHeight: 44)
                        .accessibilityLabel(roomString("lock_mode_deep_title"))
                } else {
                    Toggle(isOn: Binding(
                        get: { isEnabled },
                        set: { desired in
                            if desired {
                                if rule.placeMode == .nfc {
                                    editRule(rule)
                                    return
                                }
                                guard ProAccessGate.canEnableRule(
                                    hasFullAccess: account.hasAppAccess,
                                    enabledCount: model.enabledRuleIDs.count,
                                    isAlreadyEnabled: isEnabled,
                                    lockMode: rule.effectiveLockMode,
                                    placeMode: rule.placeMode
                                ) else {
                                    account.refreshStarterAccess()
                                    upgradePaywallPresented = true
                                    return
                                }
                                _ = model.setRuleEnabled(rule.id, enabled: true)
                            } else {
                                if let runtimeEntry = model.runtime(for: rule.id),
                                   model.isRuntimeEntryShielding(runtimeEntry),
                                   runtimeEntry.rule.effectiveLockMode == .cooldown,
                                   !needsRecovery {
                                    pendingReleaseRuleID = rule.id
                                    pendingReleaseAction = .disable
                                    safetyReleasePresented = true
                                } else {
                                    _ = model.setRuleEnabled(rule.id, enabled: false)
                                }
                            }
                        }
                    )) {
                        EmptyView()
                    }
                    .labelsHidden()
                    .tint(Color.roomAccent)
                    .frame(minHeight: 44)
                    .accessibilityLabel(rule.name)
                }
            }

            if !isLocked && (hasChanges || isPaused) {
                HStack(spacing: 16) {
                    if hasChanges {
                        Button {
                            guard ProAccessGate.canEnableRule(
                                hasFullAccess: account.hasAppAccess,
                                enabledCount: model.enabledRuleIDs.count,
                                isAlreadyEnabled: isEnabled,
                                lockMode: rule.effectiveLockMode,
                                placeMode: rule.placeMode
                            ) else {
                                account.refreshStarterAccess()
                                upgradePaywallPresented = true
                                return
                            }
                            if let runtimeEntry = model.runtime(for: rule.id),
                               model.isRuntimeEntryShielding(runtimeEntry),
                               runtimeEntry.rule.effectiveLockMode == .cooldown,
                               !needsRecovery {
                                pendingReleaseRuleID = rule.id
                                pendingReleaseAction = .applyChanges
                                safetyReleasePresented = true
                            } else {
                                _ = model.applyRuleChanges(rule.id)
                            }
                        } label: {
                            Text(rule.placeMode == .nfc ? roomString("Choose a place") : roomString("Apply changes"))
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .font(.suit(.subheadline, weight: .bold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minWidth: 44, minHeight: 44)
                    } else if isPaused {
                        Button {
                            guard ProAccessGate.canEnableRule(
                                hasFullAccess: account.hasAppAccess,
                                enabledCount: model.enabledRuleIDs.count,
                                isAlreadyEnabled: isEnabled,
                                lockMode: rule.effectiveLockMode,
                                placeMode: rule.placeMode
                            ) else {
                                account.refreshStarterAccess()
                                upgradePaywallPresented = true
                                return
                            }
                            _ = model.applyRuleChanges(rule.id)
                        } label: {
                            Text(roomString("Resume rule"))
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .font(.suit(.subheadline, weight: .bold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minWidth: 44, minHeight: 44)
                    }
                    Spacer(minLength: 0)
                }
            }
        }
        .padding(.vertical, 14)
    }

    private func ruleSummaryText(_ rule: FocusRule) -> String {
        if rule.effectiveKind == .dailyLimit {
            return "\(roomString("rule_daily_limit_minutes", rule.effectiveDailyLimitMinutes)) · \(daysSummary(rule.activeDays))"
        }
        return ruleScheduleSummary(rule)
    }

    private func setupScreen<Content: View>(
        title: String,
        detail: String? = nil,
        actionTitle: String,
        actionEnabled: Bool = true,
        action: @escaping () -> Void,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(spacing: 0) {
            setupHeader

            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 14) {
                        if screen == .permission {
                            RoomSpirit(state: setupSpiritState)
                                .frame(width: 64, height: 58)
                                .accessibilityHidden(true)
                        }
                        Text(title)
                            .font(.suit(dynamicTypeSize.isAccessibilitySize ? .title2 : .title, weight: .bold))
                            .foregroundStyle(Color.roomInk)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityAddTraits(.isHeader)
                        if let detail {
                            Text(detail).font(.suit(.body))
                                .foregroundStyle(Color.roomInkSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }

                    content()
                }
                .frame(maxWidth: 560, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 28)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) {
                Divider().overlay(Color.roomLine)
                primaryButton(actionTitle, enabled: actionEnabled, action: action)
                    .bottomBarStyle()
            }
            .background(Color.roomCanvas)
        }
    }

    private var currentSetupStep: SetupStep? {
        switch screen {
        case .permission: return .permission
        case .targets: return .targets
        case .schedule: return .schedule
        default: return nil
        }
    }

    private var setupHeader: some View {
        let canReturnHome = onboardingCompleted || !model.rules.isEmpty
        let showsBack = currentSetupStep.map {
            SetupFlowPolicy.showsBackButton(
                step: $0,
                includesPermission: setupIncludesPermission,
                canReturnHome: canReturnHome
            )
        } ?? true
        return VStack(spacing: 12) {
            HStack {
                if showsBack {
                    Button {
                        switch screen {
                        case .permission:
                            cancelEditing()
                        case .targets:
                            if setupIncludesPermission { screen = .permission }
                            else { cancelEditing() }
                        case .schedule:
                            screen = .targets
                        default:
                            screen = .home
                        }
                    } label: {
                        Label("Back", systemImage: "chevron.left")
                            .font(.suit(.subheadline, weight: .semibold))
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .foregroundStyle(Color.roomAccent)
                    .accessibilityLabel("Back")
                } else {
                    Color.clear.frame(width: 44, height: 44)
                }

                Spacer()

                if dynamicTypeSize.isAccessibilitySize, let progress = setupProgress {
                    Text("\(progress.current) / \(progress.total)")
                        .font(.suit(.subheadline, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(Color.roomInkSecondary)
                    Spacer()
                }

                if canReturnHome {
                    Button("Cancel") { cancelEditing() }
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minWidth: 44, minHeight: 44)
                } else {
                    Color.clear.frame(width: 44, height: 44)
                }
            }
            .overlay {
                if !dynamicTypeSize.isAccessibilitySize, let progress = setupProgress {
                    Text("\(progress.current) / \(progress.total)")
                        .font(.suit(.subheadline, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(Color.roomInkSecondary)
                }
            }

            if let progress = setupProgress {
                ProgressView(value: Double(progress.current), total: Double(progress.total))
                    .progressViewStyle(RoomProgressStyle())
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 4)
    }

    private var setupProgress: (current: Int, total: Int)? {
        let step: SetupStep
        switch screen {
        case .permission: step = .permission
        case .targets: step = .targets
        case .schedule: step = .schedule
        default: return nil
        }
        return SetupFlowPolicy.progress(
            step: step,
            includesPermission: setupIncludesPermission,
            permissionOnly: permissionDestination == .home
        )
    }

    private func primaryButton(_ title: String, enabled: Bool = true, inverted: Bool = false, action: @escaping () -> Void) -> some View {
        RoomPrimaryButton(title: title, enabled: enabled, inverted: inverted, action: action)
    }

    private var permissionActionTitle: String {
        if isRequestingPermission { return roomString("Connecting…") }
        if model.screenTimeAuthorized {
            return permissionDestination == .home ? roomString("Go home") : roomString("Choose apps")
        }
#if targetEnvironment(simulator)
        return roomString("Choose apps")
#else
        if model.screenTimeStatus == .denied { return roomString("Try again") }
        return roomString("Continue")
#endif
    }

    private func handlePermissionAction() {
        guard !isRequestingPermission else { return }
        if model.screenTimeAuthorized {
            screen = permissionDestination
            return
        }
        isRequestingPermission = true
        let destination = permissionDestination
        Task {
            let approved = await model.requestScreenTimeAuthorization()
            isRequestingPermission = false
            if approved && screen == .permission && permissionDestination == destination {
                screen = destination
            }
        }
    }

    private var scheduleIsValid: Bool {
        RestrictionPolicy.intervalMinutes(
            start: AppModel.minutes(from: model.startTime),
            end: AppModel.minutes(from: model.endTime)
        ) >= 15 && model.days != 0
    }

    private var needsRecovery: Bool {
        if SharedState.rulesStorageError { return true }
        let hasGPSActive = model.activeRuntimes.contains { $0.rule.placeMode == .gps }
            || model.activeRule?.placeMode == .gps
        guard hasGPSActive else { return !model.screenTimeAuthorized }
        return !model.screenTimeAuthorized
            || model.locationStatus == .denied
            || model.locationStatus == .restricted
            || model.placeMonitoringNeedsAttention
    }

    private var homeNeedsAction: Bool {
        model.errorMessage != nil || needsRecovery
    }

    private var setupSpiritState: RoomSpiritState {
        if model.errorMessage != nil { return .needsAction }
        if isRequestingPermission { return .working }
        return model.screenTimeAuthorized ? .confirmed : .attentive
    }

    private func enterUnlockedDestination() {
        resetPlaceSearchState()
        let postStep = HardPaywallPolicy.postUnlockStep(
            onboardingCompleted: onboardingCompleted,
            hasRules: !model.rules.isEmpty,
            storageError: SharedState.rulesStorageError,
            screenTimeAuthorized: model.screenTimeAuthorized
        )
        switch postStep {
        case .permission:
            model.beginNewRuleDraft()
            placeMode = .anywhere
            setupIncludesPermission = true
            permissionDestination = .targets
            screen = .permission
        case .targets:
            model.beginNewRuleDraft()
            placeMode = .anywhere
            setupIncludesPermission = false
            permissionDestination = .targets
            screen = .targets
        case .schedule:
            screen = .schedule
        case nil:
            screen = .home
        }
    }

    private func saveAndFinish() {
        if model.saveRule(placeMode: placeMode) {
            resetPlaceSearchState()
            onboardingCompleted = true
            setupIncludesPermission = false
            roomieReaction = .celebrating
            if FirebaseApp.app() != nil {
                Analytics.logEvent("rule_saved", parameters: nil)
            }
            screen = .home
            selectedTab = .rules
        }
    }

    private func ruleScheduleSummary(_ rule: FocusRule) -> String {
        let start = AppModel.date(minutes: rule.startMinutes)
        let end = AppModel.date(minutes: rule.endMinutes)
        let timeRange = "\(start.formatted(date: .omitted, time: .shortened))–\(end.formatted(date: .omitted, time: .shortened))"
        let range = rule.endMinutes < rule.startMinutes ? roomString("%@ (+1 day)", timeRange) : timeRange
        return "\(range) · \(daysSummary(rule.activeDays))"
    }

    private func openEditor(from template: SmartRuleTemplate) {
        resetPlaceSearchState()
        placeMode = model.applyTemplate(template)
        setupIncludesPermission = !model.screenTimeAuthorized
        permissionDestination = .targets
        screen = model.screenTimeAuthorized ? .targets : .permission
    }

    private func addRule() {
        resetPlaceSearchState()
        model.beginNewRuleDraft()
        placeMode = .anywhere
        setupIncludesPermission = !model.screenTimeAuthorized
        permissionDestination = .targets
        screen = model.screenTimeAuthorized ? .targets : .permission
    }

    private func editRule(_ rule: FocusRule) {
        guard !model.isRuleLocked(rule.id) else {
            RoomHaptics.warning()
            return
        }
        resetPlaceSearchState()
        model.loadRuleForEditing(rule.id)
        placeMode = rule.effectiveKind == .dailyLimit ? .anywhere : (rule.placeMode == .anywhere ? .anywhere : .gps)
        setupIncludesPermission = !model.screenTimeAuthorized
        permissionDestination = .targets
        screen = model.screenTimeAuthorized ? .targets : .permission
    }

    private func cancelEditing() {
        resetPlaceSearchState()
        model.resetRuleDraft()
        placeMode = .anywhere
        setupIncludesPermission = false
        screen = .home
    }

    private func lockModeShortLabel(_ mode: FocusLockMode) -> String {
        switch mode {
        case .deepLock: return roomString("lock_mode_deep_title")
        case .cooldown: return roomString("lock_mode_cooldown_title")
        case .flexible: return roomString("lock_mode_flexible_title")
        }
    }

    private func lockModeSymbol(_ mode: FocusLockMode) -> String {
        switch mode {
        case .deepLock: return "lock.fill"
        case .cooldown: return "wind"
        case .flexible: return "lock.open"
        }
    }
}

private struct FlowChipLayout: Layout {
    var spacing: CGFloat = 8
    var lineSpacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .greatestFiniteMagnitude
        var currentX: CGFloat = 0
        var currentY: CGFloat = 0
        var rowHeight: CGFloat = 0
        var totalWidth: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if currentX > 0 && currentX + size.width > maxWidth {
                currentY += rowHeight + lineSpacing
                currentX = 0
                rowHeight = 0
            }
            totalWidth = max(totalWidth, currentX + size.width)
            currentX += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
        return CGSize(width: min(totalWidth, maxWidth), height: currentY + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var currentX = bounds.minX
        var currentY = bounds.minY
        var rowHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if currentX > bounds.minX && currentX + size.width > bounds.maxX {
                currentY += rowHeight + lineSpacing
                currentX = bounds.minX
                rowHeight = 0
            }
            subview.place(
                at: CGPoint(x: currentX, y: currentY),
                anchor: .topLeading,
                proposal: ProposedViewSize(size)
            )
            currentX += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}

private struct WelcomeProofChips: View {
    private let chipKeys = [
        "welcome_chip_deep_lock",
        "welcome_chip_no_vpn_pomo",
        "welcome_chip_free_trial"
    ]

    var body: some View {
        FlowChipLayout(spacing: 8, lineSpacing: 8) {
            ForEach(chipKeys, id: \.self) { key in
                Text(roomString(key))
                    .font(.suit(.caption, weight: .semibold))
                    .foregroundStyle(Color.roomAccent)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .background(Color.roomMint, in: Capsule())
                    .overlay { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                    .lineLimit(1)
            }
        }
    }
}

private struct SessionProgressBar: View {
    let start: Date
    let end: Date
    var trackColor: Color = Color.roomFocusInk.opacity(0.24)
    var fillColor: Color = Color.roomFocusInk
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        TimelineView(.animation(paused: reduceMotion || scenePhase != .active)) { timeline in
            let total = max(1, end.timeIntervalSince(start))
            let elapsed = min(max(0, timeline.date.timeIntervalSince(start)), total)
            let fraction = elapsed / total
            Capsule()
                .fill(trackColor)
                .frame(height: 5)
                .overlay(alignment: .leading) {
                    Capsule()
                        .fill(fillColor)
                        .scaleEffect(x: max(0.02, fraction), y: 1, anchor: .leading)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(roomString("focus_progress_label"))
                .accessibilityValue(Text(fraction, format: .percent.precision(.fractionLength(0))))
        }
    }
}

private struct LockModeSheet: View {
    @Binding var selection: FocusLockMode
    var hasFullAccess: Bool
    var onRequestUpgrade: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                LockModePicker(
                    selection: $selection,
                    includeAppDeletionNote: false,
                    hasFullAccess: hasFullAccess,
                    onRequestUpgrade: onRequestUpgrade
                )
                .padding(20)
            }
            .background(Color.roomCanvas)
            .navigationTitle(roomString("lock_mode_section_title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(roomString("Done")) { dismiss() }
                }
            }
        }
        .tint(Color.roomAccent)
    }
}

private struct LockModePicker: View {
    @Binding var selection: FocusLockMode
    var includeAppDeletionNote: Bool = false
    var hasFullAccess: Bool = true
    var onRequestUpgrade: (() -> Void)? = nil
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(roomString("lock_mode_section_title"))
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(Color.roomInkSecondary)

            VStack(spacing: 10) {
                ForEach(FocusLockMode.allCases) { mode in
                    let isLocked = !ProAccessGate.canUseLockMode(mode, hasFullAccess: hasFullAccess)
                    let isSelected = selection == mode && !isLocked
                    Button {
                        RoomHaptics.selection()
                        if isLocked {
                            onRequestUpgrade?()
                            return
                        }
                        guard selection != mode else { return }
                        withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                            selection = mode
                        }
                    } label: {
                        HStack(alignment: .top, spacing: 14) {
                            Image(systemName: symbol(for: mode))
                                .font(.suit(.body, weight: .semibold))
                                .foregroundStyle(isSelected ? Color.roomOnAccent : Color.roomAccent)
                                .frame(width: 36, height: 36)
                                .background(isSelected ? Color.roomAccent : Color.roomMint, in: RoundedRectangle(cornerRadius: 12))
                                .accessibilityHidden(true)

                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 6) {
                                    Text(title(for: mode))
                                        .font(.suit(.body, weight: .bold))
                                        .foregroundStyle(Color.roomInk)
                                        .fixedSize(horizontal: false, vertical: true)
                                    if isLocked {
                                        Text(roomString("free_floor_pro_badge"))
                                            .font(.suit(.caption2, weight: .bold))
                                            .foregroundStyle(Color.roomAccent)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Color.roomButter, in: Capsule())
                                    }
                                }
                                Text(subtitle(for: mode))
                                    .font(.suit(.subheadline))
                                    .foregroundStyle(Color.roomInkSecondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            .multilineTextAlignment(.leading)

                            Spacer(minLength: 8)
                            Image(systemName: isLocked ? "lock.fill" : (isSelected ? "checkmark.circle.fill" : "circle"))
                                .font(.suit(.title3))
                                .foregroundStyle(isSelected || isLocked ? Color.roomAccent : Color.roomOutline)
                                .accessibilityHidden(true)
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                        .background(isSelected ? Color.roomMint : Color.roomCard, in: RoundedRectangle(cornerRadius: 18))
                        .overlay {
                            RoundedRectangle(cornerRadius: 18)
                                .strokeBorder(isSelected ? Color.roomAccent : Color.roomLine, lineWidth: isSelected ? 1.5 : 1)
                        }
                    }
                    .buttonStyle(TactileButtonStyle(scale: 0.985, emitsHaptic: false))
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                }
            }
        }
    }

    private func symbol(for mode: FocusLockMode) -> String {
        switch mode {
        case .deepLock: return "lock.fill"
        case .cooldown: return "wind"
        case .flexible: return "lock.open"
        }
    }

    private func title(for mode: FocusLockMode) -> String {
        switch mode {
        case .deepLock: return roomString("lock_mode_deep_title")
        case .cooldown: return roomString("lock_mode_cooldown_title")
        case .flexible: return roomString("lock_mode_flexible_title")
        }
    }

    private func subtitle(for mode: FocusLockMode) -> String {
        switch mode {
        case .deepLock:
            return roomString(includeAppDeletionNote ? "lock_mode_deep_desc_ios" : "lock_mode_deep_desc_quick")
        case .cooldown:
            return roomString("lock_mode_cooldown_desc")
        case .flexible:
            return roomString("lock_mode_flexible_desc")
        }
    }
}

private struct SafetyReleaseView: View {
    let detail: String?
    let cooldownSeconds: Int
    let release: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var remaining: Int
    @State private var inhale = false

    init(detail: String?, cooldownSeconds: Int = 0, release: @escaping () -> Void) {
        self.detail = detail
        self.cooldownSeconds = max(0, cooldownSeconds)
        self.release = release
        _remaining = State(initialValue: max(0, cooldownSeconds))
    }

    private var formattedRemaining: String {
        String(format: "%d:%02d", remaining / 60, remaining % 60)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                Button { dismiss() } label: { Label("Back", systemImage: "chevron.left") }
                    .font(.suit(.subheadline, weight: .semibold)).foregroundStyle(Color.roomAccent).frame(minHeight: 44)
                Text(cooldownSeconds > 0 ? roomString("cooldown_title") : roomString("Need your apps back?"))
                    .font(.suit(.largeTitle, weight: .bold))
                    .foregroundStyle(Color.roomInk).accessibilityAddTraits(.isHeader)
                if cooldownSeconds > 0 {
                    Text(roomString("cooldown_body"))
                        .font(.suit(.body))
                        .foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    VStack(spacing: 16) {
                        ZStack {
                            Circle()
                                .fill(Color.roomMint)
                                .frame(width: dynamicTypeSize.isAccessibilitySize ? 136 : 186, height: dynamicTypeSize.isAccessibilitySize ? 136 : 186)
                                .scaleEffect(!reduceMotion && inhale && remaining > 0 ? 1.08 : 0.94)
                                .animation(
                                    reduceMotion ? nil : .easeInOut(duration: 3.6).repeatForever(autoreverses: true),
                                    value: inhale
                                )
                            Circle()
                                .strokeBorder(Color.roomAccent.opacity(0.35), lineWidth: 2)
                                .frame(width: dynamicTypeSize.isAccessibilitySize ? 136 : 186, height: dynamicTypeSize.isAccessibilitySize ? 136 : 186)
                            RoomSpirit(state: .attentive)
                                .frame(width: dynamicTypeSize.isAccessibilitySize ? 96 : 132, height: dynamicTypeSize.isAccessibilitySize ? 96 : 132)
                        }
                        Text(formattedRemaining)
                            .font(.suit(.largeTitle, weight: .bold))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomAccent)
                            .contentTransition(.numericText(countsDown: true))
                            .animation(reduceMotion ? nil : .snappy(duration: 0.25), value: remaining)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                } else {
                    RoomSpirit(state: .attentive)
                        .frame(height: dynamicTypeSize.isAccessibilitySize ? 120 : 180)
                }
                if let detail {
                    Label(detail, systemImage: "arrow.counterclockwise")
                        .font(.suit(.body))
                        .foregroundStyle(Color.roomInkSecondary).fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: 560, alignment: .leading)
            .padding(24).frame(maxWidth: .infinity)
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 8) {
                if cooldownSeconds > 0 {
                    RoomPrimaryButton(title: roomString("cooldown_keep_focusing")) { dismiss() }
                    Button {
                        release()
                        dismiss()
                    } label: {
                        Text(remaining > 0
                            ? roomString("cooldown_wait_button", remaining)
                            : roomString("Restore access now"))
                            .font(.suit(.subheadline, weight: .semibold))
                            .monospacedDigit()
                            .frame(maxWidth: .infinity, minHeight: 44)
                    }
                    .foregroundStyle(remaining > 0 ? Color.roomDisabledText : Color.roomWarning)
                    .disabled(remaining > 0)
                } else {
                    RoomPrimaryButton(title: roomString("Restore access now")) { release(); dismiss() }
                    Button("Cancel") { dismiss() }
                        .foregroundStyle(Color.roomAccent).frame(maxWidth: .infinity, minHeight: 44)
                }
            }.bottomBarStyle()
        }
        .background(Color.roomCanvas)
        .onAppear {
            if cooldownSeconds > 0 {
                RoomHaptics.warning()
                if !reduceMotion { inhale = true }
            }
        }
        .task(id: "\(cooldownSeconds)-\(scenePhase == .active)") {
            if cooldownSeconds == 0 {
                remaining = 0
                return
            }
            if remaining > cooldownSeconds {
                remaining = cooldownSeconds
            }
            guard scenePhase == .active else { return }
            while remaining > 0 {
                do { try await Task.sleep(for: .seconds(1)) }
                catch { return }
                remaining = max(0, remaining - 1)
            }
            RoomHaptics.selection()
        }
        .onChange(of: cooldownSeconds) { oldValue, newValue in
            if newValue > oldValue {
                remaining = newValue
            } else if newValue == 0 {
                remaining = 0
            }
        }
    }
}

private struct QuickFocusView: View {
    @ObservedObject var model: AppModel
    var onRequestUpgrade: (() -> Void)? = nil
    @EnvironmentObject private var account: AccountStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var minutes = 25

    var body: some View {
        let durationColumns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 120 : 68), spacing: 8)]
        let hasFull = account.hasAppAccess
        let effectiveLock = hasFull ? model.quickLockMode : .flexible
        let effectiveMinutes = hasFull ? minutes : ProAccessGate.freeQuickDurationMinutes
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Duration")
                            .font(.suit(.subheadline, weight: .semibold))
                            .foregroundStyle(Color.roomInkSecondary)
                        LazyVGrid(columns: durationColumns, spacing: 8) {
                            ForEach(QuickFocus.durations, id: \.self) { option in
                                let locked = !hasFull && option != ProAccessGate.freeQuickDurationMinutes
                                let selected = effectiveMinutes == option
                                Button {
                                    RoomHaptics.selection()
                                    if locked {
                                        onRequestUpgrade?()
                                    } else {
                                        minutes = option
                                    }
                                } label: {
                                    HStack(spacing: 3) {
                                        Text(roomString("%d min", option))
                                            .lineLimit(1)
                                            .minimumScaleFactor(0.8)
                                        if locked {
                                            Image(systemName: "lock.fill")
                                                .font(.system(size: 10, weight: .semibold))
                                                .accessibilityHidden(true)
                                        }
                                    }
                                    .font(.suit(.subheadline, weight: .semibold))
                                    .monospacedDigit()
                                    .frame(maxWidth: .infinity, minHeight: 46)
                                    .background(selected ? Color.roomAccent : Color.roomCard, in: Capsule())
                                    .overlay {
                                        if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                                    }
                                    .foregroundStyle(selected ? Color.roomOnAccent : Color.roomInk)
                                }
                                .buttonStyle(TactileButtonStyle(emitsHaptic: false))
                                .accessibilityAddTraits(selected ? .isSelected : [])
                            }
                        }
                    }

                    Button { model.requestQuickSelection() } label: {
                        HStack(spacing: 14) {
                            Image(systemName: "square.stack.3d.up.fill")
                                .font(.suit(.title3))
                                .foregroundStyle(Color.roomInk)
                                .frame(width: 42, height: 42)
                                .background(Color.roomMint, in: RoundedRectangle(cornerRadius: 14))
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Choose apps")
                                    .font(.suit(.headline, weight: .bold))
                                    .foregroundStyle(Color.roomInk)
                                Text(roomString("%d selected", model.quickSelectionCount))
                                    .font(.suit(.subheadline))
                                    .foregroundStyle(Color.roomInkSecondary)
                                    .monospacedDigit()
                            }
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.right")
                                .font(.suit(.subheadline, weight: .bold))
                                .foregroundStyle(Color.roomInkTertiary)
                                .accessibilityHidden(true)
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                        .editorialPanel(.roomCard, cornerRadius: 18)
                    }
                    .buttonStyle(TactileButtonStyle())

                    LockModePicker(
                        selection: $model.quickLockMode,
                        includeAppDeletionNote: false,
                        hasFullAccess: hasFull,
                        onRequestUpgrade: onRequestUpgrade
                    )

                    if model.quickSelectionCount == 0 {
                        Text(roomString("quick_focus_select_apps_hint"))
                            .font(.suit(.footnote))
                            .foregroundStyle(Color.roomInkSecondary)
                    }

                    if let error = model.errorMessage {
                        Text(error)
                            .font(.suit(.subheadline, weight: .semibold))
                            .foregroundStyle(Color.roomInk)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(16)
                            .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
                    }
                }
                .frame(maxWidth: 560, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.vertical, 18)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .background(Color.roomCanvas)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                RoomPrimaryButton(
                    title: effectiveLock == .deepLock ? roomString("lock_start_deep_lock") : roomString("Start focus"),
                    enabled: model.quickSelectionCount > 0
                ) {
                    guard ProAccessGate.canStartQuickFocus(
                        hasFullAccess: account.hasAppAccess,
                        isInterval: false,
                        minutes: effectiveMinutes,
                        lockMode: effectiveLock
                    ) else {
                        account.refreshStarterAccess()
                        onRequestUpgrade?()
                        return
                    }
                    if model.startQuickFocus(minutes: effectiveMinutes, lockMode: effectiveLock) {
                        if FirebaseApp.app() != nil {
                            Analytics.logEvent("quick_focus_started", parameters: nil)
                        }
                        dismiss()
                    }
                }
                .bottomBarStyle()
            }
            .navigationTitle("Quick focus").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .onAppear { model.clearError() }
            .familyActivityPicker(
                headerText: roomString("Choose apps, categories, and websites to put aside."),
                footerText: roomString("Your selection stays on this iPhone."),
                isPresented: $model.isQuickPickerPresented,
                selection: $model.quickSelection
            )
        }
        .tint(Color.roomAction)
        .presentationCornerRadius(24)
    }
}

private struct ZoneNotificationSettingsView: View {
    @ObservedObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var updating = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("Zone notifications", isOn: Binding(
                        get: { model.zoneNotificationsEnabled },
                        set: { enabled in
                            updating = true
                            Task {
                                await model.setZoneNotificationsEnabled(enabled)
                                updating = false
                            }
                        }
                    )).disabled(updating)
                    Text(model.notificationStatusText).font(.suit(.subheadline))
                    if model.notificationStatus == .denied,
                       let settingsURL = URL(string: UIApplication.openNotificationSettingsURLString) {
                        Link("Open Notification Settings", destination: settingsURL)
                            .foregroundStyle(Color.roomAccent).frame(minHeight: 44)
                    }
                    if let error = model.errorMessage {
                        Text(error)
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomWarning)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .listRowBackground(Color.roomCard)
                Section {
                    Label("Zone entered or left", systemImage: "location")
                    Label("Blocking started or ended", systemImage: "shield")
                } header: {
                    Text("What you’ll receive")
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomInkSecondary)
                        .textCase(nil)
                } footer: {
                    if model.zoneNotificationsEnabled {
                        Text("Alerts follow detected changes and may be delayed by iOS or Focus settings. Rule names may appear on your Lock Screen.")
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomInkSecondary)
                    }
                }
                .listRowBackground(Color.roomCard)
            }
            .font(.suit(.body)).foregroundStyle(Color.roomInk)
            .scrollContentBackground(.hidden).background(Color.roomCanvas)
            .navigationTitle("Zone notifications").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .tint(Color.roomAction)
        .task { await model.refreshNotificationSettings() }
    }
}

enum OffzoneNookExpression: String, CaseIterable {
    case welcome, ready, focused, reflection, finished, recovered, needsAction = "needs-action", failed
    var assetName: String { "OffzoneNook-portraits-" + rawValue }

    static func expression(for state: RoomSpiritState) -> Self {
        switch state {
        case .welcome, .guiding, .returning: return .welcome
        case .idle, .attentive, .confirmed, .celebrating: return .ready
        case .working: return .reflection
        case .focused: return .focused
        case .needsAction: return .needsAction
        case .failed: return .failed
        case .finished: return .finished
        case .recovered: return .recovered
        }
    }
}

// Wide banners show Nook's vest; compact slots keep the face readable.
enum OffzoneNookFullBody: String, CaseIterable {
    case welcome, ready, focused, recovered
    var assetName: String { "OffzoneNook-fullbody-" + rawValue }

    static func expression(for state: RoomSpiritState) -> Self? {
        switch state {
        case .welcome, .guiding, .returning: return .welcome
        case .idle, .attentive, .confirmed, .celebrating: return .ready
        case .focused: return .focused
        case .recovered: return .recovered
        case .working, .needsAction, .failed, .finished: return nil
        }
    }
}

struct RoomSpiritMotion: Equatable {
    let breath: CGFloat

    static let still = Self(breath: 0)

    static func sample(at elapsed: TimeInterval) -> Self {
        .init(breath: CGFloat(sin(elapsed * 2 * .pi / 2.8)))
    }
}

struct RoomSpiritReaction: Equatable {
    var lift: CGFloat = 0
    var rotation: Double = 0
    var scaleY: CGFloat = 1

    static func sample(state: RoomSpiritState, elapsed: TimeInterval) -> Self {
        let duration: Double
        switch state {
        case .welcome, .returning: duration = 0.9
        case .needsAction, .failed: duration = 0.42
        default: duration = 0.72
        }
        guard elapsed >= 0, elapsed < duration else { return .init() }
        let progress = elapsed / duration
        let pulse = sin(progress * .pi)
        switch state {
        case .welcome: return .init(lift: -4 * pulse, scaleY: 1 + 0.025 * pulse)
        case .guiding, .needsAction, .failed: return .init(rotation: sin(progress * 4 * .pi) * 3)
        case .confirmed: return .init(scaleY: 1 - 0.06 * pulse)
        case .celebrating: return .init(lift: -6 * pulse, scaleY: 1 + 0.025 * pulse)
        case .returning: return .init(rotation: sin(progress * 2 * .pi) * 4)
        case .finished: return .init(scaleY: 0.82 + 0.18 * progress)
        case .recovered: return .init(rotation: -2.5 * (1 - progress))
        default: return .init()
        }
    }
}

struct RoomSpirit: View {
    let state: RoomSpiritState
    var interactive = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var isVisible = false
    @State private var bounceTrigger = 0
    @State private var lastHello = Date.distantPast

    private struct SpiritFrame {
        var lift: CGFloat = 0
        var rotation: Double = 0
        var scaleY: CGFloat = 1
    }

    var body: some View {
        GeometryReader { proxy in
            let animateBreath = !reduceMotion && scenePhase == .active && isVisible && state.allowsAmbientMotion
            ZStack {
                Group {
                    if animateBreath {
                        PhaseAnimator([false, true]) { lifted in
                            reactedDrawing(in: proxy.size, breathOffset: lifted ? -3 : 3)
                        } animation: { _ in
                            .easeInOut(duration: 1.6)
                        }
                    } else {
                        reactedDrawing(in: proxy.size, breathOffset: 0)
                    }
                }
                .accessibilityHidden(true)

                if interactive {
                    Button(action: sayHello) { Color.clear.contentShape(Rectangle()) }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Say hello to Nook Cat")
                        .accessibilityHint("A small greeting. Your rule stays the same.")
                }
            }
        }
        .onAppear { isVisible = true }
        .onScrollVisibilityChange(threshold: 0.1) { isVisible = $0 }
        .onDisappear { isVisible = false }
        .onChange(of: state) { _, _ in
            if !reduceMotion && scenePhase == .active && isVisible {
                bounceTrigger += 1
            }
        }
    }

    private func reactedDrawing(in size: CGSize, breathOffset: CGFloat) -> some View {
        KeyframeAnimator(initialValue: SpiritFrame(), trigger: bounceTrigger) { frame in
            Image(assetName(for: size))
                .resizable()
                .scaledToFit()
                .frame(width: min(size.width * 0.94, size.height * 1.05), height: size.height * 0.9)
                .scaleEffect(x: 1, y: reduceMotion ? 1 : frame.scaleY, anchor: .bottom)
                .rotationEffect(.degrees(reduceMotion ? 0 : frame.rotation), anchor: .bottom)
                .offset(y: breathOffset + (reduceMotion ? 0 : frame.lift))
                .position(x: size.width / 2, y: size.height / 2)
        } keyframes: { _ in
            KeyframeTrack(\.scaleY) {
                SpringKeyframe(0.94, duration: 0.12, spring: .snappy)
                SpringKeyframe(1.04, duration: 0.18, spring: .bouncy)
                SpringKeyframe(0.96, duration: 0.14, spring: .snappy)
                SpringKeyframe(1.0, duration: 0.24, spring: .smooth)
            }
            KeyframeTrack(\.lift) {
                SpringKeyframe(0, duration: 0.12, spring: .snappy)
                SpringKeyframe(-6, duration: 0.18, spring: .bouncy)
                SpringKeyframe(0, duration: 0.22, spring: .smooth)
            }
            KeyframeTrack(\.rotation) {
                CubicKeyframe(state == .needsAction || state == .failed ? 3.5 : 0, duration: 0.12)
                CubicKeyframe(state == .needsAction || state == .failed ? -3.5 : 0, duration: 0.14)
                SpringKeyframe(0, duration: 0.22, spring: .smooth)
            }
        }
    }

    private func sayHello() {
        let now = Date()
        guard now.timeIntervalSince(lastHello) >= 0.92 else { return }
        lastHello = now
        RoomHaptics.selection()
        let quiet = state == .focused || state == .working || state == .needsAction || state == .failed || state == .recovered
        UIAccessibility.post(notification: .announcement, argument: roomString(quiet ? "Nook Cat gives you a quiet hello." : "Nook Cat says hello."))
        if !quiet && !reduceMotion { bounceTrigger += 1 }
    }

    private func assetName(for size: CGSize) -> String {
        if size.width >= 160, size.height >= 132, let body = OffzoneNookFullBody.expression(for: state) {
            return body.assetName
        }
        return OffzoneNookExpression.expression(for: state).assetName
    }
}

// Pill button for the one main action on a screen. Inverse sits on deep Pine sanctuary surfaces.
private struct RoomPrimaryButton: View {
    let title: String
    var enabled = true
    var inverted = false
    var showsChevron = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Text(title).fixedSize(horizontal: false, vertical: true)
                if showsChevron {
                    Image(systemName: "chevron.right").fontWeight(.bold).accessibilityHidden(true)
                }
            }
            .font(.suit(.headline, weight: .semibold))
            .multilineTextAlignment(.center)
            .foregroundStyle(!enabled ? Color.roomDisabledText : inverted ? Color.roomFocusSanctuary : Color.roomOnAccent)
            .padding(.horizontal, 24).padding(.vertical, 14)
            .frame(maxWidth: .infinity, minHeight: 56)
            .background(!enabled ? Color.roomDisabledFill : inverted ? Color.roomFocusInk : Color.roomAccent, in: Capsule())
        }
        .buttonStyle(TactileButtonStyle())
        .disabled(!enabled)
    }
}

// Pine fill on a Pine 14% track, 4pt tall.
private struct RoomProgressStyle: ProgressViewStyle {
    func makeBody(configuration: Configuration) -> some View {
        let fraction = configuration.fractionCompleted ?? 0
        Capsule().fill(Color.roomLine)
            .frame(height: 4)
            .overlay(alignment: .leading) {
                GeometryReader { proxy in
                    Capsule().fill(Color.roomAccent).frame(width: proxy.size.width * fraction)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityValue(Text(fraction, format: .percent.precision(.fractionLength(0))))
    }
}

extension ToolbarContent {
    @ToolbarContentBuilder
    func hideSharedBackgroundIfAvailable() -> some ToolbarContent {
        if #available(iOS 26.0, *) {
            sharedBackgroundVisibility(.hidden)
        } else {
            self
        }
    }
}

extension View {
    // Card: ivory by default, mint (positive) or soft butter (attention) through `fill`. Radius 24, or 16 for rows.
    func editorialPanel(
        _ fill: Color = .roomCard,
        cornerRadius: CGFloat = 24,
        outlined: Bool = true
    ) -> some View {
        background(fill)
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
            .overlay {
                RoundedRectangle(cornerRadius: cornerRadius)
                    .strokeBorder(outlined ? Color.roomLine : Color.clear, lineWidth: 1)
            }
    }

    // Text field: ivory fill, Pine 28% outline, radius 16.
    func roomField() -> some View {
        background(Color.roomCard, in: RoundedRectangle(cornerRadius: 16))
            .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(Color.roomOutline, lineWidth: 1) }
    }

    func bottomBarStyle() -> some View {
        padding(.horizontal, 24).padding(.top, 12).padding(.bottom, 8)
            .background(Color.roomCanvas)
    }
}

// Light (Butter/Pine) and Dark (Night Sanctuary) adaptive palette.
extension Color {
    private static func adaptive(light: UInt32, dark: UInt32) -> Color {
        Color(uiColor: UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(
                red: CGFloat((hex >> 16) & 0xFF) / 255.0,
                green: CGFloat((hex >> 8) & 0xFF) / 255.0,
                blue: CGFloat(hex & 0xFF) / 255.0,
                alpha: 1.0
            )
        })
    }

    static let roomCanvas = adaptive(light: 0xF7F0C7, dark: 0x111713)
    static let roomInk = adaptive(light: 0x1F2A22, dark: 0xF2EFE4)
    static let roomInkSecondary = adaptive(light: 0x525B54, dark: 0xA3AFA5)
    static let roomInkTertiary = roomInkSecondary
    static let roomAccent = adaptive(light: 0x3D5B3F, dark: 0x9BC29E)
    static let roomOnAccent = adaptive(light: 0xFAF7E8, dark: 0x101A12)
    static let roomAction = roomAccent
    static let roomFocusSanctuary = adaptive(light: 0x2F4A32, dark: 0x1F3322)
    static let roomFocusInk = adaptive(light: 0xFAF7E8, dark: 0xF2EFE4)
    static let roomOutline = roomAccent.opacity(0.28)
    static let roomLine = roomAccent.opacity(0.14)
    static let roomDisabledFill = roomInk.opacity(0.10)
    static let roomDisabledText = roomInk.opacity(0.38)
    static let roomWarning = adaptive(light: 0x735324, dark: 0xE2B56D)
    static let roomCard = adaptive(light: 0xFAF7E8, dark: 0x1A231D)
    static let roomMint = adaptive(light: 0xE8EEDD, dark: 0x233227)
    static let roomButter = adaptive(light: 0xEFE5AB, dark: 0x2E2718)
}
