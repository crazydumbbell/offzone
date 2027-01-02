package com.exchip.offzone

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

private enum class HomeTab { FOCUS, RULES, INSIGHTS }

@OptIn(ExperimentalLayoutApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var account: AccountStore
    private var foreground by mutableStateOf(false)
    private var debugProVersion by mutableIntStateOf(0)
    private var intentVersion by mutableIntStateOf(0)
    private var openCountRefreshVersion by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FocusController.initialize(this)
        account = (application as OffzoneApplication).accountStore
        EngineNotifications.refreshChannels(this)
        if (BuildConfig.DEBUG && intent?.hasExtra(ProAccessGate.EXTRA_DEBUG_PRO) == true) {
            ProAccessGate.debugProOverride = intent.getBooleanExtra(ProAccessGate.EXTRA_DEBUG_PRO, false)
        }
        ProPreview.reminderTest(this, intent)
        enableEdgeToEdge()
        setContent {
            val darkTheme = isSystemInDarkTheme()
            SideEffect {
                val style = if (darkTheme) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            OffzoneTheme(darkTheme = darkTheme) { App() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (BuildConfig.DEBUG && intent.hasExtra(ProAccessGate.EXTRA_DEBUG_PRO)) {
            ProAccessGate.debugProOverride = intent.getBooleanExtra(ProAccessGate.EXTRA_DEBUG_PRO, false)
            debugProVersion++
        }
        ProPreview.reminderTest(this, intent)
        intentVersion++
    }

    override fun onResume() {
        super.onResume()
        FocusController.refreshAccessibilityHealth()
        FocusController.onOwnAppForegrounded()
        FocusController.tick()
        FocusController.refreshUsageAccess()
        EngineNotifications.refreshChannels(this)
        if (::account.isInitialized) {
            account.checkPendingAuthResult()
            account.refresh(silent = true)
        }
        openCountRefreshVersion++
        if (BuildConfig.DEBUG) debugProVersion++
    }

    override fun onStart() { super.onStart(); foreground = true }
    override fun onStop() { foreground = false; super.onStop() }

    @Composable
    private fun App() {
        val motion = rememberSystemMotionEnabled()
        CompositionLocalProvider(LocalMotion provides motion) {
            AppContent()
        }
    }

    @Composable
    private fun AppContent() {
        val haptic = LocalHapticFeedback.current
        val density = LocalDensity.current
        val motion = LocalMotion.current
        val state by FocusController.state.collectAsState()
        val rules by FocusController.ruleStore.rules.collectAsState()
        val storageError by FocusController.ruleStore.error.collectAsState()
        val identity by account.state.collectAsState()
        val notifications by FocusController.notificationsEnabled.collectAsState()
        val insights by FocusController.insights.collectAsState()
        val focusStats by FocusController.stats.collectAsState()
        val habitat by RoomHabitatStore.state.collectAsState()
        val deepLockHealthy = FocusController.isActiveDeepLock() && !storageError
        var cooldownRestorePresented by remember { mutableStateOf(false) }
        var cooldownTargetRuleId by remember { mutableStateOf<String?>(null) }
        var cooldownAction by remember { mutableStateOf(0) } // 0=restore, 1=disable, 2=delete, 3=apply
        fun isCooldownTargetActive(targetId: String?): Boolean = if (targetId != null) {
            targetId in state.activeRuleSessions || FocusController.isOpenLimitRuleLocked(targetId)
        } else {
            state.session != null ||
                state.intervalState?.isBlocking == true ||
                state.enabledRules.any { FocusController.isOpenLimitRuleLocked(it.id) }
        }
        LaunchedEffect(
            cooldownRestorePresented,
            state.session == null,
            state.intervalState == null,
            state.activeRuleSessions,
            state.enabledRules,
            state.openCountSnapshots,
            state.openCountVersion,
            cooldownTargetRuleId,
        ) {
            if (cooldownRestorePresented && !isCooldownTargetActive(cooldownTargetRuleId)) {
                cooldownRestorePresented = false
                cooldownTargetRuleId = null
                cooldownAction = 0
            }
        }

        var starterClockVersion by remember { mutableIntStateOf(0) }
        val hasProAccess = remember(identity, debugProVersion) { account.hasProAccessEffective }
        val starterRemainingDays = remember(identity, debugProVersion, foreground, starterClockVersion) { account.starterRemainingDays }
        val starterAccessActive = !hasProAccess && starterRemainingDays > 0
        val hasAppAccess = hasProAccess || starterAccessActive
        val isStarterExpired = !hasProAccess && !starterAccessActive
        var freeBasicsAccepted by rememberSaveable { mutableStateOf(StarterAccess.freeBasicsAccepted(this)) }
        var previousHasPro by remember { mutableStateOf(hasProAccess) }
        var pendingProNotice by rememberSaveable { mutableStateOf<String?>(null) }
        val homeSnackbar = remember { SnackbarHostState() }
        LaunchedEffect(hasAppAccess) {
            FocusController.enforcePlanAccess(hasAppAccess)
        }
        LaunchedEffect(hasProAccess, starterRemainingDays, foreground, starterClockVersion) {
            if (!foreground || hasProAccess || starterRemainingDays <= 0) return@LaunchedEffect
            val delayMs = StarterAccess.nextTransitionDelayMs(this@MainActivity) ?: return@LaunchedEffect
            delay(delayMs)
            starterClockVersion++
        }
        var isRefreshing by remember { mutableStateOf(false) }
        val refreshScope = rememberCoroutineScope()
        val triggerPullToRefresh: () -> Unit = {
            if (!isRefreshing) {
                isRefreshing = true
                haptic.segmentTick()
                refreshScope.launch {
                    val startedAt = SystemClock.elapsedRealtime()
                    runCatching {
                        withTimeoutOrNull(4_000L) {
                            FocusController.refreshAllNow(this@MainActivity)
                            if (::account.isInitialized) {
                                account.checkPendingAuthResult()
                                account.refresh(silent = true)
                            }
                        }
                    }
                    openCountRefreshVersion++
                    starterClockVersion++
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    if (elapsed < 350L) delay(350L - elapsed)
                    haptic.confirm()
                    isRefreshing = false
                }
            }
        }
        val previewPaywall = remember(intentVersion) { ProPreview.variant(intent) }
        var onboardingCompleted by rememberSaveable { mutableStateOf(OnboardingProfile.completed(this)) }
        var currentTab by rememberSaveable { mutableStateOf(HomeTab.FOCUS) }
        var route by rememberSaveable {
            mutableStateOf(
                HardPaywallFlow.initialRoute(
                    hasProAccess = hasProAccess,
                    hasActiveSession = state.session != null,
                    onboardingCompleted = onboardingCompleted,
                    hasRules = rules.isNotEmpty(),
                    storageError = storageError,
                    hasPreviewPaywall = previewPaywall != null,
                    starterAccessActive = starterAccessActive,
                    freeBasicsAccepted = freeBasicsAccepted,
                ),
            )
        }
        LaunchedEffect(intentVersion) {
            if (previewPaywall != null) route = HardPaywallFlow.ROUTE_PAYWALL
        }
        val activeRoute = HardPaywallFlow.resolveRoute(
            requestedRoute = route,
            hasProAccess = hasProAccess,
            hasActiveSession = state.session != null,
            onboardingCompleted = onboardingCompleted,
            hasRules = rules.isNotEmpty(),
            storageError = storageError,
            hasPreviewPaywall = previewPaywall != null,
            starterAccessActive = starterAccessActive,
            freeBasicsAccepted = freeBasicsAccepted,
        )
        LaunchedEffect(activeRoute) {
            if (route != activeRoute) route = activeRoute
        }
        var homeClock by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(
            activeRoute,
            state.session != null,
            state.intervalState != null,
            state.enabledRules.isNotEmpty(),
            foreground,
        ) {
            while ((activeRoute in setOf(HardPaywallFlow.ROUTE_HOME, HardPaywallFlow.ROUTE_SETTINGS) ||
                    state.session != null || state.intervalState != null) && foreground
            ) {
                if (state.session != null || state.intervalState != null ||
                    state.enabledRules.any { it.kind == RuleKind.DAILY_LIMIT || it.kind == RuleKind.OPEN_LIMIT || it.isAutoStartSchedule }
                ) {
                    FocusController.tick()
                }
                homeClock = SystemClock.elapsedRealtime()
                delay(1_000)
            }
        }
        var hadActiveSession by remember { mutableStateOf(state.session != null || state.intervalState != null) }
        LaunchedEffect(state.session != null, state.intervalState != null, state.message, activeRoute, foreground) {
            val isActive = state.session != null || state.intervalState != null
            if (hadActiveSession && !isActive && state.message == R.string.session_finished &&
                activeRoute == HardPaywallFlow.ROUTE_HOME && foreground
            ) {
                delay(900)
                InAppReviewPrompt.recordPositiveMomentAndRequestIfEligible(this@MainActivity)
            }
            hadActiveSession = isActive
        }
        var editing by rememberSaveable { mutableStateOf<String?>(null) }
        var editingTemplateId by rememberSaveable { mutableStateOf<String?>(null) }
        var editorReturnTab by rememberSaveable { mutableStateOf(HomeTab.FOCUS) }
        var accountReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var accountInitialManage by rememberSaveable { mutableStateOf(false) }
        var feedbackReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var journalReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var paywallReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_PAYWALL) }
        // D-50: the purchase button sends a signed-out user to the account screen; these bring them back to the same plan.
        var paywallResumePlan by rememberSaveable { mutableStateOf<String?>(null) }
        var paywallResumeRemind by rememberSaveable { mutableStateOf(false) }
        var disclosure by rememberSaveable { mutableStateOf(false) }
        var usageDisclosure by rememberSaveable { mutableStateOf(false) }
        var slotsFullNotice by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<Int?>(null) }

        fun requestEnableAccessibility() {
            val alreadyConsented = AppSelection.preferences(this@MainActivity).getBoolean("disclosure", false)
            if (state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS && alreadyConsented) {
                if (!openAccessibilitySettings()) error = R.string.setup_error
            } else {
                disclosure = true
            }
        }

        fun openAppDetailsSettings() {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(intent) }
        }

        fun isHeroLocked(): Boolean = FocusController.isHeroLocked(state, storageError)

        fun hasActiveCooldownForRule(ruleId: String): Boolean {
            val ruleSession = state.activeRuleSessions[ruleId]
            if (ruleSession != null) return ruleSession.lockMode == FocusLockMode.COOLDOWN
            val armed = state.enabledRules.firstOrNull { it.id == ruleId } ?: return false
            return armed.kind == RuleKind.OPEN_LIMIT &&
                armed.lockMode == FocusLockMode.COOLDOWN &&
                FocusController.isOpenLimitRuleLocked(ruleId)
        }

        fun requestRestoreSession(ruleId: String? = null, action: Int = 0) {
            error = null
            if (ruleId != null) {
                if (FocusController.isRuleLocked(ruleId)) return
                if (hasActiveCooldownForRule(ruleId) && state.connected && !storageError) {
                    cooldownTargetRuleId = ruleId
                    cooldownAction = action
                    cooldownRestorePresented = true
                } else {
                    when (action) {
                        1 -> if (!FocusController.disableRule(ruleId)) error = R.string.save_error
                        2 -> if (!FocusController.ruleStore.delete(ruleId)) error = R.string.save_error
                        3 -> if (!FocusController.applyRuleChanges(ruleId)) error = R.string.save_error
                        else -> FocusController.restoreRuleByUser(ruleId)
                    }
                }
                return
            }
            if (isHeroLocked()) return
            val hasCooldown = when {
                state.intervalState != null -> state.intervalState?.let { it.isBlocking && it.lockMode == FocusLockMode.COOLDOWN } == true
                state.quickSession -> state.session?.lockMode == FocusLockMode.COOLDOWN
                else -> state.activeRuleSessions.values.any { it.lockMode == FocusLockMode.COOLDOWN } ||
                    state.enabledRules.any {
                        it.kind == RuleKind.OPEN_LIMIT &&
                            it.lockMode == FocusLockMode.COOLDOWN &&
                            FocusController.isOpenLimitRuleLocked(it.id)
                    }
            }
            if (hasCooldown && state.connected && !storageError) {
                cooldownTargetRuleId = null
                cooldownAction = 0
                cooldownRestorePresented = true
            } else {
                when {
                    state.intervalState != null -> FocusController.endIntervalCycle()
                    state.quickSession -> FocusController.restoreQuickFocusByUser()
                    else -> FocusController.restoreByUser()
                }
            }
        }

        val scope = rememberCoroutineScope()
        var pendingLocationAction by rememberSaveable { mutableIntStateOf(-1) }
        var pendingLocationRuleId by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingLocationRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var locationDisclosure by rememberSaveable { mutableStateOf(false) }
        var pendingGeneration by rememberSaveable { mutableLongStateOf(-1L) }
        var pendingMonitorNotification by rememberSaveable { mutableStateOf(false) }

        fun acceptFreeBasics() {
            StarterAccess.setFreeBasicsAccepted(this, true)
            freeBasicsAccepted = true
            account.clearAuthOutcome()
            route = HardPaywallFlow.ROUTE_HOME
        }

        fun openPaywall(returnTo: String = HardPaywallFlow.ROUTE_HOME) {
            paywallResumePlan = null
            paywallResumeRemind = false
            paywallReturnRoute = returnTo
            route = HardPaywallFlow.ROUTE_PAYWALL
        }

        fun openAccount(returnTo: String, manageDirectly: Boolean = false) {
            accountReturnRoute = returnTo
            accountInitialManage = manageDirectly
            route = HardPaywallFlow.ROUTE_ACCOUNT
        }

        fun openFeedback(returnTo: String) {
            feedbackReturnRoute = returnTo
            route = HardPaywallFlow.ROUTE_FEEDBACK
        }

        fun enterAfterPro() {
            val destination = HardPaywallFlow.postProRoute(
                onboardingCompleted = onboardingCompleted,
                hasRules = rules.isNotEmpty(),
                storageError = storageError,
                accessibilityConnected = state.connected,
            )
            if (destination == HardPaywallFlow.ROUTE_EDIT) {
                editing = null
                editingTemplateId = null
            }
            route = destination
        }

        fun dispatchPlace(action: Int, ruleId: String?) {
            error = null
            when (action) {
                1 -> {
                    if (!ProAccessGate.canStartFocus(hasAppAccess)) openPaywall()
                    else FocusController.startPlaceFocus(this, ruleId ?: state.appliedRule?.id)
                }
                2 -> {
                    FocusController.setNotificationsEnabled(true)
                    FocusController.startPlaceMonitoring(this, ruleId ?: state.appliedRule?.id)
                }
                else -> FocusController.checkArrival(this)
            }
        }

        fun cancelPlaceRequest() {
            locationDisclosure = false
            pendingLocationAction = -1
            pendingLocationRuleId = null
            pendingGeneration = -1L
            pendingMonitorNotification = false
        }

        fun placeRequestValid() = pendingLocationAction in 0..2 && pendingGeneration == FocusController.generation &&
            activeRoute == pendingLocationRoute && activeRoute in setOf(HardPaywallFlow.ROUTE_HOME, HardPaywallFlow.ROUTE_SETTINGS)

        fun completePlaceRequest() {
            val action = pendingLocationAction
            val targetRuleId = pendingLocationRuleId
            val valid = placeRequestValid()
            cancelPlaceRequest()
            if (valid) dispatchPlace(action, targetRuleId)
        }

        val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) completePlaceRequest()
            else {
                val valid = placeRequestValid()
                cancelPlaceRequest()
                if (valid) error = R.string.engine_location_needed
            }
        }
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            FocusController.setNotificationsEnabled(granted)
            val continueMonitor = pendingMonitorNotification && granted && placeRequestValid()
            pendingMonitorNotification = false
            if (continueMonitor) {
                if (PlaceMonitor.permissionReady(this)) completePlaceRequest()
                else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else cancelPlaceRequest()
        }

        fun continuePlaceRequest() {
            locationDisclosure = false
            if (!placeRequestValid()) { cancelPlaceRequest(); return }
            if (pendingLocationAction == 2 && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                pendingMonitorNotification = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (PlaceMonitor.permissionReady(this)) completePlaceRequest()
            else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }

        fun requestPlace(action: Int, ruleId: String? = state.appliedRule?.id) {
            error = null
            if (action == 1 && !ProAccessGate.canStartFocus(hasAppAccess)) {
                openPaywall()
                return
            }
            val targetRule = ruleId?.let { id -> state.enabledRules.firstOrNull { it.id == id } } ?: state.appliedRule
            // A time-only rule never reads location: no disclosure, no permission prompt.
            if (action == 1 && targetRule?.anywhere == true) {
                dispatchPlace(1, targetRule.id)
                return
            }
            pendingLocationAction = action
            pendingLocationRuleId = targetRule?.id
            pendingGeneration = FocusController.generation
            pendingLocationRoute = activeRoute
            if (action == 1 || action == 2) locationDisclosure = true
            else continuePlaceRequest()
        }

        LaunchedEffect(identity.verified, identity.lastAuthOutcome, activeRoute) {
            if (activeRoute != HardPaywallFlow.ROUTE_ACCOUNT) return@LaunchedEffect
            val shouldReturnToPaywall = AccountIdentity.shouldAutoReturnToPaywall(
                accountReturnRoute,
                paywallResumePlan,
                identity.verified,
            )
            if (!shouldReturnToPaywall) return@LaunchedEffect
            // Only auto-return without Pro when resuming a chosen plan checkout (paywall top banner explains no Pro).
            // Otherwise stay on AccountScreen so the explicit 3-way outcome banner is read clearly.
            if (hasProAccess || !paywallResumePlan.isNullOrEmpty()) {
                route = HardPaywallFlow.ROUTE_PAYWALL
            }
        }
        LaunchedEffect(hasProAccess, activeRoute) {
            val unlockedNow = hasProAccess && !previousHasPro
            previousHasPro = hasProAccess
            if (!hasProAccess) return@LaunchedEffect
            if (activeRoute == HardPaywallFlow.ROUTE_WELCOME ||
                (activeRoute == HardPaywallFlow.ROUTE_ACCOUNT && accountReturnRoute in setOf(HardPaywallFlow.ROUTE_WELCOME, HardPaywallFlow.ROUTE_PAYWALL))
            ) {
                if (unlockedNow || identity.lastAuthOutcome?.kind == AuthOutcomeKind.PRO_RESTORED) {
                    pendingProNotice = getString(R.string.account_pro_restored)
                }
                enterAfterPro()
            }
        }
        LaunchedEffect(activeRoute, pendingProNotice) {
            if (activeRoute == HardPaywallFlow.ROUTE_HOME && pendingProNotice != null) {
                val msg = pendingProNotice!!
                pendingProNotice = null
                homeSnackbar.showSnackbar(msg)
            }
        }
        val paywallBackTarget: String? = when {
            activeRoute != HardPaywallFlow.ROUTE_PAYWALL || previewPaywall != null -> null
            starterAccessActive || freeBasicsAccepted -> paywallReturnRoute.takeIf { it != HardPaywallFlow.ROUTE_PAYWALL } ?: HardPaywallFlow.ROUTE_HOME
            !hasProAccess &&
                paywallReturnRoute == HardPaywallFlow.ROUTE_WELCOME &&
                state.session == null &&
                HardPaywallFlow.needsFirstRule(onboardingCompleted, rules.isNotEmpty(), storageError) -> HardPaywallFlow.ROUTE_WELCOME
            else -> null
        }
        val interceptBack = when (activeRoute) {
            HardPaywallFlow.ROUTE_HOME -> currentTab != HomeTab.FOCUS
            HardPaywallFlow.ROUTE_WELCOME -> false
            HardPaywallFlow.ROUTE_PAYWALL -> paywallBackTarget != null
            else -> true
        }
        BackHandler(interceptBack) {
            if (activeRoute == HardPaywallFlow.ROUTE_HOME) {
                currentTab = HomeTab.FOCUS
                return@BackHandler
            }
            route = when (activeRoute) {
                HardPaywallFlow.ROUTE_PAYWALL -> paywallBackTarget ?: HardPaywallFlow.ROUTE_WELCOME
                HardPaywallFlow.ROUTE_EDIT -> {
                    if (HardPaywallFlow.needsFirstRule(onboardingCompleted, rules.isNotEmpty(), storageError)) {
                        OnboardingProfile.complete(this)
                        onboardingCompleted = true
                    }
                    editingTemplateId = null
                    currentTab = editorReturnTab
                    HardPaywallFlow.ROUTE_HOME
                }
                HardPaywallFlow.ROUTE_SETUP -> HardPaywallFlow.ROUTE_HOME
                HardPaywallFlow.ROUTE_ACCOUNT -> HardPaywallFlow.accountBackRoute(
                    returnRoute = accountReturnRoute,
                    hasProAccess = hasProAccess,
                    hasActiveSession = state.session != null,
                    onboardingCompleted = onboardingCompleted,
                    hasRules = rules.isNotEmpty(),
                    storageError = storageError,
                    starterAccessActive = starterAccessActive,
                    freeBasicsAccepted = freeBasicsAccepted,
                )
                HardPaywallFlow.ROUTE_FEEDBACK -> feedbackReturnRoute
                HardPaywallFlow.ROUTE_JOURNAL -> journalReturnRoute
                else -> HardPaywallFlow.ROUTE_HOME
            }
        }

        val routeSlidePx = with(density) { 20.dp.roundToPx() }
        fun routeOrder(target: String): Int = when (target) {
            HardPaywallFlow.ROUTE_WELCOME -> 0
            HardPaywallFlow.ROUTE_PAYWALL -> 1
            HardPaywallFlow.ROUTE_HOME -> 2
            HardPaywallFlow.ROUTE_EDIT -> 3
            HardPaywallFlow.ROUTE_SETUP -> 4
            HardPaywallFlow.ROUTE_SETTINGS -> 5
            HardPaywallFlow.ROUTE_ACCOUNT -> 6
            HardPaywallFlow.ROUTE_JOURNAL -> 7
            HardPaywallFlow.ROUTE_FEEDBACK -> 8
            else -> 2
        }

        Surface(Modifier.fillMaxSize(), color = Butter, contentColor = Ink) {
            AnimatedContent(
                targetState = activeRoute,
                label = "app-route",
                transitionSpec = {
                    if (motion) {
                        val dir = if (routeOrder(targetState) >= routeOrder(initialState)) 1 else -1
                        (fadeIn(OffzoneMotion.routeFadeSpring) + slideInHorizontally(OffzoneMotion.routePushSpring) { routeSlidePx * dir }) togetherWith
                            (fadeOut(tween(140)) + slideOutHorizontally(OffzoneMotion.routePushSpring) { -routeSlidePx * dir / 2 })
                    } else {
                        fadeIn(tween(OffzoneMotion.REDUCED_FADE_MS)) togetherWith fadeOut(tween(OffzoneMotion.REDUCED_FADE_MS))
                    }
                },
            ) { renderedRoute ->
            when (renderedRoute) {
                HardPaywallFlow.ROUTE_WELCOME -> OnboardingScreen(
                    onGetStarted = {
                        FunnelAnalytics.log(this@MainActivity, "welcome_started")
                        if (hasAppAccess || freeBasicsAccepted) enterAfterPro()
                        else openPaywall(returnTo = HardPaywallFlow.ROUTE_WELCOME)
                    },
                    onSignIn = { openAccount(returnTo = HardPaywallFlow.ROUTE_WELCOME, manageDirectly = true) },
                    onGoalSelected = { goal -> if (identity.verified) account.saveGoal(goal) },
                )
                HardPaywallFlow.ROUTE_EDIT -> RuleEditorScreen(
                    rule = rules.firstOrNull { it.id == editing },
                    defaultStart = OnboardingProfile.startMinutes(this@MainActivity),
                    onBack = {
                        if (HardPaywallFlow.needsFirstRule(onboardingCompleted, rules.isNotEmpty(), storageError)) {
                            OnboardingProfile.complete(this@MainActivity)
                            onboardingCompleted = true
                        }
                        editingTemplateId = null
                        currentTab = editorReturnTab
                        route = HardPaywallFlow.ROUTE_HOME
                    },
                    onSaved = { saved ->
                        error = null
                        FunnelAnalytics.log(this@MainActivity, "rule_saved")
                        val firstTime = !onboardingCompleted
                        if (firstTime) {
                            OnboardingProfile.complete(this@MainActivity)
                            onboardingCompleted = true
                        }
                        val isNewRule = editing == null
                        val wasEnabled = state.enabledRules.any { it.id == saved.id }
                        var blockedByProOnSave = false
                        if (wasEnabled) {
                            if (hasActiveCooldownForRule(saved.id) && state.connected && !storageError) {
                                requestRestoreSession(ruleId = saved.id, action = 3)
                            } else if (!FocusController.applyRuleChanges(saved.id)) {
                                error = R.string.save_error
                            }
                        } else if (isNewRule || saved.kind == RuleKind.OPEN_LIMIT) {
                            if (!ProAccessGate.canActivateRule(hasAppAccess, saved, state.enabledRules.size, alreadyEnabled = false)) {
                                blockedByProOnSave = true
                            } else if (FocusController.onRuleSaved(saved, isNew = isNewRule)) {
                                FunnelAnalytics.log(this@MainActivity, "rule_activated")
                            }
                        }
                        editing = saved.id
                        editingTemplateId = null
                        currentTab = if (firstTime) HomeTab.FOCUS else editorReturnTab
                        if (blockedByProOnSave) {
                            openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME)
                        } else {
                            route = HardPaywallFlow.afterRuleSavedRoute(firstTime, state.connected)
                        }
                    },
                    defaultEnd = OnboardingProfile.endMinutes(this@MainActivity),
                    template = SmartRuleTemplate.byId(editingTemplateId),
                    hasFullAccess = hasAppAccess,
                    onRequirePro = { openPaywall(returnTo = HardPaywallFlow.ROUTE_EDIT) },
                )
                HardPaywallFlow.ROUTE_SETUP -> AccessibilitySetupScreen(
                    connected = state.connected,
                    accessibilityStatus = state.accessibilityStatus,
                    ignoringBatteryOptimizations = state.ignoringBatteryOptimizations,
                    onEnable = { requestEnableAccessibility() },
                    onOpenBatterySettings = { openAppDetailsSettings() },
                    onSkip = { route = HardPaywallFlow.ROUTE_HOME },
                    onCreateScheduleRule = {
                        editing = null
                        editingTemplateId = null
                        editorReturnTab = HomeTab.FOCUS
                        route = HardPaywallFlow.ROUTE_EDIT
                    },
                )
                HardPaywallFlow.ROUTE_PAYWALL -> ProPaywallScreen(
                    store = account,
                    hasProAccess = hasProAccess,
                    hasActiveSession = state.session != null && !isHeroLocked(),
                    remainingMillis = state.remaining,
                    onRestoreSession = { requestRestoreSession() },
                    onDone = {
                        if (hasProAccess && rules.isNotEmpty() && state.enabledRules.isEmpty()) {
                            FocusController.autoArmSavedRule()
                        }
                        if (hasProAccess) {
                            pendingProNotice = getString(R.string.account_pro_restored)
                        }
                        enterAfterPro()
                    },
                    onOpenAccount = { plan, remind, manageDirectly ->
                        paywallResumePlan = plan
                        paywallResumeRemind = remind
                        openAccount(returnTo = HardPaywallFlow.ROUTE_PAYWALL, manageDirectly = manageDirectly)
                    },
                    onBack = paywallBackTarget?.let { target -> { route = target } },
                    resumePlanId = paywallResumePlan,
                    resumeRemind = paywallResumeRemind,
                    preview = previewPaywall,
                    isStarterExpired = isStarterExpired,
                    focusStats = focusStats,
                    onContinueFreeBasics = when {
                        isStarterExpired && previewPaywall == null -> ::acceptFreeBasics
                        previewPaywall == "expired" -> ({ route = HardPaywallFlow.ROUTE_HOME })
                        else -> null
                    },
                )
                HardPaywallFlow.ROUTE_ACCOUNT -> AccountScreen(
                    store = account,
                    hasProAccess = hasProAccess,
                    hasActiveSession = state.session != null && !isHeroLocked(),
                    onRestoreSession = { requestRestoreSession() },
                    onBack = {
                        route = HardPaywallFlow.accountBackRoute(
                            returnRoute = accountReturnRoute,
                            hasProAccess = hasProAccess,
                            hasActiveSession = state.session != null,
                            onboardingCompleted = onboardingCompleted,
                            hasRules = rules.isNotEmpty(),
                            storageError = storageError,
                            starterAccessActive = starterAccessActive,
                            freeBasicsAccepted = freeBasicsAccepted,
                        )
                    },
                    onJournal = if (hasAppAccess || freeBasicsAccepted) ({ journalReturnRoute = HardPaywallFlow.ROUTE_ACCOUNT; route = HardPaywallFlow.ROUTE_JOURNAL }) else null,
                    starterRemainingDays = starterRemainingDays,
                    onUpgrade = if (!hasProAccess) ({ openPaywall(returnTo = HardPaywallFlow.ROUTE_ACCOUNT) }) else null,
                    onFeedback = { openFeedback(HardPaywallFlow.ROUTE_ACCOUNT) },
                    onContinueFreeBasics = if (isStarterExpired) ::acceptFreeBasics else null,
                    initialManage = accountInitialManage,
                )
                HardPaywallFlow.ROUTE_FEEDBACK -> FeedbackScreen(
                    store = account,
                    onBack = { route = feedbackReturnRoute },
                )
                HardPaywallFlow.ROUTE_JOURNAL -> JournalScreen(
                    hasPro = hasAppAccess,
                    onBack = { route = journalReturnRoute },
                    accessCheck = { account.hasAppAccessEffective },
                    onReflectionSaved = { InAppReviewPrompt.recordPositiveMomentAndRequestIfEligible(this@MainActivity) },
                    onUpgrade = if (!hasAppAccess) ({ openPaywall(returnTo = HardPaywallFlow.ROUTE_JOURNAL) }) else null,
                )
                HardPaywallFlow.ROUTE_SETTINGS -> SettingsScreen(
                    state = state,
                    notifications = notifications,
                    homeClock = homeClock,
                    error = error,
                    onBack = { route = HardPaywallFlow.ROUTE_HOME },
                    onOpenAccount = { openAccount(returnTo = HardPaywallFlow.ROUTE_SETTINGS) },
                    onOpenJournal = { journalReturnRoute = HardPaywallFlow.ROUTE_SETTINGS; route = HardPaywallFlow.ROUTE_JOURNAL },
                    onOpenFeedback = { openFeedback(HardPaywallFlow.ROUTE_SETTINGS) },
                    onToggleNotifications = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else FocusController.setNotificationsEnabled(enabled)
                    },
                    onToggleMonitor = {
                        val firstPlaceRuleId = state.enabledRules.firstOrNull { it.kind == RuleKind.SCHEDULE && !it.anywhere }?.id
                        if (state.monitoringPlace) FocusController.stopPlaceMonitoring()
                        else requestPlace(2, firstPlaceRuleId)
                    },
                    onCheckArrival = {
                        val firstPlaceRuleId = state.enabledRules.firstOrNull { it.kind == RuleKind.SCHEDULE && !it.anywhere }?.id
                        requestPlace(0, firstPlaceRuleId)
                    },
                    onOpenAppSettings = { openAppDetailsSettings() },
                    onEnableAccessibility = { requestEnableAccessibility() },
                    onRequestUsageAccess = { usageDisclosure = true },
                    canRestore = (state.session != null || state.enabledRules.any { FocusController.isOpenLimitRuleLocked(it.id) }) && !isHeroLocked(),
                    onRestore = { requestRestoreSession() },
                )
                else -> {
                    val isExpanded = LocalConfiguration.current.screenWidthDp >= 600
                    val tabSlidePx = with(density) { 16.dp.roundToPx() }
                    val tabContent: @Composable (Modifier) -> Unit = { containerMod ->
                        AnimatedContent(
                            targetState = currentTab,
                            modifier = containerMod,
                            label = "home-tab",
                            transitionSpec = {
                                if (motion) {
                                    val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                    (fadeIn(OffzoneMotion.routeFadeSpring) + slideInHorizontally(OffzoneMotion.routePushSpring) { tabSlidePx * dir }) togetherWith
                                        (fadeOut(tween(120)) + slideOutHorizontally(OffzoneMotion.routePushSpring) { -tabSlidePx * dir / 2 })
                                } else {
                                    fadeIn(tween(OffzoneMotion.REDUCED_FADE_MS)) togetherWith fadeOut(tween(OffzoneMotion.REDUCED_FADE_MS))
                                }
                            },
                        ) { tab ->
                            when (tab) {
                                HomeTab.FOCUS -> FocusTab(
                                    state = state,
                                    rules = rules,
                                    habitat = habitat,
                                    storageError = storageError,
                                    notifications = notifications,
                                    homeClock = homeClock,
                                    openCountRefreshVersion = openCountRefreshVersion,
                                    isRefreshing = isRefreshing,
                                    onRefresh = triggerPullToRefresh,
                                    hasProAccess = hasProAccess,
                                    hasAppAccess = hasAppAccess,
                                    starterRemainingDays = starterRemainingDays,
                                    deepLockHealthy = deepLockHealthy,
                                    heroLocked = isHeroLocked(),
                                    error = error,
                                    onShowNotice = { msg -> scope.launch { homeSnackbar.showSnackbar(msg) } },
                                    onEnableAccessibility = { requestEnableAccessibility() },
                                    onOpenAppSettings = { openAppDetailsSettings() },
                                    onOpenSettings = { route = HardPaywallFlow.ROUTE_SETTINGS },
                                    onOpenAccount = { openAccount(returnTo = HardPaywallFlow.ROUTE_HOME) },
                                    onOpenPaywall = { openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME) },
                                    onCreateRule = {
                                        editing = null
                                        editingTemplateId = null
                                        editorReturnTab = HomeTab.FOCUS
                                        route = HardPaywallFlow.ROUTE_EDIT
                                    },
                                    onApplyTemplate = { template ->
                                        editing = null
                                        editingTemplateId = template.id
                                        editorReturnTab = HomeTab.FOCUS
                                        route = HardPaywallFlow.ROUTE_EDIT
                                    },
                                    onEnableRule = { ruleId ->
                                        val rule = rules.firstOrNull { it.id == ruleId }
                                        if (rule != null && !ProAccessGate.canActivateRule(hasAppAccess, rule, state.enabledRules.size)) {
                                            openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME)
                                        } else if (!FocusController.enableRule(ruleId)) {
                                            error = R.string.save_error
                                        } else {
                                            FunnelAnalytics.log(this@MainActivity, "rule_activated")
                                        }
                                    },
                                    onDisableRule = { ruleId ->
                                        if (!FocusController.disableRule(ruleId)) error = R.string.save_error
                                    },
                                    onStartRule = { rule ->
                                        if (!ProAccessGate.canStartRule(hasAppAccess, rule)) {
                                            openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME)
                                        } else if (!rule.anywhere) {
                                            requestPlace(1, rule.id)
                                        } else {
                                            FocusController.startPlaceFocus(this@MainActivity, rule.id)
                                        }
                                    },
                                    onRestoreHero = { requestRestoreSession() },
                                    onRestoreRule = { ruleId -> requestRestoreSession(ruleId = ruleId) },
                                )
                                HomeTab.RULES -> RulesTab(
                                    state = state,
                                    rules = rules,
                                    storageError = storageError,
                                    hasAppAccess = hasAppAccess,
                                    slotsFullNotice = slotsFullNotice,
                                    homeClock = homeClock,
                                    openCountRefreshVersion = openCountRefreshVersion,
                                    isRefreshing = isRefreshing,
                                    onRefresh = triggerPullToRefresh,
                                    onEnableAccessibility = { requestEnableAccessibility() },
                                    onOpenAppSettings = { openAppDetailsSettings() },
                                    onNewRule = {
                                        editing = null
                                        editingTemplateId = null
                                        editorReturnTab = HomeTab.RULES
                                        route = HardPaywallFlow.ROUTE_EDIT
                                    },
                                    onApplyTemplate = { template ->
                                        editing = null
                                        editingTemplateId = template.id
                                        editorReturnTab = HomeTab.RULES
                                        route = HardPaywallFlow.ROUTE_EDIT
                                    },
                                    onEditRule = { rule ->
                                        editing = rule.id
                                        editingTemplateId = null
                                        editorReturnTab = HomeTab.RULES
                                        route = HardPaywallFlow.ROUTE_EDIT
                                    },
                                    onToggleRule = { rule, wantEnable ->
                                        slotsFullNotice = false
                                        if (wantEnable) {
                                            val alreadyEnabled = state.enabledRules.any { it.id == rule.id }
                                            if (!ProAccessGate.canActivateRule(hasAppAccess, rule, state.enabledRules.size, alreadyEnabled)) {
                                                openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME)
                                            } else if (state.enabledRules.size >= RulePolicy.MAX_ENABLED_RULES && !alreadyEnabled) {
                                                slotsFullNotice = true
                                            } else if (!FocusController.enableRule(rule.id)) {
                                                error = R.string.save_error
                                            } else {
                                                FunnelAnalytics.log(this@MainActivity, "rule_activated")
                                            }
                                        } else {
                                            if (hasActiveCooldownForRule(rule.id) && state.connected && !storageError) {
                                                requestRestoreSession(ruleId = rule.id, action = 1)
                                            } else if (!FocusController.disableRule(rule.id)) {
                                                error = R.string.save_error
                                            }
                                        }
                                    },
                                    onApplyChanges = { ruleId ->
                                        if (hasActiveCooldownForRule(ruleId) && state.connected && !storageError) {
                                            requestRestoreSession(ruleId = ruleId, action = 3)
                                        } else if (!FocusController.applyRuleChanges(ruleId)) {
                                            error = R.string.save_error
                                        }
                                    },
                                    onDeleteRule = { ruleId ->
                                        slotsFullNotice = false
                                        if (hasActiveCooldownForRule(ruleId) && state.connected && !storageError) {
                                            requestRestoreSession(ruleId = ruleId, action = 2)
                                        } else if (!FocusController.ruleStore.delete(ruleId)) {
                                            error = R.string.save_error
                                        }
                                    },
                                )
                                HomeTab.INSIGHTS -> InsightsTab(
                                    insights = insights,
                                    rules = rules,
                                    state = state,
                                    hasAppAccess = hasAppAccess,
                                    isRefreshing = isRefreshing,
                                    onRefresh = triggerPullToRefresh,
                                    onRequestUsageAccess = { usageDisclosure = true },
                                    onOpenPaywall = { openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME) },
                                    accessCheck = { account.hasAppAccessEffective },
                                    onReflectionSaved = { InAppReviewPrompt.recordPositiveMomentAndRequestIfEligible(this@MainActivity) },
                                )
                            }
                        }
                    }

                    if (isExpanded) {
                        Row(
                            Modifier.fillMaxSize().background(Butter).windowInsetsPadding(WindowInsets.safeDrawing),
                        ) {
                            NavigationRail(
                                containerColor = WarmIvory,
                                contentColor = Ink,
                            ) {
                                Spacer(Modifier.height(12.dp))
                                HomeTab.entries.forEach { tab ->
                                    val isSelected = currentTab == tab
                                    NavigationRailItem(
                                        selected = isSelected,
                                        onClick = {
                                            if (currentTab != tab) {
                                                haptic.segmentTick()
                                                currentTab = tab
                                            }
                                        },
                                        icon = { Icon(tabIcon(tab), contentDescription = null) },
                                        label = {
                                            Text(
                                                stringResource(tabLabel(tab)),
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        colors = NavigationRailItemDefaults.colors(
                                            selectedIconColor = Pine,
                                            selectedTextColor = Pine,
                                            indicatorColor = Mint,
                                            unselectedIconColor = InkMuted,
                                            unselectedTextColor = InkMuted,
                                        ),
                                    )
                                }
                            }
                            VerticalDivider(color = PineHairline)
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                                tabContent(Modifier.fillMaxSize().widthIn(max = 760.dp))
                                SnackbarHost(homeSnackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
                            }
                        }
                    } else {
                        Scaffold(
                            containerColor = Butter,
                            contentWindowInsets = WindowInsets.safeDrawing,
                            snackbarHost = { SnackbarHost(homeSnackbar) },
                            bottomBar = {
                                Column {
                                    HorizontalDivider(color = PineHairline)
                                    NavigationBar(containerColor = WarmIvory, contentColor = Ink) {
                                        HomeTab.entries.forEach { tab ->
                                            val isSelected = currentTab == tab
                                            NavigationBarItem(
                                                selected = isSelected,
                                                onClick = {
                                                    if (currentTab != tab) {
                                                        haptic.segmentTick()
                                                        currentTab = tab
                                                    }
                                                },
                                                icon = { Icon(tabIcon(tab), contentDescription = null) },
                                                label = {
                                                    Text(
                                                        stringResource(tabLabel(tab)),
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                                alwaysShowLabel = true,
                                                colors = NavigationBarItemDefaults.colors(
                                                    selectedIconColor = Pine,
                                                    selectedTextColor = Pine,
                                                    indicatorColor = Mint,
                                                    unselectedIconColor = InkMuted,
                                                    unselectedTextColor = InkMuted,
                                                ),
                                            )
                                        }
                                    }
                                }
                            },
                        ) { innerPadding ->
                            tabContent(Modifier.fillMaxSize().padding(innerPadding))
                        }
                    }
                }
            }
            }
        }
        if (cooldownRestorePresented && isCooldownTargetActive(cooldownTargetRuleId)) {
            CooldownReleaseDialog(
                onKeepFocusing = {
                    RoomHabitatStore.awardCooldownResist(this@MainActivity)
                    cooldownRestorePresented = false
                    cooldownTargetRuleId = null
                    cooldownAction = 0
                },
                onRestoreNow = {
                    val targetId = cooldownTargetRuleId
                    val action = cooldownAction
                    cooldownRestorePresented = false
                    cooldownTargetRuleId = null
                    cooldownAction = 0
                    error = null
                    if (targetId != null) {
                        when (action) {
                            1 -> {
                                FocusController.restoreRuleByUser(targetId)
                                if (!FocusController.disableRule(targetId)) error = R.string.save_error
                            }
                            2 -> {
                                FocusController.restoreRuleByUser(targetId)
                                if (!FocusController.ruleStore.delete(targetId)) error = R.string.save_error
                                else slotsFullNotice = false
                            }
                            3 -> if (!FocusController.applyRuleChanges(targetId)) error = R.string.save_error
                            else -> FocusController.restoreRuleByUser(targetId)
                        }
                    } else {
                        when {
                            state.intervalState != null -> FocusController.endIntervalCycle()
                            state.quickSession -> FocusController.restoreQuickFocusByUser()
                            else -> FocusController.restoreByUser()
                        }
                    }
                },
            )
        }
        if (locationDisclosure) AlertDialog(
            onDismissRequest = { cancelPlaceRequest() },
            title = { Text(stringResource(R.string.location_disclosure_title)) },
            text = { Text(stringResource(R.string.location_disclosure_body), modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { continuePlaceRequest() }) { Text(stringResource(R.string.location_disclosure_agree)) } },
            dismissButton = { TextButton(onClick = { cancelPlaceRequest() }) { Text(stringResource(R.string.not_now)) } },
        )
        if (disclosure) AlertDialog(
            onDismissRequest = { disclosure = false },
            title = { Text(stringResource(R.string.disclosure_title)) },
            text = { Text(stringResource(R.string.disclosure_body), modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) {
                            AppSelection.preferences(this@MainActivity).edit().putBoolean("disclosure", true).commit()
                        }
                        disclosure = false
                        if (!saved) error = R.string.save_error else if (!openAccessibilitySettings()) error = R.string.setup_error
                    }
                }) { Text(stringResource(R.string.agree)) }
            },
            dismissButton = { TextButton(onClick = { disclosure = false }) { Text(stringResource(R.string.not_now)) } },
        )
        if (usageDisclosure) {
            UsageAccessDisclosureDialog(
                onDismiss = { usageDisclosure = false },
                onConfirm = {
                    usageDisclosure = false
                    openUsageAccessSettings(this@MainActivity)
                },
            )
        }
    }
}

private fun tabIcon(tab: HomeTab) = when (tab) {
    HomeTab.FOCUS -> OffzoneIcons.Focus
    HomeTab.RULES -> OffzoneIcons.Rules
    HomeTab.INSIGHTS -> OffzoneIcons.Insights
}

private fun tabLabel(tab: HomeTab) = when (tab) {
    HomeTab.FOCUS -> R.string.tab_focus
    HomeTab.RULES -> R.string.tab_rules
    HomeTab.INSIGHTS -> R.string.tab_insights
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun FocusTab(
    state: FocusState,
    rules: List<FocusRule>,
    habitat: RoomHabitatState,
    storageError: Boolean,
    notifications: Boolean,
    homeClock: Long,
    openCountRefreshVersion: Int,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    hasProAccess: Boolean,
    hasAppAccess: Boolean,
    starterRemainingDays: Int,
    deepLockHealthy: Boolean,
    heroLocked: Boolean,
    error: Int?,
    onShowNotice: (String) -> Unit,
    onEnableAccessibility: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenPaywall: () -> Unit,
    onCreateRule: () -> Unit,
    onApplyTemplate: (SmartRuleTemplate) -> Unit,
    onEnableRule: (String) -> Unit,
    onDisableRule: (String) -> Unit,
    onStartRule: (FocusRule) -> Unit,
    onRestoreHero: () -> Unit,
    onRestoreRule: (String) -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    val compactLayout = LocalConfiguration.current.fontScale < 1.35f
    var roomShopOpen by rememberSaveable { mutableStateOf(false) }

    val needsAction = storageError || !state.connected
    val interval = state.intervalState
    val activeSession = state.session
    val isRest = interval?.phase == IntervalPhase.REST
    val active = state.appliedRule
    val lockedOpenEntry = if (!needsAction && activeSession == null && interval == null) {
        state.enabledRules
            .filter { it.kind == RuleKind.OPEN_LIMIT && FocusController.isOpenLimitRuleLocked(it.id) }
            .mapNotNull { rule ->
                val lockedSnaps = state.openCountSnapshots[rule.id].orEmpty().values.filter { it.locked }
                val primarySnap = lockedSnaps.minByOrNull { it.nextResetAtWallMs ?: Long.MAX_VALUE } ?: return@mapNotNull null
                Triple(rule, lockedSnaps.size, primarySnap)
            }
            .maxWithOrNull(
                compareBy<Triple<FocusRule, Int, OpenCountSnapshot>> { FocusController.lockPriority(it.first.lockMode) }
                    .thenByDescending { it.second },
            )
    } else {
        null
    }
    val lockedOpenRule = lockedOpenEntry?.first
    val lockedOpenCount = lockedOpenEntry?.second ?: 0
    val lockedOpenSnap = lockedOpenEntry?.third
    val focused = activeSession != null || lockedOpenRule != null
    val hasActiveHero = focused || interval != null
    val openLimitPackages = remember(state.enabledRules) {
        state.enabledRules.filter { it.kind == RuleKind.OPEN_LIMIT }.flatMap { it.packages }.toSet()
    }
    val openLimitLabels by produceState(emptyMap<String, String>(), openLimitPackages) {
        value = if (openLimitPackages.isEmpty()) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                val pm = context.packageManager
                openLimitPackages.associateWith { pkg ->
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().ifBlank { pkg } }
                        .getOrDefault(pkg)
                }
            }
        }
    }
    val alertAppLabel = remember(state.enabledRules, state.openCountSnapshots, openLimitLabels) {
        state.enabledRules
            .filter { it.kind == RuleKind.OPEN_LIMIT }
            .flatMap { rule ->
                state.openCountSnapshots[rule.id].orEmpty().entries
                    .filter { (_, snap) -> !snap.locked && snap.limit >= 2 && snap.used == snap.limit - 1 }
                    .map { (pkg, _) -> openLimitLabels[pkg] ?: pkg }
            }
            .firstOrNull()
    }

    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = isRefreshing,
                containerColor = WarmIvory,
                color = Pine,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        },
    ) {
    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.home_your_space),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                if (deepLockHealthy) {
                    Surface(color = AccentSoft, shape = CircleShape, border = BorderStroke(1.dp, Pine.copy(alpha = 0.35f))) {
                        Text(
                            stringResource(R.string.lock_mode_deep_title),
                            style = MaterialTheme.typography.bodySmall,
                            color = AccentInk,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                } else if (!hasAppAccess) {
                    Surface(color = SoftButter, shape = CircleShape, border = BorderStroke(1.dp, Warning.copy(alpha = 0.35f))) {
                        Text(
                            stringResource(R.string.free_basics_badge),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                IconButton(onClick = onOpenSettings, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                    Icon(
                        Icons.Filled.Notifications,
                        contentDescription = stringResource(R.string.audit_settings),
                        tint = if (notifications) Pine else InkMuted,
                    )
                }
                IconButton(onClick = onOpenAccount, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                    Icon(
                        Icons.Filled.AccountCircle,
                        contentDescription = stringResource(R.string.m_account),
                        tint = Ink,
                    )
                }
            }
        }
        if (state.hasDeepLockWithoutAccessibility) {
            item {
                Surface(
                    color = DangerSoft,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.5.dp, Danger.copy(alpha = 0.5f)),
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.a11y_off_deep_lock_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Danger,
                        )
                        PrimaryButton(
                            onClick = onEnableAccessibility,
                            containerColor = Danger,
                            lipColor = Danger.copy(alpha = 0.72f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.a11y_off_open_settings))
                        }
                    }
                }
            }
        }
        item {
            NookPixelRoomView(
                habitat = habitat,
                needsSetup = needsAction,
                isGuarding = focused,
                isDeepLock = heroLocked || lockedOpenRule?.lockMode == FocusLockMode.DEEP_LOCK,
                alertAppLabel = alertAppLabel,
                onOpenShop = { roomShopOpen = true },
            )
        }
        item {
            val nowWallMs = remember(homeClock, openCountRefreshVersion, state.openCountVersion) {
                OpenCountTracker.effectiveNowMs(context, System.currentTimeMillis())
            }
            val scheduled = remember(homeClock, state.ruleEnabled, active) {
                state.ruleEnabled && active != null && active.kind == RuleKind.SCHEDULE && !RulePolicy.scheduleActive(active)
            }
            val canStartPrimary = active != null && !hasActiveHero && state.connected &&
                state.ruleEnabled && active.kind == RuleKind.SCHEDULE && !scheduled && !state.checkingPlace && !active.isAutoStartSchedule

            val cardColor = when {
                focused -> FocusSanctuary
                isRest -> AccentSoft
                needsAction -> SoftButter
                state.message == R.string.access_restored || state.message == R.string.session_finished -> AccentSoft
                else -> WarmIvory
            }
            val foreground = if (focused) OnFocusSanctuary else Ink
            val titleRes = when {
                isRest -> R.string.interval_phase_break
                focused -> R.string.home_in_focus
                storageError -> R.string.home_check_rules
                rules.isEmpty() -> R.string.home_create_first_rule
                state.message == R.string.engine_paused -> R.string.home_paused
                state.message == R.string.access_restored -> R.string.home_access_restored
                !state.connected && state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS -> R.string.a11y_interrupted_title
                !state.connected -> R.string.home_setup_needed
                !state.ruleEnabled -> R.string.home_ready_when_you_are
                active?.kind == RuleKind.DAILY_LIMIT || active?.kind == RuleKind.OPEN_LIMIT -> R.string.home_ready
                scheduled -> R.string.home_scheduled
                else -> R.string.home_ready
            }
            val sessionLabel = when {
                interval != null -> "${interval.preset.focusMinutes} / ${interval.preset.breakMinutes} ${stringResource(R.string.interval_round_status, interval.currentRound, interval.totalRounds)}"
                focused && state.quickSession -> stringResource(R.string.m_quick)
                lockedOpenRule != null -> lockedOpenRule.name
                focused -> state.enabledRules.firstOrNull { it.id == state.primaryRuleId }?.name
                    ?: state.enabledRules.firstOrNull { it.id in state.activeRuleSessions }?.name
                    ?: active?.name
                else -> active?.name
            }

            val heroLockMode = activeSession?.lockMode ?: lockedOpenRule?.lockMode
            val heroBlockedCount = activeSession?.packages?.size ?: lockedOpenCount
            Surface(
                color = cardColor,
                contentColor = foreground,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(
                    1.5.dp,
                    when {
                        focused -> PineLine
                        needsAction -> Warning.copy(alpha = 0.45f)
                        else -> PineHairline
                    },
                ),
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (heroLockMode != null) {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(color = OnFocusSanctuary.copy(alpha = 0.14f), contentColor = OnFocusSanctuary, shape = CircleShape) {
                                Text(
                                    lockModeTitle(heroLockMode),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                            Text(
                                stringResource(R.string.focus_targets_paused, heroBlockedCount),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = OnFocusSanctuary.copy(alpha = 0.84f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else if (interval?.phase == IntervalPhase.REST) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(color = Pine, contentColor = OnPine, shape = CircleShape) {
                                Text(
                                    stringResource(R.string.interval_round_status, interval.currentRound, interval.totalRounds),
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (hasActiveHero) {
                            sessionLabel?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (focused) OnFocusSanctuary.copy(alpha = 0.86f) else Ink,
                                )
                            }
                        } else if (state.ruleEnabled && active != null) {
                            Text(
                                active.name,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = AccentInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(stringResource(titleRes), style = MaterialTheme.typography.headlineSmall)
                        if (activeSession != null || isRest) {
                            val remainingMs = interval?.remaining(homeClock) ?: state.remaining
                            val seconds = (remainingMs + 999L) / 1000L
                            Text(
                                formatCountdown(seconds),
                                style = HeroTimerTextStyle,
                            )
                        } else if (lockedOpenRule != null && lockedOpenSnap != null) {
                            val rem = ((lockedOpenSnap.nextResetAtWallMs ?: nowWallMs) - nowWallMs).coerceAtLeast(60_000L)
                            Text(
                                stringResource(
                                    R.string.rule_open_limit_locked,
                                    lockedOpenSnap.used,
                                    lockedOpenSnap.limit,
                                    formatOpenLimitDuration(context, rem),
                                ),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                color = OnFocusSanctuary.copy(alpha = 0.88f),
                            )
                        } else if (scheduled && active != null) {
                            RulePolicy.nextStart(active)?.let { next ->
                                val time = timeLabel(context, next.hour * 60 + next.minute)
                                Text(
                                    if (next.toLocalDate() == LocalDate.now(next.zone)) stringResource(R.string.home_starts_at, time)
                                    else stringResource(R.string.home_starts_on, dayLabel(next.dayOfWeek, TextStyle.FULL, locale), time),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkMuted,
                                )
                            }
                        } else if (!needsAction && state.ruleEnabled && active?.kind == RuleKind.OPEN_LIMIT) {
                            val openPrimary = state.openCountSnapshots[active.id].orEmpty().values
                                .maxByOrNull { it.used.toFloat() / it.limit.coerceAtLeast(1) }
                            val openSummary = if (openPrimary != null) {
                                "${stringResource(R.string.rule_open_limit_summary, openPrimary.limit)} · ${stringResource(R.string.rule_open_limit_used, openPrimary.used, openPrimary.limit)}"
                            } else {
                                stringResource(R.string.rule_open_limit_summary, active.effectiveDailyOpenLimit)
                            }
                            Text(
                                openSummary,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                color = InkMuted,
                            )
                        } else if (!state.connected && !storageError && !hasActiveHero) {
                            Text(
                                stringResource(
                                    if (state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS) R.string.a11y_interrupted_body
                                    else R.string.a11y_setup_path_hint,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = InkMuted,
                            )
                        }
                    }

                    if (interval?.phase == IntervalPhase.REST) {
                        LinearProgressIndicator(
                            progress = { interval.progress(homeClock) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                            color = Pine,
                            trackColor = PineHairline,
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                        )
                        PrimaryButton(
                            onClick = { FocusController.skipIntervalBreak() },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.interval_skip_break)) }
                        TextButton(
                            onClick = { FocusController.endIntervalCycle(countEarlyExit = false) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.interval_end_cycle), color = Ink) }
                    } else if (activeSession != null) {
                        val progress = interval?.progress(homeClock) ?: activeSession.progress(homeClock)
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                            color = Pine,
                            trackColor = OnFocusSanctuary.copy(alpha = 0.20f),
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                        )
                        if (heroLocked) {
                            Text(
                                stringResource(R.string.lock_active_footer),
                                style = MaterialTheme.typography.bodyMedium,
                                color = OnFocusSanctuary.copy(alpha = 0.88f),
                            )
                        } else {
                            PrimaryButton(
                                onClick = onRestoreHero,
                                containerColor = OnFocusSanctuary,
                                lipColor = Color(0xFFCBD5E1),
                                contentColor = FocusSanctuary,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (interval != null) R.string.interval_end_cycle else R.string.restore,
                                    ),
                                )
                            }
                        }
                    } else if (lockedOpenRule != null) {
                        if (lockedOpenRule.lockMode == FocusLockMode.DEEP_LOCK || heroLocked) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    OffzoneIcons.Lock,
                                    contentDescription = null,
                                    tint = OnFocusSanctuary.copy(alpha = 0.88f),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    stringResource(R.string.shield_deep_lock_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = OnFocusSanctuary.copy(alpha = 0.88f),
                                )
                            }
                        } else {
                            PrimaryButton(
                                onClick = onRestoreHero,
                                containerColor = OnFocusSanctuary,
                                lipColor = Color(0xFFCBD5E1),
                                contentColor = FocusSanctuary,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.restore)) }
                        }
                    } else {
                        val readyRule = active?.takeIf { canStartPrimary }
                        when {
                            !state.connected -> {
                                PrimaryButton(onClick = onEnableAccessibility, modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        stringResource(
                                            if (state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS) R.string.a11y_off_open_settings
                                            else R.string.enable,
                                        ),
                                    )
                                }
                                if (state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS && !state.ignoringBatteryOptimizations) {
                                    Text(
                                        stringResource(R.string.a11y_battery_unrestricted_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = InkMuted,
                                    )
                                    SecondaryButton(onClick = onOpenAppSettings, modifier = Modifier.fillMaxWidth()) {
                                        Text(stringResource(R.string.a11y_battery_unrestricted_cta))
                                    }
                                }
                            }
                            storageError -> Unit
                            readyRule != null -> PrimaryButton(
                                onClick = { onStartRule(readyRule) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (readyRule.lockMode == FocusLockMode.DEEP_LOCK) R.string.lock_start_deep_lock
                                        else R.string.start_focus,
                                    ),
                                )
                            }
                            rules.isEmpty() -> PrimaryButton(onClick = onCreateRule, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.home_create_rule))
                            }
                            !state.ruleEnabled -> {
                                rules.firstOrNull()?.let { firstRule ->
                                    PrimaryButton(
                                        onClick = { onEnableRule(firstRule.id) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.home_activate_rule, firstRule.name))
                                    }
                                }
                                TextButton(onClick = onCreateRule, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.home_create_rule), color = AccentInk)
                                }
                            }
                            else -> Unit
                        }
                    }

                    (error ?: state.message)?.takeUnless {
                        it == R.string.engine_rule_ready ||
                            it == R.string.engine_reconnected ||
                            it == R.string.engine_started ||
                            it == R.string.engine_paused ||
                            it == R.string.access_restored ||
                            it == R.string.session_finished
                    }?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }

                    if (state.checkingPlace) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = PineHairline)
                }
            }
        }

        if (StarterAccess.showsExpiryReminderBanner(hasProAccess, starterRemainingDays)) {
            item {
                Surface(
                    color = SoftButter,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.5.dp, Warning.copy(alpha = 0.35f)),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            if (starterRemainingDays == 1) stringResource(R.string.starter_days_left_one)
                            else stringResource(R.string.starter_days_left_many, starterRemainingDays),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenPaywall, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pro_see_plans), color = AccentInk)
                        }
                    }
                }
            }
        }

        if (rules.isEmpty() && !storageError && !focused) {
            item {
                Surface(
                    color = WarmIvory,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.5.dp, PineHairline),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.template_section_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Ink,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmartRuleTemplate.all.forEach { tpl ->
                                OffzoneChip(
                                    selected = false,
                                    onClick = { onApplyTemplate(tpl) },
                                ) { Text(stringResource(tpl.titleRes)) }
                            }
                        }
                    }
                }
            }
        }
        if (state.enabledRules.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.focus_armed_rules_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCreateRule, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.home_new_rule), color = AccentInk)
                    }
                }
            }
            items(state.enabledRules, key = { "armed_${it.id}" }) { rule ->
                val openSnaps = if (rule.kind == RuleKind.OPEN_LIMIT) state.openCountSnapshots[rule.id].orEmpty() else emptyMap()
                val openLocked = rule.kind == RuleKind.OPEN_LIMIT && FocusController.isOpenLimitRuleLocked(rule.id)
                val isBlocking = rule.id in state.activeRuleSessions || openLocked
                val ruleLocked = FocusController.isRuleLocked(rule.id)
                val usedSec = state.dailyUsageSeconds[rule.id] ?: 0L
                val nowWallMs = remember(homeClock, openCountRefreshVersion, state.openCountVersion) {
                    OpenCountTracker.effectiveNowMs(context, System.currentTimeMillis())
                }
                val subtitle = when {
                    !state.connected -> stringResource(
                        if (state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS) R.string.a11y_interrupted_title
                        else R.string.home_setup_needed,
                    )
                    rule.kind == RuleKind.DAILY_LIMIT && isBlocking -> stringResource(R.string.rule_limit_reached_today)
                    rule.kind == RuleKind.DAILY_LIMIT -> {
                        val base = stringResource(R.string.rule_limit_under, rule.effectiveDailyLimitMinutes)
                        if (usedSec >= 60L) "$base · ${stringResource(R.string.insights_budget_progress, (usedSec / 60L).toInt(), rule.effectiveDailyLimitMinutes)}" else base
                    }
                    rule.kind == RuleKind.OPEN_LIMIT && openLocked -> {
                        val primary = openSnaps.values.filter { it.locked }.minByOrNull { it.nextResetAtWallMs ?: Long.MAX_VALUE }
                        if (primary != null) {
                            val rem = ((primary.nextResetAtWallMs ?: nowWallMs) - nowWallMs).coerceAtLeast(60_000L)
                            stringResource(R.string.rule_open_limit_locked, primary.used, primary.limit, formatOpenLimitDuration(context, rem))
                        } else {
                            stringResource(R.string.rule_open_limit_under, rule.effectiveDailyOpenLimit)
                        }
                    }
                    rule.kind == RuleKind.OPEN_LIMIT -> {
                        val base = stringResource(R.string.rule_open_limit_under, rule.effectiveDailyOpenLimit)
                        val primary = openSnaps.values.maxByOrNull { it.used.toFloat() / it.limit.coerceAtLeast(1) }
                        if (primary != null) {
                            "$base · ${stringResource(R.string.rule_open_limit_used, primary.used, primary.limit)}"
                        } else {
                            base
                        }
                    }
                    isBlocking -> "${stringResource(R.string.home_in_focus)} · ${timeLabel(context, rule.endMinutes)}"
                    !RulePolicy.scheduleActive(rule) -> "${stringResource(R.string.home_scheduled)} · ${scheduleLabel(rule)}"
                    !rule.anywhere -> "${rule.placeLabel.ifBlank { stringResource(R.string.audit_saved_place) }} · ${timeLabel(context, rule.endMinutes)}"
                    else -> "${stringResource(R.string.home_ready)} · ${timeLabel(context, rule.endMinutes)}"
                }
                val canStartThis = rule.kind == RuleKind.SCHEDULE && !isBlocking && !rule.isAutoStartSchedule &&
                    state.connected && RulePolicy.scheduleActive(rule) && !state.checkingPlace && !storageError

                Surface(
                    color = when {
                        openLocked -> DangerSoft
                        isBlocking -> AccentSoft
                        else -> WarmIvory
                    },
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(
                        1.5.dp,
                        when {
                            openLocked -> Danger
                            isBlocking -> Pine
                            else -> PineHairline
                        },
                    ),
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val infoBlock: @Composable (Modifier) -> Unit = { m ->
                            Column(m, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(rule.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Ink)
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                    color = when {
                                        openLocked -> Danger
                                        !state.connected -> Warning
                                        else -> InkMuted
                                    },
                                )
                            }
                        }
                        val actionBlock: @Composable () -> Unit = {
                            when {
                                ruleLocked -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(OffzoneIcons.Lock, contentDescription = null, tint = if (openLocked) Danger else AccentInk, modifier = Modifier.size(16.dp))
                                    Text(
                                        stringResource(R.string.lock_mode_deep_title),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = if (openLocked) Danger else AccentInk,
                                    )
                                }
                                isBlocking -> OutlinedButton(
                                    onClick = { onRestoreRule(rule.id) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.5.dp, PineLine),
                                ) { Text(stringResource(R.string.restore), color = Ink) }
                                canStartThis -> PrimaryButton(
                                    onClick = { onStartRule(rule) },
                                ) { Text(stringResource(R.string.start_focus)) }
                                else -> TextButton(
                                    onClick = { onDisableRule(rule.id) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.m_pause), color = InkMuted) }
                            }
                        }
                        if (compactLayout) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                infoBlock(Modifier.weight(1f))
                                actionBlock()
                            }
                        } else {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                infoBlock(Modifier.fillMaxWidth())
                                actionBlock()
                            }
                        }
                        if (rule.kind == RuleKind.OPEN_LIMIT && rule.packages.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                rule.packages.sorted().forEach { pkg ->
                                    val label = openLimitLabels[pkg] ?: pkg
                                    val snap = openSnaps[pkg]
                                    val used = snap?.used ?: 0
                                    val limit = (snap?.limit ?: rule.openLimitFor(pkg)).coerceAtLeast(1)
                                    OpenCountSegmentedRow(
                                        appLabel = label,
                                        used = used,
                                        limit = limit,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

    }
    }
    if (roomShopOpen) {
        NookRoomShopSheet(
            habitat = habitat,
            onDismiss = { roomShopOpen = false },
            onActionFeedback = onShowNotice,
        )
    }
}

/**
 * Swiss Studio Minimal chunky segmented progress bar for per-app Open-Count rules.
 * Limits <= 10 render crisp individual rounded segments; limits > 10 render a crisp bar.
 * Colors shift from Ink -> Warning Amber (1 open remaining) -> Danger Crimson (used >= limit).
 */
@Composable
private fun OpenCountSegmentedRow(
    appLabel: String,
    used: Int,
    limit: Int,
) {
    val safeLimit = limit.coerceAtLeast(1)
    val clampedUsed = used.coerceAtLeast(0)
    val isLocked = clampedUsed >= safeLimit
    val isLastOpen = !isLocked && safeLimit >= 2 && clampedUsed == safeLimit - 1
    val activeColor = when {
        isLocked -> Danger
        isLastOpen -> Warning
        else -> Ink
    }
    val trackColor = PineHairline

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = appLabel,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$clampedUsed/$safeLimit",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
                color = activeColor,
            )
        }
        if (safeLimit <= 10) {
            Row(
                modifier = Modifier.fillMaxWidth().height(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                repeat(safeLimit) { index ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (index < clampedUsed) activeColor else trackColor),
                    )
                }
            }
        } else {
            val fraction = (clampedUsed.toFloat() / safeLimit.toFloat()).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(trackColor),
            ) {
                if (fraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(activeColor),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun RulesTab(
    state: FocusState,
    rules: List<FocusRule>,
    storageError: Boolean,
    hasAppAccess: Boolean,
    slotsFullNotice: Boolean,
    homeClock: Long,
    openCountRefreshVersion: Int,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onEnableAccessibility: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onNewRule: () -> Unit,
    onApplyTemplate: (SmartRuleTemplate) -> Unit,
    onEditRule: (FocusRule) -> Unit,
    onToggleRule: (FocusRule, Boolean) -> Unit,
    onApplyChanges: (String) -> Unit,
    onDeleteRule: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    var deleting by remember { mutableStateOf<FocusRule?>(null) }
    val openLimitPackages = remember(rules) {
        rules.filter { it.kind == RuleKind.OPEN_LIMIT }.flatMap { it.packages }.toSet()
    }
    val openLimitLabels by produceState(emptyMap<String, String>(), openLimitPackages) {
        value = if (openLimitPackages.isEmpty()) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                val pm = context.packageManager
                openLimitPackages.associateWith { pkg ->
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().ifBlank { pkg } }
                        .getOrDefault(pkg)
                }
            }
        }
    }

    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = isRefreshing,
                containerColor = WarmIvory,
                color = Pine,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        },
    ) {
    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.tab_rules), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                FilledTonalButton(
                    onClick = onNewRule,
                    enabled = !storageError,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Mint, contentColor = Pine),
                ) { Text(stringResource(R.string.home_new_rule)) }
            }
        }
        if (!state.connected && !storageError) {
            item {
                val interrupted = state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS
                Surface(
                    color = SoftButter,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, Warning.copy(alpha = 0.5f)),
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(if (interrupted) R.string.a11y_interrupted_title else R.string.home_setup_needed),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Warning,
                        )
                        Text(
                            stringResource(if (interrupted) R.string.a11y_interrupted_body else R.string.rule_needs_accessibility),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink,
                        )
                        PrimaryButton(onClick = onEnableAccessibility, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(if (interrupted) R.string.a11y_off_open_settings else R.string.enable))
                        }
                        if (interrupted && !state.ignoringBatteryOptimizations) {
                            SecondaryButton(onClick = onOpenAppSettings, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.a11y_battery_unrestricted_cta))
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.template_section_title), style = MaterialTheme.typography.titleMedium, color = Ink)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(SmartRuleTemplate.all, key = { it.id }) { template ->
                        val summary = when {
                            template.kind == RuleKind.DAILY_LIMIT -> stringResource(R.string.rule_daily_limit_minutes, template.dailyLimitMinutes)
                            template.requiresPlaceByDefault -> "${timeLabel(context, template.startMinutes)}–${timeLabel(context, template.endMinutes)} · ${stringResource(R.string.template_study_zone_place)}"
                            else -> "${timeLabel(context, template.startMinutes)}–${timeLabel(context, template.endMinutes)}"
                        }
                        val icon = when {
                            template.kind == RuleKind.DAILY_LIMIT -> OffzoneIcons.DailyLimit
                            template.requiresPlaceByDefault -> OffzoneIcons.Place
                            else -> OffzoneIcons.Schedule
                        }
                        Surface(
                            modifier = Modifier
                                .widthIn(min = 168.dp, max = 220.dp)
                                .heightIn(min = 96.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable(enabled = !storageError) {
                                    haptic.segmentTick()
                                    onApplyTemplate(template)
                                },
                            color = WarmIvory,
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, PineHairline),
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(icon, contentDescription = null, tint = Pine, modifier = Modifier.size(22.dp))
                                Text(
                                    stringResource(template.titleRes),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(summary, style = MaterialTheme.typography.bodySmall, color = InkMuted, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
        if (!hasAppAccess) {
            item {
                Surface(color = SoftButter, shape = RoundedCornerShape(16.dp)) {
                    Text(
                        stringResource(R.string.free_basics_rule_limit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        if (slotsFullNotice || state.enabledRules.size >= RulePolicy.MAX_ENABLED_RULES) {
            item {
                Surface(color = SoftButter, shape = RoundedCornerShape(16.dp)) {
                    Text(
                        stringResource(R.string.rule_limit_slots_full),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ink,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        if (storageError) {
            item { Text(stringResource(R.string.engine_storage_error), color = MaterialTheme.colorScheme.error) }
        }
        if (rules.isEmpty() && !storageError) {
            item {
                Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                    Column(
                        Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        NookCatView(NookExpression.READY, Modifier.size(72.dp))
                        Text(stringResource(R.string.home_create_first_rule), style = MaterialTheme.typography.titleMedium, color = Ink)
                        PrimaryButton(onClick = onNewRule, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.home_create_rule))
                        }
                    }
                }
            }
        }
        items(rules, key = { it.id }) { rule ->
            val enabledEntry = state.enabledRules.firstOrNull { it.id == rule.id }
            val isEnabled = enabledEntry != null
            val unapplied = enabledEntry != null && enabledEntry != rule
            val ruleLocked = FocusController.isRuleLocked(rule.id)
            val icon = when {
                rule.kind == RuleKind.OPEN_LIMIT -> OffzoneIcons.OpenCount
                rule.kind == RuleKind.DAILY_LIMIT -> OffzoneIcons.DailyLimit
                !rule.anywhere -> OffzoneIcons.Place
                else -> OffzoneIcons.Schedule
            }
            val openSnaps = if (rule.kind == RuleKind.OPEN_LIMIT && isEnabled) {
                state.openCountSnapshots[rule.id].orEmpty()
            } else {
                emptyMap()
            }
            val openLocked = rule.kind == RuleKind.OPEN_LIMIT && isEnabled && FocusController.isOpenLimitRuleLocked(rule.id)
            val openLockedEntry = if (openLocked) {
                openSnaps.entries
                    .filter { it.value.locked }
                    .minByOrNull { it.value.nextResetAtWallMs ?: Long.MAX_VALUE }
            } else {
                null
            }
            val openPrimaryEntry = openSnaps.entries
                .maxByOrNull { it.value.used.toFloat() / it.value.limit.coerceAtLeast(1) }
            val nowWallMs = remember(homeClock, openCountRefreshVersion, state.openCountVersion) {
                OpenCountTracker.effectiveNowMs(context, System.currentTimeMillis())
            }
            val summaryText = when (rule.kind) {
                RuleKind.DAILY_LIMIT -> "${stringResource(R.string.rule_daily_limit_minutes, rule.effectiveDailyLimitMinutes)} · ${daysLabel(rule.days)} · ${lockModeTitle(rule.lockMode)}"
                RuleKind.OPEN_LIMIT -> {
                    val base = stringResource(R.string.rule_open_limit_summary, rule.effectiveDailyOpenLimit)
                    if (isEnabled && openLockedEntry == null && openPrimaryEntry != null) {
                        "$base · ${stringResource(R.string.rule_open_limit_used, openPrimaryEntry.value.used, openPrimaryEntry.value.limit)}"
                    } else {
                        "$base · ${daysLabel(rule.days)} · ${lockModeTitle(rule.lockMode)}"
                    }
                }
                RuleKind.SCHEDULE -> "${scheduleLabel(rule)} · ${lockModeTitle(rule.lockMode)}"
            }
            val openLockedText = if (rule.kind == RuleKind.OPEN_LIMIT && openLockedEntry != null) {
                val rem = ((openLockedEntry.value.nextResetAtWallMs ?: nowWallMs) - nowWallMs).coerceAtLeast(60_000L)
                stringResource(
                    R.string.rule_open_limit_locked,
                    openLockedEntry.value.used,
                    openLockedEntry.value.limit,
                    formatOpenLimitDuration(context, rem),
                )
            } else {
                null
            }
            val openPerAppText = if (rule.kind == RuleKind.OPEN_LIMIT && (rule.perAppOpenLimits.isNotEmpty() || openSnaps.isNotEmpty())) {
                rule.packages.sorted().joinToString(" · ") { pkg ->
                    val label = openLimitLabels[pkg] ?: pkg
                    val snap = openSnaps[pkg]
                    if (snap != null) "$label ${snap.used}/${snap.limit}" else "$label ${rule.openLimitFor(pkg)}"
                }
            } else {
                null
            }
            val modeDetail = when {
                rule.kind == RuleKind.DAILY_LIMIT -> null
                rule.kind == RuleKind.OPEN_LIMIT -> if (isEnabled && openLockedEntry == null && openPrimaryEntry != null) {
                    "${daysLabel(rule.days)} · ${lockModeTitle(rule.lockMode)}"
                } else {
                    null
                }
                !rule.anywhere -> rule.placeLabel.ifBlank { stringResource(R.string.audit_saved_place) }
                rule.autoStart -> stringResource(R.string.rule_auto_start_toggle)
                else -> stringResource(R.string.editor_time_only_place)
            }

            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = WarmIvory),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.5.dp, if (isEnabled) PineLine else PineHairline),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(icon, contentDescription = null, tint = if (isEnabled) Pine else InkMuted, modifier = Modifier.padding(top = 4.dp).size(22.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(rule.name, style = MaterialTheme.typography.titleLarge, color = Ink)
                            Text(summaryText, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"), color = Ink)
                            openLockedText?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = Warning)
                            }
                            openPerAppText?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = InkMuted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            modeDetail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = InkMuted) }
                            Text(
                                stringResource(R.string.apps_selected, rule.packages.size),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                color = InkMuted,
                            )
                        }
                        if (ruleLocked) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    OffzoneIcons.Lock,
                                    contentDescription = stringResource(R.string.lock_mode_deep_title),
                                    tint = Pine,
                                )
                            }
                        } else {
                            Switch(
                                checked = isEnabled,
                                enabled = !storageError,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = OnPine,
                                    checkedTrackColor = Pine,
                                    uncheckedThumbColor = InkMuted,
                                    uncheckedTrackColor = WarmIvory,
                                    uncheckedBorderColor = PineLine,
                                ),
                                onCheckedChange = { checked ->
                                    haptic.toggle(checked)
                                    onToggleRule(rule, checked)
                                },
                            )
                        }
                    }
                    if (unapplied) Text(stringResource(R.string.m_unapplied), color = Warning, style = MaterialTheme.typography.bodyMedium)
                    if (isEnabled && !state.connected) {
                        Text(stringResource(R.string.rule_needs_accessibility), color = Warning, style = MaterialTheme.typography.bodySmall)
                    }
                    if (!isEnabled && rule.id in state.pausedByPlanLimitIds) {
                        Text(stringResource(R.string.rule_paused_plan_limit), color = Warning, style = MaterialTheme.typography.bodySmall)
                    }
                    if (ruleLocked) {
                        Text(
                            stringResource(R.string.lock_mode_active_edit_blocked),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Pine,
                        )
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onEditRule(rule) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.m_edit))
                            }
                            if (unapplied) {
                                OutlinedButton(
                                    onClick = { onApplyChanges(rule.id) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.m_apply)) }
                            }
                            TextButton(
                                onClick = { deleting = rule },
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text(stringResource(R.string.m_delete)) }
                        }
                    }
                }
            }
        }
    }
    }

    deleting?.let { rule ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.m_delete)) },
            text = { Text(stringResource(R.string.m_delete_note, rule.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteRule(rule.id)
                        deleting = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.m_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.not_now))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InsightsTab(
    insights: FocusInsightsSnapshot,
    rules: List<FocusRule>,
    state: FocusState,
    hasAppAccess: Boolean,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onRequestUsageAccess: () -> Unit,
    onOpenPaywall: () -> Unit,
    accessCheck: () -> Boolean,
    onReflectionSaved: () -> Unit,
) {
    val config = LocalConfiguration.current
    val locale = config.locales[0]
    val compactGrid = config.fontScale < 1.35f
    val largeFont = config.fontScale >= 1.5f
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val haptic = LocalHapticFeedback.current
    val motion = LocalMotion.current

    val journalUi = rememberJournalUiState(accessCheck, onReflectionSaved)
    val exportLauncher = rememberJournalExportLauncher(journalUi)
    val importLauncher = rememberJournalImportLauncher(journalUi)

    val dailyLimitRules = remember(rules, state.enabledRules) {
        val enabledById = state.enabledRules.associateBy { it.id }
        rules.filter { it.kind == RuleKind.DAILY_LIMIT }.map { enabledById[it.id] ?: it }
    }
    val hasOpenLimitRules = remember(rules, state.enabledRules) {
        rules.any { it.kind == RuleKind.OPEN_LIMIT } || state.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT }
    }
    var selectedDayKey by rememberSaveable {
        mutableStateOf(insights.last7Days.lastOrNull()?.dayKey ?: FocusStatsStore.dayKey(LocalDate.now()))
    }
    val selectedPoint = insights.last7Days.firstOrNull { it.dayKey == selectedDayKey } ?: insights.last7Days.lastOrNull()

    val pullState = rememberPullToRefreshState()
    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            state = pullState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = isRefreshing,
                    containerColor = WarmIvory,
                    color = Pine,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
        LazyColumn(
            Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Text(stringResource(R.string.tab_insights), style = MaterialTheme.typography.headlineSmall)
            }
            item {
                val todayText = formatMinutesSummary(insights.todayMinutes)
                val weekText = formatMinutesSummary(insights.weekMinutes)
                val streakText = stringResource(R.string.stats_streak_days, insights.streakDays)
                val completionText = insights.completionRatePercent?.let { "$it%" } ?: "—"

                Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                    if (compactGrid) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                FocusStatCell(todayText, stringResource(R.string.stats_today_label), Modifier.weight(1f))
                                FocusStatCell(weekText, stringResource(R.string.insights_week_label), Modifier.weight(1f))
                            }
                            HorizontalDivider(color = PineHairline)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                FocusStatCell(streakText, stringResource(R.string.stats_streak_label), Modifier.weight(1f))
                                FocusStatCell(completionText, stringResource(R.string.insights_completion_label), Modifier.weight(1f))
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            FocusStatCell(todayText, stringResource(R.string.stats_today_label), Modifier.fillMaxWidth())
                            FocusStatCell(weekText, stringResource(R.string.insights_week_label), Modifier.fillMaxWidth())
                            FocusStatCell(streakText, stringResource(R.string.stats_streak_label), Modifier.fillMaxWidth())
                            FocusStatCell(completionText, stringResource(R.string.insights_completion_label), Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            item {
                Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(stringResource(R.string.insights_chart_title), style = MaterialTheme.typography.titleLarge, color = Ink)
                        val hasChartData = insights.last7Days.any { it.minutes > 0 || it.sessions > 0 }
                        if (!hasChartData) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                NookCatView(NookExpression.REFLECTION, Modifier.size(72.dp))
                                Text(
                                    stringResource(R.string.insights_chart_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkMuted,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        } else {
                            selectedPoint?.let { point ->
                                val dayDate = remember(point.dayKey, dateFormat) { point.date.format(dateFormat) }
                                Text(
                                    "$dayDate · ${formatMinutesSummary(point.minutes)} · ${point.sessions} ${stringResource(R.string.stats_sessions_label)}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                    color = Pine,
                                )
                            }
                            val maxMinutes = insights.last7Days.maxOf { it.minutes }.coerceAtLeast(1)
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                val scrollable = maxWidth < 336.dp
                                val rowModifier = if (scrollable) {
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                } else {
                                    Modifier.fillMaxWidth()
                                }
                                Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    insights.last7Days.forEach { point ->
                                        val isSelected = point.dayKey == selectedPoint?.dayKey
                                        val fractionTarget = if (point.minutes <= 0) 0.08f else (point.minutes.toFloat() / maxMinutes.toFloat()).coerceIn(0.14f, 1f)
                                        val animatedFraction = animateFloatAsState(
                                            targetValue = fractionTarget,
                                            animationSpec = if (motion) OffzoneMotion.stateMorphSpring else tween(0),
                                            label = "bar-${point.dayKey}",
                                        )
                                        val weekdayShort = point.date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale)
                                        val weekdayFull = point.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
                                        val weekdayMinutesText = stringResource(R.string.minutes, point.minutes)
                                        val columnMod = (if (scrollable) Modifier.width(48.dp) else Modifier.weight(1f).widthIn(min = 48.dp))
                                            .heightIn(min = 120.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                haptic.segmentTick()
                                                selectedDayKey = point.dayKey
                                            }
                                            .semantics {
                                                selected = isSelected
                                                contentDescription = "$weekdayFull, $weekdayMinutesText"
                                            }
                                            .padding(vertical = 6.dp)
                                        Column(
                                            modifier = columnMod,
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Bottom,
                                        ) {
                                            Box(
                                                Modifier.height(88.dp).fillMaxWidth(),
                                                contentAlignment = Alignment.BottomCenter,
                                            ) {
                                                Box(
                                                    Modifier
                                                        .width(20.dp)
                                                        .fillMaxHeight()
                                                        .graphicsLayer {
                                                            transformOrigin = TransformOrigin(0.5f, 1f)
                                                            scaleY = animatedFraction.value
                                                        }
                                                        .clip(CircleShape)
                                                        .background(
                                                            when {
                                                                isSelected -> Pine
                                                                point.minutes > 0 -> Pine.copy(alpha = 0.28f)
                                                                else -> Mint
                                                            },
                                                        )
                                                        .then(
                                                            if (point.minutes == 0 && !isSelected) Modifier.border(1.dp, PineLine, CircleShape)
                                                            else Modifier,
                                                        ),
                                                )
                                            }
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                weekdayShort,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSelected) Pine else InkMuted,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (dailyLimitRules.isNotEmpty()) {
                item {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.insights_budgets_title), style = MaterialTheme.typography.titleLarge, color = Ink)
                            dailyLimitRules.forEach { rule ->
                                val usedSec = state.dailyUsageSeconds[rule.id] ?: 0L
                                val usedMin = (usedSec / 60L).toInt()
                                val limitMin = rule.effectiveDailyLimitMinutes
                                val ratio = (usedSec.toFloat() / (limitMin * 60f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                                val reached = usedMin >= limitMin
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(rule.name, style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
                                        Text(
                                            stringResource(R.string.insights_budget_progress, usedMin, limitMin),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                            color = if (reached) Warning else Pine,
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { ratio },
                                        modifier = Modifier.fillMaxWidth().height(6.dp),
                                        color = if (reached) Warning else Pine,
                                        trackColor = PineHairline,
                                        gapSize = 0.dp,
                                        drawStopIndicator = {},
                                    )
                                }
                            }
                            if (!state.hasUsageAccess) {
                                HorizontalDivider(color = PineHairline)
                                Text(stringResource(R.string.android_usage_fallback_hint), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                                SecondaryButton(onClick = onRequestUsageAccess, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.android_usage_allow_cta))
                                }
                            }
                        }
                    }
                }
            } else if (hasOpenLimitRules && !state.hasUsageAccess) {
                item {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.android_usage_open_limit_hint), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                            SecondaryButton(onClick = onRequestUsageAccess, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.android_usage_allow_cta))
                            }
                        }
                    }
                }
            }
            item {
                Text(stringResource(R.string.journal_title), style = MaterialTheme.typography.titleLarge, color = Ink)
            }
            journalItems(
                ui = journalUi,
                hasPro = hasAppAccess,
                largeFont = largeFont,
                dateFormat = dateFormat,
                onExport = { exportLauncher.launch("offzone-journal-${LocalDate.now()}.json") },
                onImport = { journalUi.navigate { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } },
                onUpgrade = if (!hasAppAccess) onOpenPaywall else null,
            )
        }
        }
        SnackbarHost(journalUi.snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
    JournalDialogs(journalUi)
}

@Composable
private fun formatMinutesSummary(minutes: Int): String = if (minutes >= 60) {
    val h = minutes / 60
    val m = minutes % 60
    if (m == 0) stringResource(R.string.stats_hours_short, h)
    else stringResource(R.string.stats_hours_minutes_short, h, m)
} else {
    stringResource(R.string.minutes, minutes)
}

private fun formatCountdown(seconds: Long): String = if (seconds >= 3600L) {
    "%d:%02d:%02d".format(seconds / 3600L, (seconds % 3600L) / 60L, seconds % 60L)
} else {
    "%d:%02d".format(seconds / 60L, seconds % 60L)
}

@Composable
private fun AccessibilitySetupScreen(
    connected: Boolean,
    accessibilityStatus: AccessibilityStatus = AccessibilityStatus.NOT_ENABLED,
    ignoringBatteryOptimizations: Boolean = true,
    onEnable: () -> Unit,
    onOpenBatterySettings: () -> Unit = {},
    onSkip: () -> Unit,
    onCreateScheduleRule: () -> Unit,
) {
    val interrupted = !connected && accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS
    Scaffold(
        containerColor = Butter,
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (connected) {
                    PrimaryButton(onClick = onSkip, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.onboarding_continue))
                    }
                    SecondaryButton(onClick = onCreateScheduleRule, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.setup_create_rule))
                    }
                } else {
                    PrimaryButton(onClick = onEnable, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (interrupted) R.string.a11y_off_open_settings else R.string.enable))
                    }
                    if (interrupted && !ignoringBatteryOptimizations) {
                        SecondaryButton(onClick = onOpenBatterySettings, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.a11y_battery_unrestricted_cta))
                        }
                    }
                    TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.not_now), color = InkMuted)
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            NookCatView(if (connected) NookExpression.READY_FULL else NookExpression.NEEDS_ACTION, Modifier.size(164.dp))
            Text(
                stringResource(
                    when {
                        connected -> R.string.home_ready_when_you_are
                        interrupted -> R.string.a11y_interrupted_title
                        else -> R.string.home_setup_needed
                    },
                ),
                style = MaterialTheme.typography.headlineLarge,
                color = Ink,
                textAlign = TextAlign.Center,
            )
            if (!connected) {
                Text(
                    stringResource(if (interrupted) R.string.a11y_interrupted_body else R.string.a11y_setup_path_hint),
                    style = MaterialTheme.typography.bodyLarge,
                    color = InkMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    state: FocusState,
    notifications: Boolean,
    homeClock: Long,
    error: Int?,
    onBack: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenJournal: () -> Unit,
    onOpenFeedback: () -> Unit,
    onToggleNotifications: (Boolean) -> Unit,
    onToggleMonitor: () -> Unit,
    onCheckArrival: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onEnableAccessibility: () -> Unit,
    onRequestUsageAccess: () -> Unit,
    canRestore: Boolean,
    onRestore: () -> Unit,
) {
    val hasPlaceRule = state.enabledRules.any { it.kind == RuleKind.SCHEDULE && !it.anywhere } ||
        (state.ruleEnabled && state.appliedRule?.anywhere != true)
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.m_back)) }
        Text(stringResource(R.string.audit_settings), style = MaterialTheme.typography.headlineLarge)
        Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.m_notifications), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = notifications,
                        colors = SwitchDefaults.colors(uncheckedThumbColor = InkMuted, uncheckedTrackColor = WarmIvory, uncheckedBorderColor = PineLine),
                        onCheckedChange = onToggleNotifications,
                    )
                }
                if (!state.connected) {
                    HorizontalDivider(color = PineHairline)
                    val interrupted = state.accessibilityStatus == AccessibilityStatus.INTERRUPTED_BY_OS
                    Text(
                        stringResource(if (interrupted) R.string.a11y_interrupted_title else R.string.home_setup_needed),
                        style = MaterialTheme.typography.titleMedium,
                        color = Warning,
                    )
                    Text(
                        stringResource(if (interrupted) R.string.a11y_interrupted_body else R.string.a11y_setup_path_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkMuted,
                    )
                    PrimaryButton(onClick = onEnableAccessibility, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (interrupted) R.string.a11y_off_open_settings else R.string.enable))
                    }
                }
                if (!state.ignoringBatteryOptimizations) {
                    HorizontalDivider(color = PineHairline)
                    Text(
                        stringResource(R.string.a11y_battery_unrestricted_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkMuted,
                    )
                    SecondaryButton(onClick = onOpenAppSettings, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.a11y_battery_unrestricted_cta))
                    }
                }
                if (!state.hasUsageAccess && state.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT || it.kind == RuleKind.DAILY_LIMIT }) {
                    HorizontalDivider(color = PineHairline)
                    Text(
                        stringResource(R.string.android_usage_open_limit_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkMuted,
                    )
                    SecondaryButton(onClick = onRequestUsageAccess, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.android_usage_allow_cta))
                    }
                }
                if (hasPlaceRule) {
                    HorizontalDivider(color = PineHairline)
                    SecondaryButton(
                        onClick = onToggleMonitor,
                        enabled = !state.deepLockActive && (state.monitoringPlace || (state.session == null && !state.checkingPlace)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(if (state.monitoringPlace) R.string.engine_monitor_stop else R.string.engine_monitor_start))
                    }
                    if (state.deepLockActive) {
                        Text(
                            stringResource(R.string.settings_place_locked_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = Pine,
                        )
                    }
                    if (state.session == null) {
                        if (!state.monitoringPlace) {
                            TextButton(onClick = onCheckArrival, enabled = !state.checkingPlace, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.m_check_arrival))
                            }
                        }
                        if (state.checkingPlace) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = PineHairline)
                        state.message?.takeUnless {
                            it == R.string.engine_rule_ready ||
                                it == R.string.engine_reconnected ||
                                it == R.string.engine_started ||
                                it == R.string.engine_paused ||
                                it == R.string.access_restored
                        }?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                        state.observedAt?.takeIf { homeClock - it in 0..30_000 }?.let {
                            state.distanceMeters?.let { distance ->
                                Text(stringResource(R.string.m_distance, distance.toInt(), state.accuracyMeters?.toInt() ?: 0))
                            }
                        }
                    }
                }
            }
        }
        Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                SettingsLinkRow(R.string.m_account, onOpenAccount)
                HorizontalDivider(color = PineHairline, modifier = Modifier.padding(horizontal = 8.dp))
                SettingsLinkRow(R.string.m_journal, onOpenJournal)
                HorizontalDivider(color = PineHairline, modifier = Modifier.padding(horizontal = 8.dp))
                SettingsLinkRow(R.string.feedback_open, onOpenFeedback)
                HorizontalDivider(color = PineHairline, modifier = Modifier.padding(horizontal = 8.dp))
                SettingsLinkRow(R.string.m_settings, onOpenAppSettings)
            }
        }
        if (ProAccessGate.canRestoreActiveSession(canRestore)) {
            PrimaryButton(onClick = onRestore, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.restore))
            }
        }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SettingsLinkRow(labelRes: Int, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
    ) {
        Text(
            stringResource(labelRes),
            style = MaterialTheme.typography.titleMedium,
            color = Ink,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FocusStatCell(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            value,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = Pine,
        )
        Text(label, style = MaterialTheme.typography.bodySmall, color = InkMuted)
    }
}

@Composable
private fun CooldownReleaseDialog(
    onKeepFocusing: () -> Unit,
    onRestoreNow: () -> Unit,
) {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    var remaining by remember { mutableIntStateOf(FocusLockMode.COOLDOWN_SECONDS) }
    LaunchedEffect(Unit) {
        while (remaining > 0) {
            delay(1_000)
            remaining = (remaining - 1).coerceAtLeast(0)
        }
    }
    val pulseState: State<Float>? = if (motion && started && remaining > 0) {
        val infinite = rememberInfiniteTransition(label = "cooldownBreath")
        infinite.animateFloat(
            initialValue = 0.94f,
            targetValue = 1.07f,
            animationSpec = infiniteRepeatable(tween(3600), RepeatMode.Reverse),
            label = "pulse",
        )
    } else null
    AlertDialog(
        onDismissRequest = onKeepFocusing,
        containerColor = Butter,
        titleContentColor = Ink,
        textContentColor = Ink,
        title = { Text(stringResource(R.string.cooldown_title), style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.cooldown_body), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                Box(
                    modifier = Modifier
                        .size(144.dp)
                        .graphicsLayer {
                            val s = if (remaining > 0) (pulseState?.value ?: 1f) else 1f
                            scaleX = s
                            scaleY = s
                        }
                        .background(AccentSoft, CircleShape)
                        .border(1.5.dp, Pine.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    NookCatView(NookExpression.REFLECTION, Modifier.size(96.dp), ambient = false)
                }
                Text(
                    "%d:%02d".format(remaining / 60, remaining % 60),
                    style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                    color = Pine,
                )
            }
        },
        confirmButton = {
            PrimaryButton(onClick = onKeepFocusing, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.cooldown_keep_focusing))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onRestoreNow,
                enabled = remaining == 0,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    if (remaining > 0) stringResource(R.string.cooldown_wait_button, remaining)
                    else stringResource(R.string.cooldown_restore_now),
                    color = if (remaining > 0) InkMuted.copy(alpha = 0.45f) else Warning,
                )
            }
        },
    )
}

/**
 * Opens the accessibility list with Offzone's entry highlighted. The per-service details page
 * needs the system-only OPEN_ACCESSIBILITY_DETAILS_SETTINGS permission, so the list is the closest we can get.
 */
private fun ComponentActivity.openAccessibilitySettings(): Boolean {
    val service = ComponentName(this, FocusAccessibilityService::class.java).flattenToString()
    val highlighted = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(":settings:fragment_args_key", service)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", service) })
    val fallback = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return listOf(highlighted, fallback)
        .any { runCatching { startActivity(it) }.isSuccess }
}
