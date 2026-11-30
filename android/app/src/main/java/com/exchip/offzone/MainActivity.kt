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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.TextStyle

@OptIn(ExperimentalLayoutApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var account: AccountStore
    private var foreground by mutableStateOf(false)
    private var debugProVersion by mutableIntStateOf(0)
    private var intentVersion by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FocusController.initialize(this)
        account = (application as OffzoneApplication).accountStore
        EngineNotifications.refreshChannels(this)
        if (BuildConfig.DEBUG && intent?.hasExtra(ProAccessGate.EXTRA_DEBUG_PRO) == true) {
            ProAccessGate.debugProOverride = intent.getBooleanExtra(ProAccessGate.EXTRA_DEBUG_PRO, false)
        }
        ProPreview.reminderTest(this, intent)
        // The UI is always light, so keep dark system-bar icons even in system dark mode.
        val lightBars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = lightBars, navigationBarStyle = lightBars)
        setContent {
            OffzoneTheme { App() }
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
        FocusController.tick()
        EngineNotifications.refreshChannels(this)
        if (::account.isInitialized) account.refresh()
        if (BuildConfig.DEBUG) debugProVersion++
    }

    override fun onStart() { super.onStart(); foreground = true }
    override fun onStop() { foreground = false; super.onStop() }

    @Composable
    private fun App() {
        val state by FocusController.state.collectAsState()
        val rules by FocusController.ruleStore.rules.collectAsState()
        val storageError by FocusController.ruleStore.error.collectAsState()
        val identity by account.state.collectAsState()
        val notifications by FocusController.notificationsEnabled.collectAsState()
        val stats by FocusController.stats.collectAsState()
        val deepLockHealthy = FocusController.isActiveDeepLock() && !storageError
        var cooldownRestorePresented by remember { mutableStateOf(false) }
        val hasProAccess = remember(identity, debugProVersion) { account.hasProAccessEffective }
        val starterRemainingDays = remember(identity, debugProVersion, foreground) { account.starterRemainingDays }
        val starterAccessActive = !hasProAccess && starterRemainingDays > 0
        val hasAppAccess = hasProAccess || starterAccessActive
        val previewPaywall = remember(intentVersion) { ProPreview.variant(intent) }
        var onboardingCompleted by rememberSaveable { mutableStateOf(OnboardingProfile.completed(this)) }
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
        )
        LaunchedEffect(activeRoute) {
            if (route != activeRoute) route = activeRoute
        }
        var homeClock by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(activeRoute, state.session != null, foreground) {
            while ((activeRoute in setOf(HardPaywallFlow.ROUTE_HOME, HardPaywallFlow.ROUTE_SETTINGS) || state.session != null) && foreground) {
                if (state.session != null) FocusController.tick()
                homeClock = SystemClock.elapsedRealtime()
                delay(1_000)
            }
        }
        var hadActiveSession by remember { mutableStateOf(state.session != null) }
        LaunchedEffect(state.session != null, state.message, activeRoute, foreground) {
            val isActive = state.session != null
            if (hadActiveSession && !isActive && state.message == R.string.session_finished &&
                activeRoute == HardPaywallFlow.ROUTE_HOME && foreground
            ) {
                delay(900)
                InAppReviewPrompt.recordPositiveMomentAndRequestIfEligible(this@MainActivity)
            }
            hadActiveSession = isActive
        }
        var editing by rememberSaveable { mutableStateOf<String?>(null) }
        var accountReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var accountInitialManage by rememberSaveable { mutableStateOf(false) }
        var feedbackReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var journalReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var paywallReturnRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_PAYWALL) }
        // D-50: the purchase button sends a signed-out user to the account screen; these bring them back to the same plan.
        var paywallResumePlan by rememberSaveable { mutableStateOf<String?>(null) }
        var paywallResumeRemind by rememberSaveable { mutableStateOf(false) }
        var disclosure by rememberSaveable { mutableStateOf(false) }
        var error by remember { mutableStateOf<Int?>(null) }

        fun requestRestoreSession() {
            if (deepLockHealthy) return
            if (state.session?.lockMode == FocusLockMode.COOLDOWN && state.connected && !storageError) {
                cooldownRestorePresented = true
            } else {
                FocusController.stop()
                error = null
            }
        }
        val scope = rememberCoroutineScope()
        var pendingLocationAction by rememberSaveable { mutableIntStateOf(-1) }
        var pendingLocationRoute by rememberSaveable { mutableStateOf(HardPaywallFlow.ROUTE_HOME) }
        var locationDisclosure by rememberSaveable { mutableStateOf(false) }
        var pendingGeneration by rememberSaveable { mutableLongStateOf(-1L) }
        var pendingMonitorNotification by rememberSaveable { mutableStateOf(false) }

        fun openPaywall(returnTo: String = HardPaywallFlow.ROUTE_PAYWALL) {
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
            if (destination == HardPaywallFlow.ROUTE_EDIT) editing = null
            route = destination
        }

        fun dispatchPlace(action: Int) {
            error = null
            when (action) {
                1 -> {
                    if (!ProAccessGate.canStartFocus(hasAppAccess)) openPaywall()
                    else FocusController.startPlaceFocus(this)
                }
                2 -> { FocusController.setNotificationsEnabled(true); FocusController.startPlaceMonitoring(this) }
                else -> FocusController.checkArrival(this)
            }
        }

        fun cancelPlaceRequest() {
            locationDisclosure = false
            pendingLocationAction = -1; pendingGeneration = -1L; pendingMonitorNotification = false
        }

        fun placeRequestValid() = pendingLocationAction in 0..2 && pendingGeneration == FocusController.generation &&
            activeRoute == pendingLocationRoute && activeRoute in setOf(HardPaywallFlow.ROUTE_HOME, HardPaywallFlow.ROUTE_SETTINGS)

        fun completePlaceRequest() {
            val action = pendingLocationAction
            val valid = placeRequestValid()
            cancelPlaceRequest()
            if (valid) dispatchPlace(action)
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
            if (pendingLocationAction == 2 && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                pendingMonitorNotification = true; notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (PlaceMonitor.permissionReady(this)) completePlaceRequest()
            else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }

        fun requestPlace(action: Int) {
            error = null
            if (action == 1 && !ProAccessGate.canStartFocus(hasAppAccess)) {
                openPaywall()
                return
            }
            // A time-only rule never reads location: no disclosure, no permission prompt.
            if (action == 1 && state.appliedRule?.anywhere == true) { dispatchPlace(1); return }
            pendingLocationAction = action; pendingGeneration = FocusController.generation
            pendingLocationRoute = activeRoute
            // Reconfirm every continuous-location start, even when Android permission was granted before.
            if (action == 1 || action == 2) locationDisclosure = true
            else continuePlaceRequest()
        }

        LaunchedEffect(identity.verified, activeRoute) {
            if (activeRoute == HardPaywallFlow.ROUTE_ACCOUNT && accountReturnRoute == HardPaywallFlow.ROUTE_PAYWALL && paywallResumePlan != null && identity.verified) {
                route = HardPaywallFlow.ROUTE_PAYWALL
            }
        }
        LaunchedEffect(hasProAccess, activeRoute) {
            if (!hasProAccess) return@LaunchedEffect
            if (activeRoute == HardPaywallFlow.ROUTE_WELCOME ||
                (activeRoute == HardPaywallFlow.ROUTE_ACCOUNT && accountReturnRoute in setOf(HardPaywallFlow.ROUTE_WELCOME, HardPaywallFlow.ROUTE_PAYWALL))
            ) {
                enterAfterPro()
            }
        }
        val paywallBackTarget: String? = when {
            activeRoute != HardPaywallFlow.ROUTE_PAYWALL || previewPaywall != null -> null
            starterAccessActive -> paywallReturnRoute.takeIf { it != HardPaywallFlow.ROUTE_PAYWALL } ?: HardPaywallFlow.ROUTE_HOME
            !hasProAccess &&
                paywallReturnRoute == HardPaywallFlow.ROUTE_WELCOME &&
                state.session == null &&
                HardPaywallFlow.needsFirstRule(onboardingCompleted, rules.isNotEmpty(), storageError) -> HardPaywallFlow.ROUTE_WELCOME
            else -> null
        }
        val interceptBack = when (activeRoute) {
            HardPaywallFlow.ROUTE_HOME, HardPaywallFlow.ROUTE_WELCOME -> false
            HardPaywallFlow.ROUTE_PAYWALL -> paywallBackTarget != null
            else -> true
        }
        BackHandler(interceptBack) {
            route = when (activeRoute) {
                HardPaywallFlow.ROUTE_PAYWALL -> paywallBackTarget ?: HardPaywallFlow.ROUTE_WELCOME
                HardPaywallFlow.ROUTE_EDIT -> {
                    if (HardPaywallFlow.needsFirstRule(onboardingCompleted, rules.isNotEmpty(), storageError)) {
                        OnboardingProfile.complete(this)
                        onboardingCompleted = true
                    }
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
                )
                HardPaywallFlow.ROUTE_FEEDBACK -> feedbackReturnRoute
                HardPaywallFlow.ROUTE_JOURNAL -> journalReturnRoute
                else -> HardPaywallFlow.ROUTE_HOME
            }
        }

        Surface(Modifier.fillMaxSize()) {
            when (activeRoute) {
                HardPaywallFlow.ROUTE_WELCOME -> OnboardingScreen(
                    onGetStarted = {
                        FunnelAnalytics.log(this, "welcome_started")
                        if (hasAppAccess) enterAfterPro()
                        else openPaywall(returnTo = HardPaywallFlow.ROUTE_WELCOME)
                    },
                    onSignIn = { openAccount(returnTo = HardPaywallFlow.ROUTE_WELCOME, manageDirectly = true) },
                )
                HardPaywallFlow.ROUTE_EDIT -> RuleEditorScreen(
                    rule = rules.firstOrNull { it.id == editing },
                    defaultStart = OnboardingProfile.startMinutes(this),
                    onBack = {
                        if (HardPaywallFlow.needsFirstRule(onboardingCompleted, rules.isNotEmpty(), storageError)) {
                            OnboardingProfile.complete(this)
                            onboardingCompleted = true
                        }
                        route = HardPaywallFlow.ROUTE_HOME
                    },
                    onSaved = { saved ->
                        error = null
                        FunnelAnalytics.log(this, "rule_saved")
                        val firstTime = !onboardingCompleted
                        if (firstTime) {
                            OnboardingProfile.complete(this)
                            onboardingCompleted = true
                        }
                        editing = saved.id
                        route = HardPaywallFlow.afterRuleSavedRoute(firstTime, state.connected)
                    },
                    defaultEnd = OnboardingProfile.endMinutes(this),
                )
                HardPaywallFlow.ROUTE_SETUP -> AccessibilitySetupScreen(
                    connected = state.connected,
                    onEnable = { disclosure = true },
                    onSkip = { route = HardPaywallFlow.ROUTE_HOME },
                    onConnected = { route = HardPaywallFlow.ROUTE_HOME },
                )
                HardPaywallFlow.ROUTE_PAYWALL -> ProPaywallScreen(
                    store = account,
                    hasProAccess = hasProAccess,
                    hasActiveSession = state.session != null,
                    remainingMillis = state.remaining,
                    onRestoreSession = { FocusController.stop(); error = null },
                    onDone = {
                        if (hasProAccess && rules.isNotEmpty() && state.appliedRule == null) {
                            FocusController.autoArmSavedRule()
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
                )
                HardPaywallFlow.ROUTE_ACCOUNT -> AccountScreen(
                    store = account,
                    hasProAccess = hasProAccess,
                    hasActiveSession = state.session != null && (!hasAppAccess || !deepLockHealthy),
                    onRestoreSession = {
                        if (!hasAppAccess) {
                            FocusController.stop()
                            error = null
                        } else {
                            requestRestoreSession()
                        }
                    },
                    onBack = {
                        route = HardPaywallFlow.accountBackRoute(
                            returnRoute = accountReturnRoute,
                            hasProAccess = hasProAccess,
                            hasActiveSession = state.session != null,
                            onboardingCompleted = onboardingCompleted,
                            hasRules = rules.isNotEmpty(),
                            storageError = storageError,
                            starterAccessActive = starterAccessActive,
                        )
                    },
                    onJournal = if (hasAppAccess) ({ journalReturnRoute = HardPaywallFlow.ROUTE_ACCOUNT; route = HardPaywallFlow.ROUTE_JOURNAL }) else null,
                    starterRemainingDays = starterRemainingDays,
                    onUpgrade = if (!hasProAccess) ({ openPaywall(returnTo = HardPaywallFlow.ROUTE_ACCOUNT) }) else null,
                    onFeedback = { openFeedback(HardPaywallFlow.ROUTE_ACCOUNT) },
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
                        if (state.monitoringPlace) FocusController.stopPlaceMonitoring()
                        else requestPlace(2)
                    },
                    onCheckArrival = { requestPlace(0) },
                    onOpenAppSettings = {
                        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())) }
                    },
                    canRestore = state.session != null && !deepLockHealthy,
                    onRestore = { requestRestoreSession() },
                )
                HardPaywallFlow.ROUTE_QUICK -> QuickFocus(
                    hasProAccess = hasAppAccess,
                    deepLockHealthy = deepLockHealthy,
                    onBack = { route = HardPaywallFlow.ROUTE_HOME },
                    onEnable = { disclosure = true },
                    onRequirePro = { openPaywall() },
                    onRequestRestore = { requestRestoreSession() },
                )
                else -> {
                    var deleting by remember { mutableStateOf<FocusRule?>(null) }
                    val locale = LocalConfiguration.current.locales[0]
                    val active = state.appliedRule
                    val focused = state.session != null
                    val suggestedRuleId = if (!focused && state.connected && !storageError && !state.ruleEnabled) {
                        rules.firstOrNull()?.id
                    } else null
                    LazyColumn(
                        Modifier.fillMaxSize().safeDrawingPadding(),
                        contentPadding = PaddingValues(24.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        item {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.home_your_space), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                                IconButton(onClick = { route = HardPaywallFlow.ROUTE_SETTINGS }) {
                                    Icon(
                                        Icons.Filled.Notifications,
                                        contentDescription = stringResource(R.string.audit_settings),
                                        tint = if (notifications) Pine else InkMuted,
                                    )
                                }
                                IconButton(onClick = { openAccount(returnTo = HardPaywallFlow.ROUTE_HOME) }) {
                                    Icon(
                                        Icons.Filled.AccountCircle,
                                        contentDescription = stringResource(R.string.m_account),
                                        tint = Ink,
                                    )
                                }
                                IconButton(onClick = { editing = null; route = HardPaywallFlow.ROUTE_EDIT }, enabled = !storageError) {
                                    Icon(
                                        Icons.Filled.Add,
                                        contentDescription = stringResource(R.string.home_new_rule),
                                        tint = if (storageError) InkMuted.copy(alpha = 0.38f) else Pine,
                                    )
                                }
                            }
                        }
                        item {
                            val needsAction = storageError || !state.connected
                            val scheduled = remember(homeClock, state.ruleEnabled, active) { state.ruleEnabled && active != null && !RulePolicy.scheduleActive(active) }
                            val canStart = hasAppAccess && active != null && !focused && state.connected && state.ruleEnabled && !scheduled && !state.checkingPlace
                            val cardColor = when {
                                focused -> Pine
                                needsAction -> SoftButter
                                state.message == R.string.access_restored -> Mint
                                else -> WarmIvory
                            }
                            val foreground = if (focused) Butter else Ink
                            val title = when {
                                focused -> R.string.home_in_focus
                                storageError -> R.string.home_check_rules
                                state.message == R.string.engine_paused -> R.string.home_paused
                                state.message == R.string.access_restored -> R.string.home_access_restored
                                !state.connected -> R.string.home_setup_needed
                                rules.isEmpty() -> R.string.home_create_first_rule
                                !state.ruleEnabled -> R.string.home_ready_when_you_are
                                scheduled -> R.string.home_scheduled
                                else -> R.string.home_ready
                            }
                            val sessionLabel = when {
                                focused && state.quickSession -> stringResource(R.string.m_quick)
                                else -> active?.name
                            }
                            Surface(color = cardColor, contentColor = foreground, shape = RoundedCornerShape(24.dp)) {
                                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                    if (focused) {
                                        val session = state.session!!
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Surface(
                                                color = Butter.copy(alpha = 0.18f),
                                                contentColor = Butter,
                                                shape = CircleShape,
                                            ) {
                                                Text(
                                                    lockModeTitle(session.lockMode),
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                                )
                                            }
                                            Text(
                                                stringResource(R.string.focus_targets_paused, session.packages.size),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Butter.copy(alpha = 0.84f),
                                            )
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            sessionLabel?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                                            Text(stringResource(title), style = MaterialTheme.typography.headlineMedium)
                                            if (focused) {
                                                val seconds = (state.remaining + 999) / 1000
                                                Text(
                                                    "%d:%02d".format(seconds / 60, seconds % 60),
                                                    style = MaterialTheme.typography.headlineLarge.copy(
                                                        fontSize = 42.sp,
                                                        fontFeatureSettings = "tnum",
                                                    ),
                                                )
                                            } else if (scheduled) {
                                                RulePolicy.nextStart(active!!)?.let { next ->
                                                    val time = timeLabel(this@MainActivity, next.hour * 60 + next.minute)
                                                    Text(
                                                        if (next.toLocalDate() == LocalDate.now(next.zone)) stringResource(R.string.home_starts_at, time)
                                                        else stringResource(R.string.home_starts_on, dayLabel(next.dayOfWeek, TextStyle.FULL, locale), time),
                                                    )
                                                }
                                            }
                                        }
                                        if (LocalConfiguration.current.fontScale < 1.5f) {
                                            NookCatView(
                                                expression = if (focused) NookExpression.FOCUSED_FULL else if (needsAction) NookExpression.NEEDS_ACTION else NookExpression.READY_FULL,
                                                modifier = Modifier.size(width = 100.dp, height = 114.dp),
                                            )
                                        }
                                    }
                                    if (focused) {
                                        val session = state.session!!
                                        LinearProgressIndicator(
                                            progress = { session.progress(homeClock) },
                                            modifier = Modifier.fillMaxWidth().height(5.dp),
                                            color = Butter,
                                            trackColor = Butter.copy(alpha = 0.24f),
                                            gapSize = 0.dp,
                                            drawStopIndicator = {},
                                        )
                                    }
                                    when {
                                        focused && deepLockHealthy -> Text(
                                            stringResource(R.string.lock_active_footer),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Butter.copy(alpha = 0.88f),
                                        )
                                        focused -> Button(
                                            onClick = { requestRestoreSession() },
                                            colors = ButtonDefaults.buttonColors(containerColor = Butter, contentColor = Ink),
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                                        ) { Text(stringResource(R.string.restore)) }
                                        !state.connected -> PrimaryButton(onClick = { disclosure = true }, modifier = Modifier.fillMaxWidth()) {
                                            Text(stringResource(R.string.enable))
                                        }
                                        storageError -> Unit
                                        rules.isEmpty() -> PrimaryButton(onClick = { editing = null; route = HardPaywallFlow.ROUTE_EDIT }, modifier = Modifier.fillMaxWidth()) {
                                            Text(stringResource(R.string.home_create_rule))
                                        }
                                        !state.ruleEnabled -> rules.firstOrNull()?.let { rule ->
                                            PrimaryButton(
                                                onClick = {
                                                    if (!ProAccessGate.canActivateRule(hasAppAccess)) openPaywall()
                                                    else if (!FocusController.activateRule(rule.id)) error = R.string.save_error
                                                    else FunnelAnalytics.log(this@MainActivity, "rule_activated")
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) { Text(stringResource(R.string.home_activate_rule, rule.name)) }
                                        }
                                        canStart -> PrimaryButton(onClick = { requestPlace(1) }, modifier = Modifier.fillMaxWidth()) {
                                            Text(
                                                stringResource(
                                                    if (active.lockMode == FocusLockMode.DEEP_LOCK) R.string.lock_start_deep_lock
                                                    else R.string.start_focus,
                                                ),
                                            )
                                        }
                                    }
                                    (error ?: state.message)?.takeUnless {
                                        it == R.string.engine_rule_ready ||
                                            it == R.string.engine_reconnected ||
                                            it == R.string.engine_started ||
                                            it == R.string.engine_paused ||
                                            it == R.string.access_restored
                                    }?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                                    if (state.checkingPlace) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = PineHairline)
                                }
                            }
                        }
                        if (stats.completedSessions > 0) item {
                            FocusProgressStrip(stats)
                        }
                        if (StarterAccess.showsExpiryReminderBanner(hasProAccess, starterRemainingDays)) item {
                            Surface(color = SoftButter, shape = RoundedCornerShape(16.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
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
                                    TextButton(onClick = { openPaywall(returnTo = HardPaywallFlow.ROUTE_HOME) }) {
                                        Text(stringResource(R.string.pro_see_plans), color = Pine)
                                    }
                                }
                            }
                        }
                        if (state.session == null) item {
                            SecondaryButton(
                                onClick = {
                                    if (ProAccessGate.canQuickFocus(hasAppAccess)) route = HardPaywallFlow.ROUTE_QUICK
                                    else openPaywall()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.m_quick)) }
                        }
                        item {
                            Text(stringResource(R.string.m_rules), style = MaterialTheme.typography.titleLarge)
                        }
                        if (storageError) item { Text(stringResource(R.string.engine_storage_error)) }
                        items(rules, key = { it.id }) { rule ->
                            val applied = state.appliedRule
                            val unapplied = applied?.id == rule.id && applied != rule
                            val isAppliedAndCurrent = applied?.id == rule.id && !unapplied
                            val ruleLocked = FocusController.isRuleLocked(rule.id)
                            val showApplyOrPause = !ruleLocked && (isAppliedAndCurrent || rule.id != suggestedRuleId)
                            Card(
                                Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = WarmIvory),
                                shape = RoundedCornerShape(24.dp),
                                border = BorderStroke(1.dp, PineHairline),
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(rule.name, style = MaterialTheme.typography.titleLarge)
                                    Text("${scheduleLabel(rule)} · ${lockModeTitle(rule.lockMode)}", style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        if (rule.anywhere) stringResource(R.string.editor_time_only_place) else rule.placeLabel.ifBlank { stringResource(R.string.audit_saved_place) },
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(stringResource(R.string.apps_selected, rule.packages.size))
                                    if (unapplied) Text(stringResource(R.string.m_unapplied))
                                    if (ruleLocked) {
                                        Text(
                                            stringResource(R.string.lock_mode_active_edit_blocked),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Pine,
                                        )
                                    } else {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TextButton(onClick = { editing = rule.id; route = HardPaywallFlow.ROUTE_EDIT }) { Text(stringResource(R.string.m_edit)) }
                                            if (showApplyOrPause) {
                                                OutlinedButton(onClick = {
                                                    if (isAppliedAndCurrent) {
                                                        if (focused && state.session?.lockMode == FocusLockMode.COOLDOWN) {
                                                            requestRestoreSession()
                                                        } else {
                                                            FocusController.pauseRule()
                                                        }
                                                    } else if (!ProAccessGate.canActivateRule(hasAppAccess)) {
                                                        openPaywall()
                                                    } else if (!FocusController.activateRule(rule.id)) {
                                                        error = R.string.save_error
                                                    } else {
                                                        FunnelAnalytics.log(this@MainActivity, "rule_activated")
                                                    }
                                                }) {
                                                    Text(stringResource(if (isAppliedAndCurrent) R.string.m_pause else R.string.m_apply))
                                                }
                                            }
                                            TextButton(onClick = { deleting = rule }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                                Text(stringResource(R.string.m_delete))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            SecondaryButton(
                                onClick = { openFeedback(HardPaywallFlow.ROUTE_HOME) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.feedback_open)) }
                        }
                    }
                    deleting?.let { rule ->
                        AlertDialog(
                            onDismissRequest = { deleting = null },
                            title = { Text(stringResource(R.string.m_delete)) },
                            text = { Text(stringResource(R.string.m_delete_note, rule.name)) },
                            confirmButton = {
                                TextButton(onClick = { if (!FocusController.ruleStore.delete(rule.id)) error = R.string.save_error; deleting = null }) {
                                    Text(stringResource(R.string.m_delete))
                                }
                            },
                            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.not_now)) } },
                        )
                    }
                }
            }
        }
        if (cooldownRestorePresented && state.session != null) {
            CooldownReleaseDialog(
                onKeepFocusing = { cooldownRestorePresented = false },
                onRestoreNow = {
                    cooldownRestorePresented = false
                    FocusController.stop()
                    error = null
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
                        val saved = withContext(Dispatchers.IO) { AppSelection.preferences(this@MainActivity).edit().putBoolean("disclosure", true).commit() }
                        disclosure = false
                        if (!saved) error = R.string.save_error else if (!openAccessibilitySettings()) error = R.string.setup_error
                    }
                }) { Text(stringResource(R.string.agree)) }
            },
            dismissButton = { TextButton(onClick = { disclosure = false }) { Text(stringResource(R.string.not_now)) } },
        )
    }
}

@Composable
private fun AccessibilitySetupScreen(
    connected: Boolean,
    onEnable: () -> Unit,
    onSkip: () -> Unit,
    onConnected: () -> Unit,
) {
    LaunchedEffect(connected) {
        if (connected) onConnected()
    }
    Scaffold(
        containerColor = Butter,
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrimaryButton(onClick = onEnable, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.enable))
                }
                TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.not_now), color = InkMuted)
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
            NookCatView(NookExpression.NEEDS_ACTION, Modifier.size(164.dp))
            Text(
                stringResource(R.string.home_setup_needed),
                style = MaterialTheme.typography.headlineLarge,
                color = Ink,
                textAlign = TextAlign.Center,
            )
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
    canRestore: Boolean,
    onRestore: () -> Unit,
) {
    val hasPlaceRule = state.ruleEnabled && state.appliedRule?.anywhere != true
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.m_back)) }
        Text(stringResource(R.string.audit_settings), style = MaterialTheme.typography.headlineLarge)
        Surface(color = WarmIvory, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, PineHairline)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.m_notifications), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = notifications,
                        colors = SwitchDefaults.colors(uncheckedThumbColor = InkMuted, uncheckedTrackColor = WarmIvory, uncheckedBorderColor = PineLine),
                        onCheckedChange = onToggleNotifications,
                    )
                }
                if (hasPlaceRule) {
                    HorizontalDivider(color = PineHairline)
                    SecondaryButton(
                        onClick = onToggleMonitor,
                        enabled = state.monitoringPlace || (state.session == null && !state.checkingPlace),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(if (state.monitoringPlace) R.string.engine_monitor_stop else R.string.engine_monitor_start))
                    }
                    if (state.session == null) {
                        if (!state.monitoringPlace) {
                            TextButton(onClick = onCheckArrival, enabled = !state.checkingPlace) {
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
        Surface(color = WarmIvory, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, PineHairline)) {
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
private fun FocusProgressStrip(stats: FocusStatsSnapshot) {
    val todayText = if (stats.todayMinutes >= 60) {
        val h = stats.todayMinutes / 60
        val m = stats.todayMinutes % 60
        if (m == 0) stringResource(R.string.stats_hours_short, h)
        else stringResource(R.string.stats_hours_minutes_short, h, m)
    } else {
        stringResource(R.string.minutes, stats.todayMinutes)
    }
    val compact = LocalConfiguration.current.fontScale < 1.35f
    Surface(
        color = WarmIvory,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, PineHairline),
    ) {
        if (compact) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FocusStatCell(todayText, stringResource(R.string.stats_today_label), Modifier.weight(1f))
                FocusStatCell(stringResource(R.string.stats_streak_days, stats.streakDays), stringResource(R.string.stats_streak_label), Modifier.weight(1f))
                FocusStatCell(stats.completedSessions.toString(), stringResource(R.string.stats_sessions_label), Modifier.weight(1f))
            }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FocusStatCell(todayText, stringResource(R.string.stats_today_label), Modifier.fillMaxWidth())
                FocusStatCell(stringResource(R.string.stats_streak_days, stats.streakDays), stringResource(R.string.stats_streak_label), Modifier.fillMaxWidth())
                FocusStatCell(stats.completedSessions.toString(), stringResource(R.string.stats_sessions_label), Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun FocusStatCell(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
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
    var remaining by remember { mutableIntStateOf(FocusLockMode.COOLDOWN_SECONDS) }
    LaunchedEffect(Unit) {
        while (remaining > 0) {
            delay(1_000)
            remaining = (remaining - 1).coerceAtLeast(0)
        }
    }
    val infinite = rememberInfiniteTransition(label = "cooldownBreath")
    val pulse by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(tween(3600), RepeatMode.Reverse),
        label = "pulse",
    )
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
                        .scale(if (remaining > 0) pulse else 1f)
                        .background(Mint, CircleShape)
                        .border(2.dp, Pine.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    NookCatView(NookExpression.READY_FULL, Modifier.size(96.dp))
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickFocus(
    hasProAccess: Boolean,
    deepLockHealthy: Boolean,
    onBack: () -> Unit,
    onEnable: () -> Unit,
    onRequirePro: () -> Unit,
    onRequestRestore: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val state by FocusController.state.collectAsState()
    var selected by remember { mutableStateOf(AppSelection.selected(context)) }
    var picker by remember { mutableStateOf(false) }
    var minutes by rememberSaveable { mutableIntStateOf(25) }
    var lockModeWire by rememberSaveable { mutableStateOf(FocusController.quickLockMode(context).wire) }
    val lockMode = FocusLockMode.fromWire(lockModeWire)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.m_back)) }
        Text(stringResource(R.string.m_quick), style = MaterialTheme.typography.headlineLarge)
        if (!state.connected) PrimaryButton(onClick = onEnable, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.enable)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FocusSession.durations.forEach { value ->
                OffzoneChip(minutes == value, onClick = { minutes = value }) { Text(stringResource(R.string.minutes, value)) }
            }
        }
        SecondaryButton(onClick = { picker = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.choose_apps)); Text(" · ${selected.size}")
        }
        LockModeSelector(
            selected = lockMode,
            onSelect = {
                lockModeWire = it.wire
                FocusController.setQuickLockMode(context, it)
            },
            isQuickFocus = true,
        )
        PrimaryButton(
            onClick = {
                if (!ProAccessGate.canQuickFocus(hasProAccess)) {
                    onRequirePro()
                    return@PrimaryButton
                }
                busy = true; val generation = FocusController.generation
                scope.launch {
                    try {
                        val eligible = withContext(Dispatchers.IO) { AppSelection.load(context).map { it.packageName }.toSet() }
                        selected = selected.intersect(eligible)
                        if (selected.isEmpty()) error = R.string.select_hint
                        else if (!FocusController.start(selected, minutes, generation, lockMode)) error = R.string.service_stopped
                        else {
                            FunnelAnalytics.log(context, "quick_focus_started")
                            onBack()
                        }
                    } catch (_: Exception) { error = R.string.load_error } finally { busy = false }
                }
            },
            enabled = state.connected && selected.isNotEmpty() && state.session == null && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(
                    if (lockMode == FocusLockMode.DEEP_LOCK) R.string.lock_start_deep_lock
                    else R.string.start_focus,
                ),
            )
        }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (ProAccessGate.canRestoreActiveSession(state.session != null && !deepLockHealthy)) {
            TextButton(onClick = onRequestRestore) { Text(stringResource(R.string.restore)) }
        }
    }
    if (picker) AppPicker(selected, onClose = { picker = false }) { values ->
        scope.launch {
            val saved = withContext(Dispatchers.IO) { AppSelection.preferences(context).edit().putStringSet("selected", values).commit() }
            if (saved) { selected = values; picker = false } else error = R.string.save_error
        }
    }
}

/**
 * Opens the accessibility list with Offzone's entry highlighted. The per-service details page
 * needs the system-only OPEN_ACCESSIBILITY_DETAILS_SETTINGS permission, so the list is the closest we can get.
 */
private fun ComponentActivity.openAccessibilitySettings(): Boolean {
    val service = ComponentName(this, FocusAccessibilityService::class.java).flattenToString()
    val highlighted = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        .putExtra(":settings:fragment_args_key", service)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", service) })
    return listOf(highlighted, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        .any { runCatching { startActivity(it) }.isSuccess }
}
