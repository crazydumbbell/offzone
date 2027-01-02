package com.exchip.offzone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

// D-49 motion language. Entrances decelerate, state changes use the standard curve, taps spring.
private val Decelerate = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val Standard = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

private enum class Step { INVITE, REMIND, HOW, PLANS, DONE }

@Composable
fun ProPaywallScreen(
    store: AccountStore,
    hasProAccess: Boolean,
    hasActiveSession: Boolean,
    remainingMillis: Long,
    onRestoreSession: () -> Unit,
    onDone: () -> Unit,
    onOpenAccount: (resumePlanId: String?, remind: Boolean, manageDirectly: Boolean) -> Unit,
    onBack: (() -> Unit)? = null,
    resumePlanId: String? = null,
    resumeRemind: Boolean = false,
    preview: String? = null,
    isStarterExpired: Boolean = false,
    focusStats: FocusStatsSnapshot = FocusStatsSnapshot(),
    onContinueFreeBasics: (() -> Unit)? = null,
) {
    val account by store.state.collectAsState()
    val context = LocalContext.current
    val sample = remember(preview) { ProPreview.plans(preview) }
    val plans = remember(account.packages, sample) { ProPlans.ordered(sample ?: account.packages.map(ProPlans::of)) }
    val effectivePro = preview == null && hasProAccess
    val showRestore = HardPaywallFlow.showRestoreOverPaywall(hasProAccess = effectivePro, hasActiveSession = hasActiveSession)
    // True once the first offerings request has finished, so a failed or empty answer shows the hard-paywall fallback.
    var loadedOnce by remember { mutableStateOf(false) }
    // D-50: prices are public, so the funnel reads them signed out too. Sign-in is asked for only when the purchase button is tapped.
    LaunchedEffect(Unit) { if (preview == null) FunnelAnalytics.log(context, "paywall_opened") }
    LaunchedEffect(store.offersEnabled) { if (preview == null && store.offersEnabled) { store.loadOfferings().join(); loadedOnce = true } }
    LaunchedEffect(Unit) { delay(6000); loadedOnce = true } // never spin forever
    LaunchedEffect(effectivePro, plans.isEmpty()) {
        if (effectivePro && plans.isEmpty()) onDone()
    }
    when {
        plans.isNotEmpty() && (sample != null || store.offersEnabled) ->
            ProFunnel(
                store = store,
                account = account,
                plans = plans,
                hasProAccess = effectivePro,
                showRestore = showRestore,
                remainingMillis = remainingMillis,
                onRestoreSession = onRestoreSession,
                signedIn = preview != "signedout" && (preview != null || account.verified),
                preview = preview != null,
                showPreviewBanner = preview != null && preview != "expired",
                isStarterExpired = (isStarterExpired && !effectivePro) || preview == "expired",
                focusStats = focusStats,
                onContinueFreeBasics = onContinueFreeBasics,
                resumePlanId = resumePlanId,
                resumeRemind = resumeRemind,
                onDone = onDone,
                onBack = onBack,
                onOpenAccount = onOpenAccount,
            )
        store.offersEnabled && !loadedOnce && !effectivePro ->
            ProLoading(
                busy = account.busy,
                showsSignIn = AccountIdentity.shouldShowSignInAction(account.uid),
                showRestore = showRestore,
                remainingMillis = remainingMillis,
                onRestoreSession = onRestoreSession,
                onRestore = {
                    if (account.verified) store.restorePurchases()
                    else onOpenAccount("", false, true)
                },
                onSignIn = { onOpenAccount("", false, true) },
                onOpenAccount = { onOpenAccount(null, false, account.uid != null) },
                onContinueFreeBasics = onContinueFreeBasics,
            )
        else ->
            PaywallUnavailable(
                store = store,
                account = account,
                showRestore = showRestore,
                remainingMillis = remainingMillis,
                isStarterExpired = isStarterExpired && preview == null && !effectivePro,
                focusStats = focusStats,
                onContinueFreeBasics = onContinueFreeBasics,
                onRestoreSession = onRestoreSession,
                onBack = onBack,
                onOpenAccount = onOpenAccount,
            )
    }
}

@Composable
private fun ExpiredStarterSummaryCard(
    focusStats: FocusStatsSnapshot,
    onContinueFreeBasics: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = WarmIvory,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.5.dp, PineHairline),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.starter_expired_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
            val summaryText = if (focusStats.completedSessions > 0 || focusStats.totalMinutes > 0) {
                val duration = if (focusStats.totalMinutes >= 60) {
                    val h = focusStats.totalMinutes / 60
                    val m = focusStats.totalMinutes % 60
                    if (m == 0) stringResource(R.string.stats_hours_short, h)
                    else stringResource(R.string.stats_hours_minutes_short, h, m)
                } else {
                    stringResource(R.string.minutes, focusStats.totalMinutes)
                }
                stringResource(R.string.starter_expired_summary, duration, focusStats.completedSessions)
            } else {
                stringResource(R.string.starter_expired_empty_summary)
            }
            Text(summaryText, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
            if (onContinueFreeBasics != null) {
                TextButton(
                    onClick = onContinueFreeBasics,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.free_basics_continue), color = Pine)
                }
            }
        }
    }
}

@Composable
private fun PaywallSignedInNoProBanner(
    account: AccountState,
    onContinueFreeBasics: (() -> Unit)?,
) {
    val outcome = account.lastAuthOutcome ?: return
    if (outcome.kind != AuthOutcomeKind.SIGNED_IN_NO_PRO) return
    Surface(
        color = WarmIvory,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, PineLine),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.account_signed_in_no_pro, outcome.email.ifBlank { account.email }),
                style = MaterialTheme.typography.bodyMedium,
                color = Ink,
            )
            if (onContinueFreeBasics != null) {
                TextButton(
                    onClick = onContinueFreeBasics,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.free_basics_continue), color = Pine)
                }
            }
        }
    }
}

@Composable
private fun ActiveSessionRestoreCard(remainingMillis: Long, onRestore: () -> Unit) {
    val seconds = (remainingMillis + 999) / 1000
    Surface(
        color = FocusSanctuary,
        contentColor = OnFocusSanctuary,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.home_in_focus), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text(
                    "%d:%02d".format(seconds / 60, seconds % 60),
                    style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                )
            }
            Button(
                onClick = onRestore,
                colors = ButtonDefaults.buttonColors(containerColor = OnFocusSanctuary, contentColor = FocusSanctuary),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text(stringResource(R.string.restore)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaywallLinksRow(onOpenAccount: () -> Unit) {
    val context = LocalContext.current
    val linkStyle = MaterialTheme.typography.bodySmall
    val linkPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.Center,
    ) {
        if (AccountStore.https(BuildConfig.TERMS_URL)) {
            TextButton(
                onClick = { context.openExternalUrl(BuildConfig.TERMS_URL) },
                contentPadding = linkPadding,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.account_terms), style = linkStyle, color = InkMuted, maxLines = 1, softWrap = false) }
        }
        if (AccountStore.https(BuildConfig.PRIVACY_URL)) {
            TextButton(
                onClick = { context.openExternalUrl(BuildConfig.PRIVACY_URL) },
                contentPadding = linkPadding,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.account_privacy), style = linkStyle, color = InkMuted, maxLines = 1, softWrap = false) }
        }
        TextButton(
            onClick = onOpenAccount,
            contentPadding = linkPadding,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.m_account), style = linkStyle, color = InkMuted, maxLines = 1, softWrap = false) }
    }
}

@Composable
private fun PaywallSecondaryActions(
    busy: Boolean,
    showsSignIn: Boolean = true,
    onRestore: () -> Unit,
    onSignIn: () -> Unit,
    onOpenAccount: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(
            onClick = onRestore,
            enabled = !busy,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.account_restore), style = MaterialTheme.typography.bodyMedium, color = Pine) }
        if (showsSignIn) {
            TextButton(
                onClick = onSignIn,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.onboarding_sign_in), style = MaterialTheme.typography.bodyMedium, color = Ink) }
        }
        PaywallLinksRow(onOpenAccount)
    }
}

@Composable
private fun ProFunnel(
    store: AccountStore,
    account: AccountState,
    plans: List<ProPlan>,
    hasProAccess: Boolean,
    showRestore: Boolean,
    remainingMillis: Long,
    onRestoreSession: () -> Unit,
    signedIn: Boolean,
    preview: Boolean,
    showPreviewBanner: Boolean = preview,
    isStarterExpired: Boolean,
    focusStats: FocusStatsSnapshot,
    onContinueFreeBasics: (() -> Unit)?,
    resumePlanId: String?,
    resumeRemind: Boolean,
    onDone: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenAccount: (String?, Boolean, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val activity = remember(context) { context.findActivity() }
    val default = ProPlans.defaultPlan(plans)!!
    val steps = remember(default.trialDays, isStarterExpired) {
        if (!isStarterExpired && default.trialDays != null) listOf(Step.INVITE, Step.REMIND, Step.HOW, Step.PLANS)
        else listOf(Step.PLANS)
    }
    // Coming back from the sign-in screen that the purchase button opened (D-50): land on the plans step with the same choices.
    val resumed = plans.any { it.id == resumePlanId }
    var index by rememberSaveable { mutableIntStateOf(if (resumed) steps.lastIndex else 0) }
    var remind by rememberSaveable { mutableStateOf(resumed && resumeRemind) }
    var selectedId by rememberSaveable { mutableStateOf(if (resumed) resumePlanId!! else default.id) }
    var purchasing by rememberSaveable { mutableStateOf(false) }
    var previewDone by remember { mutableStateOf(false) }
    val selected = plans.firstOrNull { it.id == selectedId } ?: default
    val done = previewDone || hasProAccess || (!preview && account.pro)
    val step = if (done) Step.DONE else steps[index.coerceIn(0, steps.lastIndex)]
    fun go(to: Int) {
        haptic.segmentTick()
        index = to.coerceIn(0, steps.lastIndex)
    }
    fun restorePurchases() {
        haptic.segmentTick()
        if (signedIn) store.restorePurchases()
        else onOpenAccount(selected.id, remind, true)
    }
    BackHandler(index > 0 && !done) { go(index - 1) }
    LaunchedEffect(account.busy) { if (!account.busy && !account.pro) purchasing = false }
    LaunchedEffect(done) {
        // Remind 24 h before the trial end the store confirmed; fall back to the advertised trial length when it is not known (preview).
        if (done && purchasing && remind) selected.trialDays?.let { days ->
            val end = account.proExpiresAt
            if (end != null) TrialReminder.scheduleAt(context, end - 86_400_000L) else TrialReminder.schedule(context, days)
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        remind = granted; go(index + 1)
    }
    val goal = remember { OnboardingProfile.goal(context) }
    val motion = LocalMotion.current
    val slideInPx = with(density) { 24.dp.roundToPx() }
    val slideOutPx = with(density) { 16.dp.roundToPx() }

    Column(Modifier.fillMaxSize().background(Butter).safeDrawingPadding()) {
        if (showRestore) {
            ActiveSessionRestoreCard(remainingMillis = remainingMillis, onRestore = onRestoreSession)
        }
        val showBack = (index > 0 || onBack != null) && step != Step.DONE
        if (showBack || (steps.size > 1 && step != Step.DONE)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = if (showBack) 52.dp else 36.dp)) {
                if (showBack) {
                    TextButton(
                        onClick = { if (index > 0) go(index - 1) else onBack?.invoke() },
                        modifier = Modifier.align(Alignment.CenterStart).heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.m_back)) }
                }
                if (steps.size > 1 && step != Step.DONE) {
                    StepDots(steps.size, index, Modifier.align(Alignment.Center))
                }
            }
        }
        if (showPreviewBanner) Text(stringResource(R.string.pro_preview_note), style = MaterialTheme.typography.bodyMedium, color = InkMuted,
            modifier = Modifier.padding(horizontal = 24.dp))
        AnimatedContent(
            targetState = step, modifier = Modifier.weight(1f), label = "pro-step",
            transitionSpec = {
                val shift = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                if (motion) {
                    (fadeIn(OffzoneMotion.routeFadeSpring) + slideInHorizontally(OffzoneMotion.routePushSpring) { slideInPx * shift }) togetherWith
                        (fadeOut(tween(140, easing = Standard)) + slideOutHorizontally(OffzoneMotion.routePushSpring) { -slideOutPx * shift })
                } else {
                    fadeIn(tween(OffzoneMotion.REDUCED_FADE_MS)) togetherWith fadeOut(tween(OffzoneMotion.REDUCED_FADE_MS))
                }
            },
        ) { current ->
            when (current) {
                Step.INVITE -> {
                    val showTrialHeadline = !isStarterExpired && default.trialDays != null
                    val trial = default.trialDays
                    StepScaffold(
                        center = true,
                        bottomPadding = 8.dp,
                        bottom = {
                            PrimaryButton(onClick = { go(index + 1) }, modifier = Modifier.fillMaxWidth().reveal(rememberReveal(420))) {
                                Text(stringResource(if (showTrialHeadline) R.string.pro_start_trial else R.string.pro_see_plans))
                            }
                            PaywallSecondaryActions(
                                busy = account.busy,
                                showsSignIn = AccountIdentity.shouldShowSignInAction(account.uid),
                                onRestore = ::restorePurchases,
                                onSignIn = { onOpenAccount("", remind, true) },
                                onOpenAccount = { onOpenAccount(null, false, account.uid != null) },
                            )
                        },
                    ) {
                        if (isStarterExpired) {
                            ExpiredStarterSummaryCard(focusStats, onContinueFreeBasics)
                        }
                        PaywallSignedInNoProBanner(account, onContinueFreeBasics)
                        InviteHero(compact = !showTrialHeadline || showRestore || isStarterExpired)
                        Text(
                            if (showTrialHeadline) {
                                val days = checkNotNull(trial)
                                stringResource(R.string.pro_try_title, pluralStringResource(R.plurals.pro_days, days, days))
                            } else {
                                stringResource(goalHeadline(goal))
                            },
                            style = headline(), modifier = Modifier.reveal(rememberReveal(240)),
                        )
                        if (!showTrialHeadline) BenefitList(Modifier.reveal(rememberReveal(320)))
                        account.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        account.notice?.let { Text(it) }
                    }
                }
                Step.REMIND -> StepScaffold(
                    center = true,
                    bottom = {
                        PrimaryButton(onClick = {
                            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else { remind = true; go(index + 1) }
                        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.pro_remind_cta)) }
                        TextButton(onClick = { remind = false; go(index + 1) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pro_skip))
                        }
                    },
                ) {
                    RemindHero()
                    Text(stringResource(R.string.pro_remind_title), style = headline(), modifier = Modifier.reveal(rememberReveal(300)))
                    Text(stringResource(R.string.pro_remind_body), style = MaterialTheme.typography.bodyLarge, color = InkMuted, modifier = Modifier.reveal(rememberReveal(370)))
                }
                Step.HOW -> StepScaffold(
                    bottom = {
                        PrimaryButton(onClick = { go(index + 1) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.pro_continue)) }
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.pro_how_title), style = headline(), modifier = Modifier.weight(1f).reveal(rememberReveal(0)))
                        NookCatView(
                            expression = NookExpression.READY,
                            modifier = Modifier.size(88.dp).reveal(rememberReveal(120)),
                            ambient = false,
                        )
                    }
                    TrialTimeline(ProPlans.timelineDays(default.trialDays ?: 1), remind)
                }
                Step.PLANS -> PlansStep(
                    plans = plans,
                    selected = selected,
                    onSelect = {
                        haptic.segmentTick()
                        selectedId = it.id
                    },
                    account = account,
                    signedIn = signedIn,
                    compactHeader = showRestore || isStarterExpired,
                    isStarterExpired = isStarterExpired,
                    focusStats = focusStats,
                    onContinueFreeBasics = onContinueFreeBasics,
                    onPurchase = {
                        when {
                            !signedIn -> onOpenAccount(selected.id, remind, true)
                            preview -> { purchasing = true; previewDone = true }
                            else -> selected.pkg?.let { pkg -> activity?.let { purchasing = true; store.purchase(it, pkg) } }
                        }
                    },
                    onRestore = ::restorePurchases,
                    onSignIn = { onOpenAccount(selected.id, remind, true) },
                    onOpenAccount = { onOpenAccount(null, false, account.uid != null) },
                )
                Step.DONE -> StepScaffold(
                    center = true,
                    bottom = {
                        PrimaryButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.pro_continue)) }
                    },
                ) {
                    Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                        val enter = rememberReveal(0, 500)
                        Box(Modifier.size(204.dp).graphicsLayer { alpha = enter.value }.background(AccentSoft, CircleShape))
                        NookCatView(
                            expression = NookExpression.FINISHED,
                            modifier = Modifier.size(164.dp).graphicsLayer {
                                val s = 0.92f + 0.08f * enter.value; scaleX = s; scaleY = s; alpha = enter.value
                            },
                            ambient = false,
                        )
                        ConfettiBurst(trigger = 1, Modifier.fillMaxSize(), originX = 0.5f, originY = 0.5f)
                    }
                    Text(stringResource(R.string.pro_done_title), style = headline(), modifier = Modifier.reveal(rememberReveal(300)))
                    Text(stringResource(if (purchasing && selected.trialDays != null) R.string.pro_done_trial else R.string.pro_done_body),
                        style = MaterialTheme.typography.bodyLarge, color = InkMuted, modifier = Modifier.reveal(rememberReveal(370)))
                }
            }
        }
    }
}

@Composable
private fun StepScaffold(
    bottom: @Composable ColumnScope.() -> Unit,
    center: Boolean = false,
    spacing: Dp = 16.dp,
    bottomPadding: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val viewport = maxHeight
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                Column(
                    Modifier.heightIn(min = viewport),
                    verticalArrangement = Arrangement.spacedBy(spacing, if (center) Alignment.CenterVertically else Alignment.Top),
                    content = content,
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = bottomPadding), verticalArrangement = Arrangement.spacedBy(6.dp), content = bottom)
    }
}

@Composable
private fun StepDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.pro_step_of, current + 1, count)
    val motion = LocalMotion.current
    val pineColor = Pine
    val lineColor = PineLine
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val scaleXState = animateFloatAsState(
                targetValue = if (i == current) 2.2f else 1f,
                animationSpec = if (motion) OffzoneMotion.selectionSnapSpring else tween(0),
                label = "dot-scale",
            )
            val color = if (i == current) pineColor else lineColor
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer { scaleX = scaleXState.value }
                    .background(color, CircleShape),
            )
        }
    }
}

/** Fade-up entrance that starts after [delayMs]. Resting state straight away when animations are off. */
@Composable
private fun rememberReveal(delayMs: Int, durationMs: Int = 360): Animatable<Float, AnimationVector1D> {
    val motion = LocalMotion.current
    val progress = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { if (motion) { delay(delayMs.toLong()); progress.animateTo(1f, tween(durationMs, easing = Decelerate)) } }
    return progress
}

private fun Modifier.reveal(progress: Animatable<Float, AnimationVector1D>, rise: Dp = 16.dp) = graphicsLayer {
    alpha = progress.value; translationY = (1f - progress.value) * rise.toPx()
}

@Composable
private fun BenefitList(modifier: Modifier = Modifier, compact: Boolean = false) {
    Column(
        modifier
            .fillMaxWidth()
            .background(WarmIvory, RoundedCornerShape(20.dp))
            .border(1.dp, PineHairline, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 10.dp),
    ) {
        listOf(R.string.pro_benefit_plan, R.string.pro_benefit_journal, R.string.pro_benefit_review).forEachIndexed { index, label ->
            if (index > 0) HorizontalDivider(color = PineHairline, modifier = Modifier.padding(vertical = if (compact) 3.dp else 6.dp))
            Row(
                Modifier.fillMaxWidth().heightIn(min = if (compact) 28.dp else 48.dp).padding(vertical = if (compact) 1.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("✓", color = Pine, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 8.dp))
                Text(
                    stringResource(label),
                    style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 16.sp) else MaterialTheme.typography.bodyMedium,
                    color = Ink,
                )
            }
        }
    }
}

/** Balanced, phrase-aware wrapping so a Korean headline breaks between words instead of inside one. */
@Composable
private fun headline() = MaterialTheme.typography.headlineMedium.copy(lineBreak = LineBreak.Heading)

private fun goalHeadline(goal: String) = when (goal) {
    "rest" -> R.string.pro_headline_rest; "presence" -> R.string.pro_headline_presence
    "personal" -> R.string.pro_headline_personal; else -> R.string.pro_headline_work
}

private class TileSpec(@param:DrawableRes val res: Int, val dx: Int, val dy: Int, val rotation: Float, val size: Int, val phase: Float)

private val inviteTiles = listOf(
    TileSpec(R.drawable.pro_tile_1, -94, -56, -10f, 64, 0f), TileSpec(R.drawable.pro_tile_2, 94, -72, 8f, 58, .25f),
    TileSpec(R.drawable.pro_tile_3, -88, 52, 6f, 60, .5f), TileSpec(R.drawable.pro_tile_4, 96, 62, -7f, 66, .75f),
)

/** The "make room" motion: app tiles slide out from behind Nook and leave the middle free. */
@Composable
private fun InviteHero(compact: Boolean = false) {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    val room = rememberReveal(0, 600)
    val nook = rememberReveal(100, 500)
    val float: State<Float>? = if (motion && started) rememberInfiniteTransition(label = "nook").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(3200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "float") else null
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val k = (maxWidth.value / 280f).coerceIn(0.75f, 1.05f) * if (compact) 0.78f else 1f
        Box(Modifier.fillMaxWidth().height((260 * k).dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size((204 * k).dp).graphicsLayer { val s = 0.6f + 0.4f * room.value; scaleX = s; scaleY = s; alpha = room.value }.background(AccentSoft, CircleShape))
            inviteTiles.forEachIndexed { i, tile -> FloatingTile(tile, 120 + 80 * i, k, started) }
            NookCatView(
                expression = NookExpression.WELCOME_FULL,
                modifier = Modifier.size((156 * k).dp).graphicsLayer {
                    val s = 0.92f + 0.08f * nook.value; scaleX = s; scaleY = s; alpha = nook.value
                    translationY = (float?.value ?: 0f) * 4.dp.toPx()
                },
                ambient = false,
            )
        }
    }
}

@Composable
private fun FloatingTile(tile: TileSpec, delayMs: Int, k: Float, started: Boolean) {
    val enter = rememberReveal(delayMs, 700)
    val drift: State<Float>? = if (LocalMotion.current && started) rememberInfiniteTransition(label = "tile").animateFloat(
        0f, 1f, infiniteRepeatable(tween(4400, easing = LinearEasing)), label = "drift") else null
    Image(painterResource(tile.res), null, Modifier.size((tile.size * k).dp).graphicsLayer {
        val p = enter.value
        translationX = (tile.dx * k).dp.toPx() * p
        translationY = (tile.dy * k).dp.toPx() * p + sin(((drift?.value ?: 0f) + tile.phase) * 2f * PI.toFloat()) * 3.dp.toPx() * p
        rotationZ = tile.rotation * p
        val s = 0.55f + 0.45f * p; scaleX = s; scaleY = s; alpha = p
    })
}

/** A mock notification drops in over Nook holding a clock, which wiggles and gets a badge. */
@Composable
private fun RemindHero() {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    val drop = remember { Animatable(if (motion) 0f else 1f) }
    val pop = remember { Animatable(if (motion) 0f else 1f) }
    val wiggle = remember { Animatable(0f) }
    LaunchedEffect(motion, started) {
        if (!motion) {
            drop.snapTo(1f); pop.snapTo(1f); wiggle.snapTo(0f)
            return@LaunchedEffect
        }
        if (!started) {
            wiggle.snapTo(0f)
            return@LaunchedEffect
        }
        launch { delay(200); drop.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 300f)) }
        launch { delay(800); pop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 420f)) }
        delay(1200)
        while (true) { wiggle.animateTo(1f, tween(700, easing = LinearEasing)); wiggle.snapTo(0f); delay(2700) }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth().graphicsLayer {
                translationY = -72.dp.toPx() * (1f - drop.value); alpha = drop.value.coerceIn(0f, 1f)
            },
            shape = RoundedCornerShape(20.dp), color = WarmIvory, shadowElevation = 6.dp, border = BorderStroke(1.dp, PineHairline),
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(painterResource(R.drawable.offzone_icon), null, Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.pro_banner_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.pro_banner_body), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                }
            }
        }
        Box {
            NookCatView(
                expression = NookExpression.READY,
                modifier = Modifier.size(164.dp).graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    val t = wiggle.value; rotationZ = sin(t * 6f * PI.toFloat()) * 4f * (1f - t)
                },
                ambient = false,
            )
            Box(Modifier.align(Alignment.TopEnd).offset(x = (-4).dp, y = 14.dp).size(30.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                .background(Pine, CircleShape), contentAlignment = Alignment.Center) {
                Text("1", color = OnPine, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Today / reminder / trial end. Progress line fills with settle rhythm and ticks each node. */
@Composable
private fun TrialTimeline(days: List<Int>, remind: Boolean) {
    val motion = LocalMotion.current
    val haptic = LocalHapticFeedback.current
    val fill = remember { Animatable(if (motion) 0f else 1.08f) } // 1.08: the last node lights once the line has arrived
    val card = rememberReveal(0, 360)
    val pineColor = Pine
    val hairlineColor = PineHairline
    LaunchedEffect(motion) {
        if (motion) {
            delay(280)
            fill.animateTo(1.08f, tween(2400, easing = Decelerate))
        } else {
            fill.snapTo(1.08f)
        }
    }
    val icons = listOf(Icons.Filled.Star, Icons.Filled.Notifications, Icons.Filled.DateRange)
    val last = days.lastIndex
    Column(Modifier.fillMaxWidth().reveal(card, 24.dp).background(WarmIvory, RoundedCornerShape(24.dp))
        .border(1.dp, PineHairline, RoundedCornerShape(24.dp)).padding(horizontal = 20.dp, vertical = 20.dp)) {
        days.forEachIndexed { i, day ->
            val litAt = i.toFloat() / last
            val reached by remember(litAt) { derivedStateOf { fill.value >= litAt } }
            LaunchedEffect(reached) {
                if (motion && reached && i > 0) haptic.segmentTick()
            }
            val row = rememberReveal(200 + 90 * i)
            val icon: ImageVector = if (i == 0) icons[0] else if (i == last) icons[2] else icons[1]
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).reveal(row)) {
                Column(Modifier.width(36.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    TimelineNode(icon, fill, litAt)
                    if (i < last) Box(Modifier.width(4.dp).weight(1f).padding(vertical = 4.dp).drawBehind {
                        val span = 1f / last
                        val part = ((fill.value - litAt) / span).coerceIn(0f, 1f)
                        drawRoundRect(hairlineColor, cornerRadius = CornerRadius(2.dp.toPx()))
                        drawRoundRect(pineColor, size = Size(size.width, size.height * part), cornerRadius = CornerRadius(2.dp.toPx()))
                    })
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.padding(bottom = if (i < last) 22.dp else 0.dp).graphicsLayer {
                    alpha = 0.55f + 0.45f * ((fill.value - litAt) / 0.08f).coerceIn(0f, 1f)
                }) {
                    val heading = when {
                        i == 0 -> stringResource(R.string.pro_how_today)
                        day == 1 -> stringResource(R.string.pro_tomorrow)
                        else -> pluralStringResource(R.plurals.pro_in_days, day, day)
                    }
                    Text(heading, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(when {
                        i == 0 -> R.string.pro_how_today_body
                        i == last -> R.string.pro_how_end_body
                        remind -> R.string.pro_how_remind_body
                        else -> R.string.pro_how_free_body
                    }), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                }
            }
        }
    }
}

@Composable
private fun TimelineNode(icon: ImageVector, fill: Animatable<Float, AnimationVector1D>, litAt: Float) {
    val pineColor = Pine
    val hairlineColor = PineHairline
    val onPineColor = OnPine
    Box(Modifier.size(36.dp).graphicsLayer {
        val lit = ((fill.value - litAt) / 0.08f).coerceIn(0f, 1f)
        val s = 1f + 0.15f * sin(PI.toFloat() * lit); scaleX = s; scaleY = s
    }.drawBehind {
        val lit = ((fill.value - litAt) / 0.08f).coerceIn(0f, 1f)
        drawCircle(androidx.compose.ui.graphics.lerp(hairlineColor, pineColor, lit))
    }, contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = onPineColor, modifier = Modifier.size(20.dp).graphicsLayer { alpha = ((fill.value - litAt) / 0.08f).coerceIn(0f, 1f) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlansStep(
    plans: List<ProPlan>,
    selected: ProPlan,
    onSelect: (ProPlan) -> Unit,
    account: AccountState,
    signedIn: Boolean,
    compactHeader: Boolean,
    isStarterExpired: Boolean,
    focusStats: FocusStatsSnapshot,
    onContinueFreeBasics: (() -> Unit)?,
    onPurchase: () -> Unit,
    onRestore: () -> Unit,
    onSignIn: () -> Unit,
    onOpenAccount: () -> Unit,
) {
    val config = LocalConfiguration.current
    val locale = config.locales[0]
    val largeFont = config.fontScale >= 1.3f
    val motion = LocalMotion.current
    val yearly = plans.firstOrNull { it.annual }
    val monthly = plans.firstOrNull { !it.annual && !it.lifetime }
    val save = ProPlans.savingsPercent(yearly, monthly)
    var burst by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { if (motion) { delay(700); burst++ } }
    val trial = if (isStarterExpired) null else selected.trialDays
    val zero = remember(selected, locale) { ProPlans.money(0, selected.currency, locale) ?: NumberFormat.getNumberInstance(locale).format(0) }
    val compactPlans = largeFont || isStarterExpired
    StepScaffold(
        spacing = if (compactPlans) 6.dp else 10.dp,
        bottomPadding = if (compactPlans) 6.dp else 10.dp,
        bottom = {
            HorizontalDivider(color = PineHairline, modifier = Modifier.padding(bottom = 4.dp))
            if (trial != null) Text(stringResource(R.string.pro_due_today, zero), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().reveal(rememberReveal(520)))
            if (!signedIn) Text(stringResource(R.string.pro_sign_in_note), style = MaterialTheme.typography.bodySmall, color = InkMuted,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            PrimaryButton(onClick = onPurchase, enabled = !account.busy, modifier = Modifier.fillMaxWidth().reveal(rememberReveal(560))) {
                if (account.busy) CircularProgressIndicator(Modifier.size(24.dp), color = OnPine, strokeWidth = 2.dp)
                else Text(stringResource(when {
                    selected.lifetime -> R.string.pro_buy_lifetime
                    trial != null -> R.string.pro_start_trial
                    else -> R.string.account_subscribe
                }))
            }
            if (isStarterExpired && onContinueFreeBasics != null) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onContinueFreeBasics,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(R.string.free_basics_continue),
                            style = MaterialTheme.typography.bodySmall,
                            color = Pine,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(
                        onClick = onRestore,
                        enabled = !account.busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(R.string.account_restore),
                            style = MaterialTheme.typography.bodySmall,
                            color = InkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    ) {
        if (isStarterExpired) {
            Spacer(Modifier.height(2.dp))
            ExpiredStarterSummaryCard(focusStats, onContinueFreeBasics = null)
        }
        PaywallSignedInNoProBanner(account, onContinueFreeBasics = null)
        if (!largeFont && !compactHeader) {
            val peek = rememberReveal(0, 420)
            Box(Modifier.fillMaxWidth().height(58.dp).graphicsLayer { translationY = (1f - peek.value) * 20.dp.toPx(); alpha = peek.value }, contentAlignment = Alignment.BottomCenter) {
                NookCatView(NookExpression.WELCOME, Modifier.size(56.dp), ambient = false)
            }
        }
        Text(
            stringResource(R.string.pro_plans_title),
            style = if (compactPlans) MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading) else headline(),
            modifier = Modifier.reveal(rememberReveal(120)),
        )
        BenefitList(Modifier.reveal(rememberReveal(160)), compact = compactPlans)
        plans.forEachIndexed { i, plan ->
            val badges = buildList {
                if (plan.lifetime) add(stringResource(R.string.pro_one_time_badge))
                else if (plan.annual && save != null) { add(stringResource(R.string.pro_best_value)); add(stringResource(R.string.pro_save, save)) }
            }
            val planTrial = if (isStarterExpired) null else plan.trialDays
            PlanCard(
                selected = plan.id == selected.id, badges = badges, isPrimaryBadgeSolid = !plan.lifetime, burst = if (plan.annual) burst else 0,
                title = stringResource(when {
                    plan.lifetime -> R.string.pro_lifetime
                    plan.annual -> R.string.pro_yearly
                    else -> R.string.pro_monthly
                }),
                detail = when {
                    plan.lifetime -> plan.price
                    planTrial != null -> stringResource(R.string.pro_free_then, pluralStringResource(R.plurals.pro_days, planTrial, planTrial),
                        stringResource(if (plan.annual) R.string.pro_per_year else R.string.pro_per_month, plan.price))
                    else -> stringResource(if (plan.annual) R.string.pro_per_year else R.string.pro_per_month, plan.price)
                },
                extra = when {
                    plan.lifetime -> stringResource(R.string.pro_lifetime_ratio)
                    plan.annual -> ProPlans.perMonth(plan, locale)?.let { stringResource(R.string.pro_per_month, it) }
                    else -> null
                },
                compact = compactPlans,
                modifier = Modifier.reveal(rememberReveal(240 + 90 * i), 24.dp),
                onClick = { onSelect(plan); if (plan.annual && plan.id != selected.id) burst++ },
            )
        }
        Surface(
            color = Mint,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(R.string.pro_free_basics_row),
                style = MaterialTheme.typography.bodySmall,
                color = InkMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
        account.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        account.notice?.let { Text(it) }
        // D-23: before paying, say where Pro data lives; and that the store, not this screen, confirms eligibility and the final price.
        Text(
            listOf(
                stringResource(if (selected.lifetime) R.string.pro_legal_lifetime else R.string.pro_legal),
                stringResource(R.string.account_play_confirms),
                stringResource(R.string.account_journal_local),
            ).joinToString(" "),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
            color = InkMuted,
        )
        if (!(isStarterExpired && onContinueFreeBasics != null)) {
            PaywallSecondaryActions(
                busy = account.busy,
                showsSignIn = AccountIdentity.shouldShowSignInAction(account.uid),
                onRestore = onRestore,
                onSignIn = onSignIn,
                onOpenAccount = onOpenAccount,
            )
        } else {
            PaywallLinksRow(onOpenAccount)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanCard(
    selected: Boolean, title: String, detail: String, extra: String?, badges: List<String>, burst: Int,
    isPrimaryBadgeSolid: Boolean = true,
    compact: Boolean = false,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val width by animateDpAsState(if (selected) 2.dp else 1.5.dp, tween(220, easing = Standard), label = "card-border")
    val line by animateColorAsState(if (selected) Pine else PineHairline, tween(220, easing = Standard), label = "card-line")
    val fill by animateColorAsState(if (selected) AccentSoft else WarmIvory, tween(220, easing = Standard), label = "card-fill")
    val check by animateFloatAsState(if (selected) 1f else 0f, spring(dampingRatio = 0.5f, stiffness = 500f), label = "card-check")
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 58.dp else 72.dp).clip(shape).background(fill, shape).border(width, line, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    badges.forEachIndexed { i, label ->
                        val solid = i == 0 && isPrimaryBadgeSolid
                        Surface(
                            color = if (solid) Pine else WarmIvory,
                            shape = RoundedCornerShape(12.dp),
                            border = if (solid) null else BorderStroke(1.dp, PineLine),
                        ) {
                            Text(label, color = if (solid) OnPine else AccentInk, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                maxLines = 2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                }
                Text(detail, style = MaterialTheme.typography.bodyMedium)
                extra?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = InkMuted) }
            }
            Box(Modifier.size(24.dp).border(1.5.dp, if (selected) Pine else InkMuted, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.size(14.dp).graphicsLayer { scaleX = check; scaleY = check }.background(Pine, CircleShape))
            }
        }
        if (burst > 0) ConfettiBurst(trigger = burst, Modifier.matchParentSize(), originX = 0.78f)
    }
}

private class Particle(val angle: Float, val speed: Float, val spin: Float, val kind: Int, val wide: Boolean)

/** 24 small pieces burst up and fall for 700 ms. Draws nothing when animations are off. */
@Composable
private fun ConfettiBurst(trigger: Int, modifier: Modifier = Modifier, originX: Float, originY: Float = 0f) {
    val motion = LocalMotion.current
    val started = rememberLifecycleStarted()
    if (!motion || !started) return
    val progress = remember { Animatable(1f) }
    val pieces = remember(trigger) { List(24) { Particle(Random.nextFloat(), Random.nextFloat(), Random.nextFloat(), Random.nextInt(4), Random.nextBoolean()) } }
    LaunchedEffect(trigger) { if (trigger > 0) { progress.snapTo(0f); progress.animateTo(1f, tween(700, easing = LinearEasing)) } }
    val pine = Pine
    val softButter = SoftButter
    val mint = Mint
    val palette = remember(pine, softButter, mint) { listOf(pine, softButter, mint, pine.copy(alpha = 0.6f)) }
    Canvas(modifier) {
        val t = progress.value
        if (t >= 1f) return@Canvas
        val fade = 1f - ((t - 0.7f) / 0.3f).coerceIn(0f, 1f)
        pieces.forEach { p ->
            val radians = (-160f + 140f * p.angle) * (PI.toFloat() / 180f)
            val reach = (90f + 60f * p.speed).dp.toPx() * t
            val x = size.width * originX + cos(radians) * reach
            val y = size.height * originY + sin(radians) * reach + 140.dp.toPx() * t * t
            val w = (if (p.wide) 8f else 5f).dp.toPx()
            val h = (if (p.wide) 4f else 5f).dp.toPx()
            rotate(360f * p.spin * t, Offset(x, y)) {
                drawRoundRect(palette[p.kind].copy(alpha = fade * palette[p.kind].alpha), Offset(x - w / 2, y - h / 2), Size(w, h), CornerRadius(h / 2))
            }
        }
    }
}

@Composable
private fun ProLoading(
    busy: Boolean,
    showsSignIn: Boolean,
    showRestore: Boolean,
    remainingMillis: Long,
    onRestoreSession: () -> Unit,
    onRestore: () -> Unit,
    onSignIn: () -> Unit,
    onOpenAccount: () -> Unit,
    onContinueFreeBasics: (() -> Unit)?,
) {
    Column(Modifier.fillMaxSize().background(Butter).safeDrawingPadding()) {
        if (showRestore) ActiveSessionRestoreCard(remainingMillis = remainingMillis, onRestore = onRestoreSession)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Pine) }
        Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onContinueFreeBasics != null) {
                    TextButton(onClick = onContinueFreeBasics, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.free_basics_continue), color = Pine)
                    }
                }
                PaywallSecondaryActions(
                    busy = busy,
                    showsSignIn = showsSignIn,
                    onRestore = onRestore,
                    onSignIn = onSignIn,
                    onOpenAccount = onOpenAccount,
                )
            }
        }
    }
}

/** Hard-paywall fallback when store offerings are unavailable: stays actionable with Try again + spinner, Restore, Sign in, and Free basics. */
@Composable
private fun PaywallUnavailable(
    store: AccountStore,
    account: AccountState,
    showRestore: Boolean,
    remainingMillis: Long,
    isStarterExpired: Boolean,
    focusStats: FocusStatsSnapshot,
    onContinueFreeBasics: (() -> Unit)?,
    onRestoreSession: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenAccount: (String?, Boolean, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val heading = goalHeadline(OnboardingProfile.goal(context))
    var retrying by remember { mutableStateOf(false) }
    LaunchedEffect(account.loadingOfferings) {
        if (!account.loadingOfferings) retrying = false
    }
    val retryInFlight = retrying && account.loadingOfferings
    fun restorePurchases() {
        if (account.verified) store.restorePurchases()
        else onOpenAccount("", false, true)
    }
    Column(Modifier.fillMaxSize().background(Butter).safeDrawingPadding()) {
        if (showRestore) ActiveSessionRestoreCard(remainingMillis = remainingMillis, onRestore = onRestoreSession)
        if (onBack != null) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 52.dp)) {
                TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.m_back))
                }
            }
        }
        StepScaffold(
            center = true,
            bottomPadding = 8.dp,
            bottom = {
                if (store.offersEnabled) {
                    PrimaryButton(
                        onClick = {
                            retrying = true
                            store.loadOfferings()
                        },
                        enabled = !account.busy && !retryInFlight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (retryInFlight) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = OnPine,
                                    strokeWidth = 2.dp,
                                )
                            }
                            Text(stringResource(R.string.journal_again))
                        }
                    }
                    PaywallSecondaryActions(
                        busy = account.busy,
                        showsSignIn = AccountIdentity.shouldShowSignInAction(account.uid),
                        onRestore = ::restorePurchases,
                        onSignIn = { onOpenAccount("", false, true) },
                        onOpenAccount = { onOpenAccount(null, false, account.uid != null) },
                    )
                } else {
                    PrimaryButton(
                        onClick = ::restorePurchases,
                        enabled = !account.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.account_restore)) }
                    if (AccountIdentity.shouldShowSignInAction(account.uid)) {
                        TextButton(
                            onClick = { onOpenAccount("", false, true) },
                            enabled = !account.busy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.onboarding_sign_in), style = MaterialTheme.typography.bodyMedium, color = Ink) }
                    }
                    PaywallLinksRow { onOpenAccount(null, false, account.uid != null) }
                }
            },
        ) {
            if (isStarterExpired) {
                ExpiredStarterSummaryCard(focusStats, onContinueFreeBasics)
            }
            PaywallSignedInNoProBanner(account, onContinueFreeBasics)
            NookCatView(NookExpression.WELCOME_FULL, Modifier.fillMaxWidth().height(if (showRestore || isStarterExpired) 136.dp else 184.dp))
            Text(
                stringResource(heading),
                style = headline(),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            BenefitList()
            Text(
                stringResource(R.string.account_plans_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = InkMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            (account.error ?: account.offeringsError)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            account.notice?.let { Text(it, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        }
    }
}
