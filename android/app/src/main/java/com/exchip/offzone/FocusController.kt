package com.exchip.offzone

import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean

enum class BlockReason {
    FOCUS_SESSION,
    DAILY_LIMIT,
    OPEN_LIMIT,
    SETTINGS_TAMPER,
}

data class BlockingMatch(
    val packageName: String,
    val lockMode: FocusLockMode,
    val remainingMillis: Long,
    val reason: BlockReason,
    val sourceLabel: String? = null,
    val ruleId: String? = null,
    val openUsed: Int? = null,
    val openLimit: Int? = null,
    val nextResetAtWallMs: Long? = null,
)

data class FocusState(
    val connected: Boolean = false,
    val session: FocusSession? = null,
    val remaining: Long = 0,
    val message: Int? = null,
    val appliedRule: FocusRule? = null,
    val ruleEnabled: Boolean = false,
    val insidePlace: Boolean = false,
    val checkingPlace: Boolean = false,
    val observedAt: Long? = null,
    val distanceMeters: Float? = null,
    val accuracyMeters: Float? = null,
    val placeSession: Boolean = false,
    val monitoringPlace: Boolean = false,
    val timeOnlySession: Boolean = false,
    val quickSession: Boolean = false,
    val enabledRules: List<FocusRule> = emptyList(),
    val activeRuleSessions: Map<String, FocusSession> = emptyMap(),
    val intervalState: IntervalCycleState? = null,
    val dailyUsageSeconds: Map<String, Long> = emptyMap(),
    val hasUsageAccess: Boolean = false,
    val primaryRuleId: String? = null,
    val deepLockActive: Boolean = false,
    val hasDeepLockWithoutAccessibility: Boolean = false,
    val pausedByPlanLimitIds: Set<String> = emptySet(),
    val openCountSnapshots: Map<String, Map<String, OpenCountSnapshot>> = emptyMap(),
    val openCountVersion: Long = 0L,
    val accessibilityStatus: AccessibilityStatus = AccessibilityStatus.NOT_ENABLED,
    val ignoringBatteryOptimizations: Boolean = true,
)

object FocusController {
    private val mutableState = MutableStateFlow(FocusState())
    val state = mutableState.asStateFlow()
    private var context: Context? = null
    lateinit var ruleStore: RuleStore
        private set
    var generation = 0L
        private set
    var onChange: (() -> Unit)? = null
    var onOwnAppForeground: (() -> Unit)? = null
    private var cancelCheck: (() -> Unit)? = null

    private var quickFocusSession: FocusSession? = null
    private var activeRuleWallEnds: MutableMap<String, Long> = mutableMapOf()
    private var activeRuleDayKeys: MutableMap<String, String> = mutableMapOf()
    private var activePlaceRuleId: String? = null
    private var activePlaceSnapshot: PersistedRuleSession? = null
    private var restoredPlaceNeedsReconnect: Boolean = false
    private var pausedByPlanLimitIds: MutableSet<String> = mutableSetOf()
    var fullAccessProvider: (() -> Boolean)? = null
    private var lastPlanAccess: Boolean? = null
    private var suppressedAutoStartOccurrences: MutableMap<String, Long> = mutableMapOf()
    private var suppressedDailyLimitDay: MutableMap<String, String> = mutableMapOf()
    private var suppressedOpenLimitUntil: MutableMap<Pair<String, String>, Long> = mutableMapOf()
    private data class ActiveOpenLimitBlock(val match: BlockingMatch, val blockedUntilElapsedMs: Long)
    private var activeOpenLimitBlocks: MutableMap<String, ActiveOpenLimitBlock> = mutableMapOf()
    private var lastUsagePollElapsed = Long.MIN_VALUE
    private var lastUsageDayKey: String? = null
    private var lastOpenCountReconcileElapsed = Long.MIN_VALUE
    private val locationFailureTracker = LocationFailureTracker(LocationFailureTracker.DEFAULT_THRESHOLD)
    private val ioScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val usageRefreshInFlight = AtomicBoolean(false)
    private val openCountReconcileInFlight = AtomicBoolean(false)

    private val mutableNotifications = MutableStateFlow(false)
    val notificationsEnabled = mutableNotifications.asStateFlow()
    private val mutableStats = MutableStateFlow(FocusStatsSnapshot())
    val stats = mutableStats.asStateFlow()
    private val mutableInsights = MutableStateFlow(FocusInsightsSnapshot())
    val insights = mutableInsights.asStateFlow()

    fun initialize(context: Context) {
        if (this.context != null) return
        val appContext = context.applicationContext
        this.context = appContext
        ruleStore = RuleStore(appContext)
        OpenCountTracker.initialize(appContext)
        mutableNotifications.value = AppSelection.preferences(appContext).getBoolean("zoneNotifications", false)
        refreshStats(appContext)
        RoomHabitatStore.initialize(appContext)
        val usageAccess = UsageLimitTracker.hasUsageAccess(appContext)
        val a11yStatus = AccessibilityHealth.currentStatus(appContext, state.value.connected)
        val ignoringBattery = AccessibilityHealth.isIgnoringBatteryOptimizations(appContext)
        pausedByPlanLimitIds = loadPausedByPlanIds(appContext).toMutableSet()
        runCatching { ruleStore.appliedList() }.onSuccess { enabled ->
            val nowWall = ZonedDateTime.now()
            val nowWallMs = nowWall.toInstant().toEpochMilli()
            enabled.filter { it.kind == RuleKind.OPEN_LIMIT }.forEach { rule ->
                OpenCountTracker.markRuleArmed(appContext, rule.id, nowWallMs, overwrite = false)
            }
            val snapshots = computeOpenCountSnapshots(appContext, enabled, nowWall)
            mutableState.value = projectSessionState(
                state.value.copy(
                    enabledRules = enabled,
                    appliedRule = enabled.firstOrNull(),
                    ruleEnabled = enabled.isNotEmpty(),
                    hasUsageAccess = usageAccess,
                    pausedByPlanLimitIds = pausedByPlanLimitIds.toSet(),
                    openCountSnapshots = snapshots,
                    accessibilityStatus = a11yStatus,
                    ignoringBatteryOptimizations = ignoringBattery,
                ),
                SystemClock.elapsedRealtime(),
            )
            restorePersistedSessions(appContext, SystemClock.elapsedRealtime(), nowWall)
        }.onFailure {
            FocusPersistence.clear(appContext)
            mutableState.value = state.value.copy(
                message = R.string.engine_storage_error,
                hasUsageAccess = usageAccess,
                accessibilityStatus = a11yStatus,
                ignoringBatteryOptimizations = ignoringBattery,
            )
        }
    }

    fun quickLockMode(context: Context): FocusLockMode {
        val raw = AppSelection.preferences(context).getString("quickLockMode", null)
        return if (raw == null) FocusLockMode.FLEXIBLE else FocusLockMode.fromWire(raw)
    }

    fun setQuickLockMode(context: Context, mode: FocusLockMode) {
        AppSelection.preferences(context).edit { putString("quickLockMode", mode.wire) }
    }

    internal fun isHeroLocked(current: FocusState, storageError: Boolean): Boolean {
        if (storageError) return false
        val interval = current.intervalState
        if (interval != null) return interval.isBlocking && interval.lockMode == FocusLockMode.DEEP_LOCK
        if (current.quickSession) return current.session?.lockMode == FocusLockMode.DEEP_LOCK
        if (current.activeRuleSessions.values.any { it.lockMode == FocusLockMode.DEEP_LOCK }) return true
        return current.enabledRules.any { rule ->
            rule.kind == RuleKind.OPEN_LIMIT &&
                rule.lockMode == FocusLockMode.DEEP_LOCK &&
                current.openCountSnapshots[rule.id]?.values?.any { it.locked } == true
        }
    }

    internal fun computePlanDowngrade(enabledRules: List<FocusRule>): Pair<List<FocusRule>, List<FocusRule>> {
        val keep = mutableListOf<FocusRule>()
        val pause = mutableListOf<FocusRule>()
        for (rule in enabledRules) {
            if (ProAccessGate.canActivateRule(false, rule, keep.size, alreadyEnabled = false)) {
                keep.add(rule)
            } else {
                pause.add(rule)
            }
        }
        return keep to pause
    }

    internal fun hasActiveDeepLockRemaining(
        quick: FocusSession?,
        interval: IntervalCycleState?,
        ruleSessions: Map<String, FocusSession>,
        strictEnforcement: Boolean,
        nowElapsed: Long,
    ): Boolean {
        if (!strictEnforcement) return false
        if (quick != null && quick.lockMode == FocusLockMode.DEEP_LOCK && quick.remaining(nowElapsed) > 0L) return true
        if (interval != null && interval.isBlocking && interval.lockMode == FocusLockMode.DEEP_LOCK && interval.remaining(nowElapsed) > 0L) {
            return true
        }
        return ruleSessions.values.any { it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(nowElapsed) > 0L }
    }

    private fun buildPersistedSnapshot(nowElapsed: Long, nowWallMs: Long): PersistedFocusSnapshot {
        val quick = quickFocusSession?.takeIf { it.remaining(nowElapsed) > 0L }?.let { session ->
            val elapsedSinceStart = (nowElapsed - session.startedAt).coerceAtLeast(0L)
            val remaining = session.remaining(nowElapsed)
            val wallStart = nowWallMs - elapsedSinceStart
            val wallEnd = nowWallMs + remaining
            PersistedFocusSession(
                packages = session.packages,
                wallStartMs = wallStart,
                wallEndMs = wallEnd,
                lockMode = session.lockMode,
                remainingMs = remaining,
                elapsedSinceStartMs = elapsedSinceStart,
            )
        }
        val interval = state.value.intervalState?.let { cycle ->
            val elapsedInPhase = (nowElapsed - cycle.phaseStartedAt).coerceAtLeast(0L)
            val remaining = cycle.remaining(nowElapsed)
            val wallStart = nowWallMs - elapsedInPhase
            val wallEnd = nowWallMs + (cycle.phaseEndsAt - nowElapsed)
            PersistedIntervalState(
                cycleId = cycle.cycleId,
                preset = cycle.preset,
                currentRound = cycle.currentRound,
                totalRounds = cycle.totalRounds,
                phase = cycle.phase,
                wallPhaseStartMs = wallStart,
                wallPhaseEndMs = wallEnd,
                packages = cycle.packages,
                lockMode = cycle.lockMode,
                remainingMs = remaining,
                elapsedInPhaseMs = elapsedInPhase,
            )
        }
        val ruleList = state.value.activeRuleSessions.mapNotNull { (ruleId, session) ->
            val remaining = session.remaining(nowElapsed)
            if (remaining <= 0L) return@mapNotNull null
            val elapsedSinceStart = (nowElapsed - session.startedAt).coerceAtLeast(0L)
            val wallStart = nowWallMs - elapsedSinceStart
            val wallEnd = activeRuleWallEnds[ruleId] ?: (nowWallMs + remaining)
            if (wallEnd <= nowWallMs && session.lockMode != FocusLockMode.DEEP_LOCK) return@mapNotNull null
            val dayKey = activeRuleDayKeys[ruleId] ?: FocusStatsStore.dayKey(LocalDate.now())
            val isPlace = ruleId == activePlaceRuleId
            val placeRule = if (isPlace) state.value.enabledRules.firstOrNull { it.id == ruleId } else null
            val lat = when {
                placeRule != null && !placeRule.anywhere -> placeRule.latitude
                isPlace && activePlaceSnapshot?.ruleId == ruleId -> activePlaceSnapshot!!.placeLatitude
                else -> 0.0
            }
            val lon = when {
                placeRule != null && !placeRule.anywhere -> placeRule.longitude
                isPlace && activePlaceSnapshot?.ruleId == ruleId -> activePlaceSnapshot!!.placeLongitude
                else -> 0.0
            }
            val label = when {
                placeRule != null && !placeRule.anywhere -> placeRule.placeLabel
                isPlace && activePlaceSnapshot?.ruleId == ruleId -> activePlaceSnapshot!!.placeLabel
                else -> ""
            }
            PersistedRuleSession(
                ruleId = ruleId,
                packages = session.packages,
                wallStartMs = wallStart,
                wallEndMs = maxOf(wallEnd, nowWallMs + remaining),
                lockMode = session.lockMode,
                dayKey = dayKey,
                isPlace = isPlace,
                remainingMs = remaining,
                elapsedSinceStartMs = elapsedSinceStart,
                placeLatitude = lat,
                placeLongitude = lon,
                placeLabel = label,
            )
        }
        val bootCount = context?.let(FocusPersistence::currentBootCount) ?: -1
        return PersistedFocusSnapshot(
            quick = quick,
            interval = interval,
            ruleSessions = ruleList,
            suppressedAutoStart = suppressedAutoStartOccurrences.toMap(),
            suppressedDailyLimit = suppressedDailyLimitDay.toMap(),
            savedBootCount = bootCount,
            savedElapsedMs = nowElapsed,
            activePlaceRuleId = activePlaceRuleId,
        )
    }

    private fun persistCurrentSessions(nowElapsed: Long = SystemClock.elapsedRealtime(), nowWallMs: Long = System.currentTimeMillis()) {
        val ctx = context ?: return
        FocusPersistence.save(ctx, buildPersistedSnapshot(nowElapsed, nowWallMs))
    }

    private fun restorePersistedSessions(appContext: Context, nowElapsed: Long, wallNow: ZonedDateTime) {
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!storageOk) {
            FocusPersistence.clear(appContext)
            return
        }
        val snapshot = FocusPersistence.load(appContext)
        if (snapshot.isEmpty) return
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        val todayKey = FocusStatsStore.dayKey(wallNow.toLocalDate())
        val protected = AppSelection.protectedPackages(appContext)
        val currentBoot = FocusPersistence.currentBootCount(appContext)
        val sameBoot = snapshot.savedBootCount >= 0 && currentBoot == snapshot.savedBootCount &&
            snapshot.savedElapsedMs >= 0L && nowElapsed >= snapshot.savedElapsedMs

        suppressedAutoStartOccurrences.clear()
        suppressedAutoStartOccurrences.putAll(snapshot.suppressedAutoStart)
        suppressedDailyLimitDay.clear()
        suppressedDailyLimitDay.putAll(snapshot.suppressedDailyLimit.filterValues { it == todayKey })

        val restoredQuick = FocusPersistence.restoreQuickSession(
            persisted = snapshot.quick,
            nowElapsedMs = nowElapsed,
            nowWallMs = nowWallMs,
            savedBootCount = snapshot.savedBootCount,
            currentBootCount = currentBoot,
            savedElapsedMs = snapshot.savedElapsedMs,
        )?.let { session ->
            val safe = session.packages - protected
            if (safe.isEmpty()) null else session.copy(packages = safe)
        }
        val (restoredIntervalRaw, completedRounds) = FocusPersistence.restoreIntervalState(
            persisted = snapshot.interval,
            nowElapsedMs = nowElapsed,
            nowWallMs = nowWallMs,
            savedBootCount = snapshot.savedBootCount,
            currentBootCount = currentBoot,
            savedElapsedMs = snapshot.savedElapsedMs,
        )
        val restoredInterval = restoredIntervalRaw?.let { cycle ->
            val safe = cycle.packages - protected
            if (safe.isEmpty()) null else cycle.copy(packages = safe)
        }
        if (completedRounds.isNotEmpty() && snapshot.interval != null) {
            completedRounds.forEach { round ->
                FocusStatsStore.recordCompletedSession(
                    context = appContext,
                    sessionKey = "interval|${snapshot.interval.cycleId}|r$round",
                    minutes = snapshot.interval.preset.focusMinutes,
                )
                RoomHabitatStore.awardCompletedSession(appContext, "interval|${snapshot.interval.cycleId}|r$round")
            }
            refreshStats(appContext)
        }

        val enabledById = state.value.enabledRules.associateBy { it.id }
        val restoredRuleSessions = mutableMapOf<String, FocusSession>()
        activeRuleWallEnds.clear()
        activeRuleDayKeys.clear()
        var restoredPlaceId: String? = null
        var restoredPlaceSnap: PersistedRuleSession? = null
        var placeDroppedForPermission = false
        for (rs in snapshot.ruleSessions) {
            val rule = enabledById[rs.ruleId] ?: continue
            if (rule.kind == RuleKind.DAILY_LIMIT && rs.dayKey != todayKey) continue
            // Keep Deep Lock active on the same boot via monotonic timer even if wall clock was pushed forward.
            val trustScheduleWall = !(sameBoot && rs.lockMode == FocusLockMode.DEEP_LOCK && rs.remainingMs > 0L)
            if (trustScheduleWall && rule.kind == RuleKind.SCHEDULE && !RulePolicy.scheduleActive(rule, wallNow)) continue
            if (rs.isPlace) {
                val lat = if (!rule.anywhere) rule.latitude else rs.placeLatitude
                val lon = if (!rule.anywhere) rule.longitude else rs.placeLongitude
                val validCoords = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)
                if (shouldDropPersistedPlaceSession(rs.lockMode, PlaceMonitor.permissionReady(appContext), validCoords)) {
                    placeDroppedForPermission = true
                    continue
                }
            }
            val restored = FocusPersistence.restoreRuleSession(
                persisted = rs,
                nowElapsedMs = nowElapsed,
                nowWallMs = nowWallMs,
                savedBootCount = snapshot.savedBootCount,
                currentBootCount = currentBoot,
                savedElapsedMs = snapshot.savedElapsedMs,
            ) ?: continue
            val safe = restored.packages - protected
            if (safe.isEmpty()) continue
            restoredRuleSessions[rs.ruleId] = restored.copy(packages = safe)
            activeRuleWallEnds[rs.ruleId] = rs.wallEndMs
            activeRuleDayKeys[rs.ruleId] = rs.dayKey.ifBlank { todayKey }
            if (rs.isPlace && (restoredPlaceId == null || snapshot.activePlaceRuleId == rs.ruleId)) {
                restoredPlaceId = rs.ruleId
                val lat = if (!rule.anywhere) rule.latitude else rs.placeLatitude
                val lon = if (!rule.anywhere) rule.longitude else rs.placeLongitude
                val label = if (!rule.anywhere) rule.placeLabel else rs.placeLabel
                restoredPlaceSnap = rs.copy(placeLatitude = lat, placeLongitude = lon, placeLabel = label)
            }
        }

        quickFocusSession = restoredQuick
        activePlaceRuleId = restoredPlaceId
        activePlaceSnapshot = restoredPlaceSnap
        val hasPlaceRestored = restoredPlaceId != null
        restoredPlaceNeedsReconnect = hasPlaceRestored
        val nextMessage = when {
            placeDroppedForPermission && state.value.message == null -> R.string.engine_location_needed
            else -> state.value.message
        }
        mutableState.value = projectSessionState(
            state.value.copy(
                quickSession = restoredQuick != null,
                intervalState = restoredInterval,
                activeRuleSessions = restoredRuleSessions,
                timeOnlySession = restoredRuleSessions.keys.any { id ->
                    enabledById[id]?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
                },
                placeSession = hasPlaceRestored,
                monitoringPlace = hasPlaceRestored,
                checkingPlace = hasPlaceRestored,
                insidePlace = hasPlaceRestored,
                message = nextMessage,
            ),
            nowElapsed,
        )
        persistCurrentSessions(nowElapsed, nowWallMs)
        if (hasPlaceRestored) {
            reconnectPlaceMonitor(appContext)
        }
    }

    private fun reconnectPlaceMonitor(appContext: Context) {
        val ruleId = activePlaceRuleId ?: return
        val placeSession = state.value.activeRuleSessions[ruleId]
        if (placeSession == null) {
            restoredPlaceNeedsReconnect = false
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val placeDeepLocked = isPlaceSessionDeepLocked(placeSession, storageOk, nowElapsed)
        val rule = state.value.enabledRules.firstOrNull { it.id == ruleId }
        val lat = when {
            rule != null && !rule.anywhere -> rule.latitude
            activePlaceSnapshot != null -> activePlaceSnapshot!!.placeLatitude
            else -> Double.NaN
        }
        val lon = when {
            rule != null && !rule.anywhere -> rule.longitude
            activePlaceSnapshot != null -> activePlaceSnapshot!!.placeLongitude
            else -> Double.NaN
        }
        val validCoords = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)
        if (!PlaceMonitor.permissionReady(appContext) || !validCoords) {
            restoredPlaceNeedsReconnect = false
            if (placeDeepLocked) {
                // Fail-closed: keep Deep Lock place session running until scheduled end even without location permission.
                mutableState.value = projectSessionState(
                    state.value.copy(
                        placeSession = true,
                        monitoringPlace = false,
                        checkingPlace = false,
                        message = R.string.engine_location_needed,
                    ),
                    nowElapsed,
                )
            } else {
                finishPlaceFocus(R.string.engine_location_needed)
            }
            return
        }
        invalidateChecks()
        val token = generation
        val started = runCatching {
            appContext.startForegroundService(
                Intent(appContext, PlaceMonitor::class.java)
                    .putExtra("generation", token)
                    .putExtra("monitorOnly", true),
            )
        }.isSuccess
        restoredPlaceNeedsReconnect = !started
        mutableState.value = projectSessionState(
            state.value.copy(
                placeSession = true,
                monitoringPlace = started,
                checkingPlace = started,
            ),
            SystemClock.elapsedRealtime(),
        )
    }

    internal fun isPlaceSessionDeepLocked(
        placeSession: FocusSession?,
        storageOk: Boolean,
        nowElapsed: Long,
    ): Boolean = storageOk &&
        placeSession != null &&
        placeSession.lockMode == FocusLockMode.DEEP_LOCK &&
        placeSession.remaining(nowElapsed) > 0L

    internal fun shouldDropPersistedPlaceSession(
        lockMode: FocusLockMode,
        permissionReady: Boolean,
        validCoords: Boolean,
    ): Boolean = (!permissionReady || !validCoords) && lockMode != FocusLockMode.DEEP_LOCK

    internal fun shouldStopPlaceOnLocationLoss(
        state: FocusState,
        activePlaceRuleId: String?,
        storageError: Boolean,
        nowElapsed: Long,
        missingPermission: Boolean,
    ): Boolean {
        if (!state.placeSession && !state.monitoringPlace) return false
        val staleFix = !state.checkingPlace && state.observedAt?.let { nowElapsed - it in 0..45_000 } != true
        if (!missingPermission && !(state.monitoringPlace && staleFix)) return false
        val placeSession = activePlaceRuleId?.let { state.activeRuleSessions[it] }
        return !isPlaceSessionDeepLocked(placeSession, !storageError, nowElapsed)
    }

    fun isActiveDeepLock(): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!storageOk) return false
        val now = SystemClock.elapsedRealtime()
        if (quickFocusSession?.let { it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(now) > 0L } == true) {
            return true
        }
        if (current.intervalState?.let { it.isBlocking && it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(now) > 0L } == true) {
            return true
        }
        if (current.activeRuleSessions.values.any { it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(now) > 0L }) {
            return true
        }
        val wallNow = ZonedDateTime.now()
        return current.enabledRules.any { isOpenLimitRuleDeepLocked(it, current.enabledRules, wallNow, now) }
    }

    fun isRuleLocked(id: String): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!storageOk) return false
        val now = SystemClock.elapsedRealtime()
        val ruleSession = current.activeRuleSessions[id]
        if (ruleSession != null && ruleSession.lockMode == FocusLockMode.DEEP_LOCK && ruleSession.remaining(now) > 0L) {
            return true
        }
        val rule = current.enabledRules.firstOrNull { it.id == id } ?: return false
        return isOpenLimitRuleDeepLocked(rule, current.enabledRules, ZonedDateTime.now(), now)
    }

    fun isOpenLimitRuleLocked(id: String, wallNow: ZonedDateTime = ZonedDateTime.now()): Boolean {
        val current = state.value
        val rule = current.enabledRules.firstOrNull { it.id == id && it.kind == RuleKind.OPEN_LIMIT } ?: return false
        if (!RulePolicy.dayOn(rule.days, wallNow.dayOfWeek)) return false
        val snaps = current.openCountSnapshots[id] ?: context?.let { ctx ->
            val protected = AppSelection.protectedPackages(ctx)
            OpenCountTracker.snapshotsForRule(ctx, rule, current.enabledRules, wallNow.toInstant().toEpochMilli(), wallNow.dayOfWeek, protected)
        }.orEmpty()
        val effectiveNow = context?.let { OpenCountTracker.effectiveNowMs(it, wallNow.toInstant().toEpochMilli()) }
            ?: wallNow.toInstant().toEpochMilli()
        return snaps.any { (pkg, snap) ->
            snap.locked && (rule.lockMode == FocusLockMode.DEEP_LOCK || (suppressedOpenLimitUntil[id to pkg] ?: 0L) <= effectiveNow)
        }
    }

    fun activeDeepLockRemainingMillis(nowElapsed: Long = SystemClock.elapsedRealtime()): Long {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!storageOk) return 0L
        var maxRemaining = 0L
        quickFocusSession?.takeIf { it.lockMode == FocusLockMode.DEEP_LOCK }?.let {
            maxRemaining = maxOf(maxRemaining, it.remaining(nowElapsed))
        }
        current.intervalState?.takeIf { it.isBlocking && it.lockMode == FocusLockMode.DEEP_LOCK }?.let {
            maxRemaining = maxOf(maxRemaining, it.remaining(nowElapsed))
        }
        current.activeRuleSessions.values.filter { it.lockMode == FocusLockMode.DEEP_LOCK }.forEach {
            maxRemaining = maxOf(maxRemaining, it.remaining(nowElapsed))
        }
        activeOpenLimitBlocks.values.filter { it.match.lockMode == FocusLockMode.DEEP_LOCK }.forEach {
            maxRemaining = maxOf(maxRemaining, (it.blockedUntilElapsedMs - nowElapsed).coerceAtLeast(0L))
        }
        val ctx = context
        if (ctx != null) {
            val wallNow = ZonedDateTime.now()
            val effectiveNow = OpenCountTracker.effectiveNowMs(ctx, wallNow.toInstant().toEpochMilli())
            val protected = AppSelection.protectedPackages(ctx)
            current.enabledRules
                .filter { it.kind == RuleKind.OPEN_LIMIT && it.lockMode == FocusLockMode.DEEP_LOCK && RulePolicy.dayOn(it.days, wallNow.dayOfWeek) }
                .forEach { rule ->
                    OpenCountTracker.snapshotsForRule(ctx, rule, current.enabledRules, wallNow.toInstant().toEpochMilli(), wallNow.dayOfWeek, protected)
                        .values
                        .filter { it.locked }
                        .forEach { snap ->
                            val rem = ((snap.nextResetAtWallMs ?: effectiveNow) - effectiveNow).coerceAtLeast(0L)
                            maxRemaining = maxOf(maxRemaining, rem)
                        }
                }
        }
        return maxRemaining
    }

    private fun isOpenLimitRuleDeepLocked(
        rule: FocusRule,
        enabledRules: List<FocusRule>,
        wallNow: ZonedDateTime,
        nowElapsed: Long,
    ): Boolean {
        if (rule.kind != RuleKind.OPEN_LIMIT || rule.lockMode != FocusLockMode.DEEP_LOCK) return false
        if (activeOpenLimitBlocks.values.any { it.match.ruleId == rule.id && it.match.lockMode == FocusLockMode.DEEP_LOCK && nowElapsed < it.blockedUntilElapsedMs }) {
            return true
        }
        val ctx = context ?: return false
        val protected = AppSelection.protectedPackages(ctx)
        return OpenCountTracker.isRuleDeepLocked(
            context = ctx,
            rule = rule,
            activeOpenLimitRules = enabledRules,
            nowWallMs = wallNow.toInstant().toEpochMilli(),
            dayOfWeek = wallNow.dayOfWeek,
            protectedPackages = protected,
        )
    }

    private fun computeOpenCountSnapshots(
        ctx: Context,
        enabledRules: List<FocusRule>,
        wallNow: ZonedDateTime,
    ): Map<String, Map<String, OpenCountSnapshot>> {
        val openRules = enabledRules.filter { it.kind == RuleKind.OPEN_LIMIT }
        if (openRules.isEmpty()) return emptyMap()
        val protected = AppSelection.protectedPackages(ctx)
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        return openRules.associate { rule ->
            rule.id to OpenCountTracker.snapshotsForRule(ctx, rule, openRules, nowWallMs, wallNow.dayOfWeek, protected)
        }
    }

    fun needsBackgroundTicker(): Boolean {
        val current = state.value
        if (!current.connected) return false
        return current.session != null ||
            current.intervalState != null ||
            current.activeRuleSessions.isNotEmpty() ||
            activeOpenLimitBlocks.isNotEmpty() ||
            current.enabledRules.any { it.kind == RuleKind.DAILY_LIMIT || it.kind == RuleKind.OPEN_LIMIT || it.isAutoStartSchedule }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        context?.let { AppSelection.preferences(it).edit { putBoolean("zoneNotifications", enabled) } }
        mutableNotifications.value = enabled
        if (!enabled) context?.getSystemService(android.app.NotificationManager::class.java)?.cancel(EngineNotifications.EVENT_ID)
    }

    fun refreshAccessibilityHealth() {
        val ctx = context ?: return
        val current = state.value
        val nextStatus = AccessibilityHealth.currentStatus(ctx, current.connected)
        val nextBattery = AccessibilityHealth.isIgnoringBatteryOptimizations(ctx)
        if (nextStatus != current.accessibilityStatus || nextBattery != current.ignoringBatteryOptimizations) {
            mutableState.value = current.copy(
                accessibilityStatus = nextStatus,
                ignoringBatteryOptimizations = nextBattery,
            )
        }
    }

    fun refreshUsageAccess() {
        val ctx = context ?: return
        val granted = UsageLimitTracker.hasUsageAccess(ctx)
        if (granted != state.value.hasUsageAccess) {
            mutableState.value = state.value.copy(hasUsageAccess = granted)
            lastUsagePollElapsed = Long.MIN_VALUE
        }
        if (state.value.enabledRules.any { it.kind == RuleKind.DAILY_LIMIT }) {
            refreshDailyUsage(ctx, SystemClock.elapsedRealtime(), ZonedDateTime.now(), force = true)
        }
        if (state.value.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT }) {
            reconcileOpenCountsAsync(ctx, SystemClock.elapsedRealtime(), ZonedDateTime.now(), force = true)
        }
    }

    /**
     * Performs a full pull-to-refresh sync across open-count UsageStats backfill, daily usage budgets,
     * active rule reconciliation, usage access, and insights stats.
     */
    suspend fun refreshAllNow(context: Context) {
        val appContext = context.applicationContext
        initialize(appContext)
        val nowElapsed = SystemClock.elapsedRealtime()
        val wallNow = ZonedDateTime.now()
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        OpenCountTracker.onOwnAppForegrounded(appContext, nowWallMs)
        activeOpenLimitBlocks.clear()
        val enabledSnapshot = state.value.enabledRules
        val limitRules = enabledSnapshot.filter { it.kind == RuleKind.DAILY_LIMIT }.map { it.id to it.packages }
        val openRules = enabledSnapshot.filter { it.kind == RuleKind.OPEN_LIMIT }

        val (usageAccess, computedDaily) = withContext(Dispatchers.IO) {
            val access = UsageLimitTracker.hasUsageAccess(appContext)
            if (openRules.isNotEmpty() && access) {
                runCatching {
                    OpenCountTracker.reconcileWithUsageStats(appContext, openRules, nowWallMs, wallNow.zone)
                }
            }
            val daily = if (limitRules.isNotEmpty()) {
                runCatching {
                    limitRules.associate { (id, pkgs) ->
                        id to UsageLimitTracker.measureTodaySeconds(appContext, pkgs, nowElapsed, wallNow)
                    }
                }.getOrNull()
            } else {
                emptyMap()
            }
            access to daily
        }

        val current = state.value
        val freshWall = ZonedDateTime.now()
        val freshElapsed = SystemClock.elapsedRealtime()
        val openSnapshots = computeOpenCountSnapshots(appContext, current.enabledRules, freshWall)
        val a11yStatus = AccessibilityHealth.currentStatus(appContext, current.connected)
        val ignoringBattery = AccessibilityHealth.isIgnoringBatteryOptimizations(appContext)
        mutableState.value = projectSessionState(
            current.copy(
                hasUsageAccess = usageAccess,
                dailyUsageSeconds = computedDaily ?: current.dailyUsageSeconds,
                openCountSnapshots = openSnapshots,
                openCountVersion = current.openCountVersion + 1L,
                accessibilityStatus = a11yStatus,
                ignoringBatteryOptimizations = ignoringBattery,
            ),
            freshElapsed,
        )
        lastUsagePollElapsed = freshElapsed
        lastOpenCountReconcileElapsed = freshElapsed
        refreshStats(appContext)
        reconcileRulesAndIntervals(freshElapsed, freshWall)
        onOwnAppForeground?.invoke()
        onChange?.invoke()
    }

    fun connect() {
        val current = state.value
        val storageError = ::ruleStore.isInitialized && ruleStore.error.value
        val usageAccess = context?.let { UsageLimitTracker.hasUsageAccess(it) } ?: current.hasUsageAccess
        val ignoringBattery = context?.let { AccessibilityHealth.isIgnoringBatteryOptimizations(it) } ?: current.ignoringBatteryOptimizations
        if (storageError) {
            stopInternal(R.string.engine_storage_error, clearPersisted = true)
            mutableState.value = state.value.copy(
                connected = true,
                hasUsageAccess = usageAccess,
                accessibilityStatus = AccessibilityStatus.CONNECTED,
                ignoringBatteryOptimizations = ignoringBattery,
            )
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        val wallNow = ZonedDateTime.now()
        val ctx = context
        if (ctx != null && quickFocusSession == null && current.intervalState == null && current.activeRuleSessions.isEmpty()) {
            restorePersistedSessions(ctx, nowElapsed, wallNow)
        }
        val hasSurviving = quickFocusSession != null ||
            state.value.intervalState != null ||
            state.value.activeRuleSessions.isNotEmpty()
        val notice = when {
            hasSurviving -> R.string.engine_reconnected
            current.message in setOf(
                R.string.service_stopped, R.string.blocking_error,
                R.string.engine_storage_error, R.string.engine_location_lost, R.string.engine_location_needed,
                R.string.engine_setup_needed, R.string.engine_not_ready,
            ) -> current.message
            else -> R.string.engine_reconnected
        }
        invalidateChecks()
        mutableState.value = projectSessionState(
            state.value.copy(
                connected = true,
                hasUsageAccess = usageAccess,
                accessibilityStatus = AccessibilityStatus.CONNECTED,
                ignoringBatteryOptimizations = ignoringBattery,
                message = notice,
            ),
            nowElapsed,
        )
        if (::ruleStore.isInitialized && !ruleStore.error.value) {
            for (pendingId in ruleStore.consumePendingAutoEnableIds()) {
                enableRule(pendingId)
            }
        }
        if (ctx != null && (restoredPlaceNeedsReconnect || (state.value.placeSession && !state.value.monitoringPlace))) {
            reconnectPlaceMonitor(ctx)
        }
        reconcileRulesAndIntervals(nowElapsed, wallNow)
        onChange?.invoke()
    }

    fun disconnect() {
        // Persist any unexpired focus/Deep Lock sessions so OS service restart or reboot resumes them.
        persistCurrentSessions()
        invalidateChecks()
        activeOpenLimitBlocks.clear()
        context?.stopService(Intent(context, PlaceMonitor::class.java))
        val nextStatus = context?.let { AccessibilityHealth.currentStatus(it, connected = false) }
            ?: AccessibilityStatus.NOT_ENABLED
        val ignoringBattery = context?.let { AccessibilityHealth.isIgnoringBatteryOptimizations(it) }
            ?: state.value.ignoringBatteryOptimizations
        mutableState.value = projectSessionState(
            state.value.copy(
                connected = false,
                checkingPlace = false,
                monitoringPlace = false,
                accessibilityStatus = nextStatus,
                ignoringBatteryOptimizations = ignoringBattery,
                message = R.string.service_stopped,
            ),
            SystemClock.elapsedRealtime(),
        )
        onChange = null
        onOwnAppForeground = null
    }

    fun onOwnAppForegrounded(
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        wallNow: ZonedDateTime = ZonedDateTime.now(),
    ) {
        val ctx = context
        if (ctx == null) {
            onOwnAppForeground?.invoke()
            return
        }
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        OpenCountTracker.onOwnAppForegrounded(ctx, nowWallMs)
        activeOpenLimitBlocks.clear()
        val current = state.value
        val snapshots = computeOpenCountSnapshots(ctx, current.enabledRules, wallNow)
        mutableState.value = projectSessionState(
            current.copy(
                openCountSnapshots = snapshots,
                openCountVersion = current.openCountVersion + 1L,
            ),
            nowElapsed,
        )
        if (current.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT }) {
            reconcileOpenCountsAsync(ctx, nowElapsed, wallNow, force = true)
        }
        onOwnAppForeground?.invoke()
    }

    fun onScreenOff(
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        wallNow: ZonedDateTime = ZonedDateTime.now(),
    ) {
        val ctx = context ?: return
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        OpenCountTracker.onScreenOff(ctx, nowWallMs)
        activeOpenLimitBlocks.clear()
        val current = state.value
        val snapshots = computeOpenCountSnapshots(ctx, current.enabledRules, wallNow)
        mutableState.value = projectSessionState(
            current.copy(
                openCountSnapshots = snapshots,
                openCountVersion = current.openCountVersion + 1L,
            ),
            nowElapsed,
        )
    }

    fun onRuleSaved(saved: FocusRule, isNew: Boolean): Boolean {
        if (isNew) {
            context?.let { RoomHabitatStore.awardFirstRule(it) }
        }
        val current = state.value
        val wasEnabled = current.enabledRules.any { it.id == saved.id }
        if (wasEnabled) {
            return applyRuleChanges(saved.id)
        }
        if (!isNew && saved.kind != RuleKind.OPEN_LIMIT) return false
        if (!current.connected) {
            if (::ruleStore.isInitialized && !ruleStore.error.value) {
                ruleStore.markPendingAutoEnable(saved.id)
            }
            return false
        }
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        if (!ProAccessGate.canActivateRule(hasFullAccess, saved, current.enabledRules.size, alreadyEnabled = false)) {
            return false
        }
        if (current.enabledRules.size >= RulePolicy.MAX_ENABLED_RULES) {
            return false
        }
        return enableRule(saved.id)
    }

    fun enableRule(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        val rule = ruleStore.rules.value.firstOrNull { it.id == id } ?: return false
        val currentEnabled = state.value.enabledRules
        val existingIndex = currentEnabled.indexOfFirst { it.id == id }
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        if (!ProAccessGate.canActivateRule(hasFullAccess, rule, currentEnabled.size, existingIndex >= 0)) return false
        if (existingIndex >= 0) {
            return if (currentEnabled[existingIndex] == rule) true else applyRuleChanges(id)
        }
        if (currentEnabled.size >= RulePolicy.MAX_ENABLED_RULES) return false
        val updated = currentEnabled + rule
        if (!ruleStore.applyList(updated)) return false
        ruleStore.clearPendingAutoEnable(id)
        if (pausedByPlanLimitIds.remove(id)) savePausedByPlanIds()
        suppressedAutoStartOccurrences.remove(id)
        suppressedDailyLimitDay.remove(id)
        suppressedOpenLimitUntil.keys.removeAll { it.first == id }
        val wallNow = ZonedDateTime.now()
        val nowElapsed = SystemClock.elapsedRealtime()
        if (rule.kind == RuleKind.OPEN_LIMIT) {
            context?.let { OpenCountTracker.markRuleArmed(it, id, wallNow.toInstant().toEpochMilli(), overwrite = true) }
        }
        val openSnapshots = context?.let { computeOpenCountSnapshots(it, updated, wallNow) } ?: emptyMap()
        mutableState.value = state.value.copy(
            enabledRules = updated,
            appliedRule = updated.firstOrNull(),
            ruleEnabled = updated.isNotEmpty(),
            openCountSnapshots = openSnapshots,
            openCountVersion = state.value.openCountVersion + 1L,
            pausedByPlanLimitIds = pausedByPlanLimitIds.toSet(),
            message = R.string.engine_rule_ready,
        )
        lastUsagePollElapsed = Long.MIN_VALUE
        reconcileRulesAndIntervals(nowElapsed, wallNow)
        onChange?.invoke()
        return true
    }

    fun disableRule(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        if (isRuleLocked(id)) return false
        val current = state.value
        val updatedEnabled = current.enabledRules.filterNot { it.id == id }
        if (!ruleStore.applyList(updatedEnabled)) return false
        ruleStore.clearPendingAutoEnable(id)

        val nextRuleSessions = current.activeRuleSessions.toMutableMap().apply { remove(id) }
        activeRuleWallEnds.remove(id)
        activeRuleDayKeys.remove(id)
        suppressedAutoStartOccurrences.remove(id)
        suppressedDailyLimitDay.remove(id)
        suppressedOpenLimitUntil.keys.removeAll { it.first == id }
        activeOpenLimitBlocks.entries.removeAll { it.value.match.ruleId == id }
        context?.let { OpenCountTracker.clearRuleArmed(it, id) }

        val wasPlaceTarget = activePlaceRuleId == id
        var nextState = current.copy(
            enabledRules = updatedEnabled,
            appliedRule = updatedEnabled.firstOrNull(),
            ruleEnabled = updatedEnabled.isNotEmpty(),
            activeRuleSessions = nextRuleSessions,
            dailyUsageSeconds = current.dailyUsageSeconds - id,
            openCountSnapshots = current.openCountSnapshots - id,
            timeOnlySession = nextRuleSessions.keys.any { rid ->
                updatedEnabled.firstOrNull { it.id == rid }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
            },
            message = if (updatedEnabled.isEmpty()) R.string.engine_paused else current.message,
        )
        if (wasPlaceTarget && (current.placeSession || current.monitoringPlace || current.checkingPlace || current.timeOnlySession)) {
            invalidateChecks()
            activePlaceRuleId = null
            context?.stopService(Intent(context, PlaceMonitor::class.java))
            nextState = nextState.copy(
                insidePlace = false,
                checkingPlace = false,
                observedAt = null,
                distanceMeters = null,
                accuracyMeters = null,
                placeSession = false,
                monitoringPlace = false,
                timeOnlySession = false,
            )
        }
        mutableState.value = projectSessionState(nextState, SystemClock.elapsedRealtime())
        persistCurrentSessions()
        onChange?.invoke()
        return true
    }

    fun applyRuleChanges(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        if (isRuleLocked(id)) return false
        val rule = ruleStore.rules.value.firstOrNull { it.id == id } ?: return false
        val current = state.value
        if (current.enabledRules.none { it.id == id }) return enableRule(id)
        val updated = current.enabledRules.map { if (it.id == id) rule else it }
        if (!ruleStore.applyList(updated)) return false

        val nextRuleSessions = current.activeRuleSessions.toMutableMap().apply { remove(id) }
        activeRuleWallEnds.remove(id)
        activeRuleDayKeys.remove(id)
        suppressedAutoStartOccurrences.remove(id)
        suppressedDailyLimitDay.remove(id)
        suppressedOpenLimitUntil.keys.removeAll { it.first == id }
        activeOpenLimitBlocks.entries.removeAll { it.value.match.ruleId == id }
        val wasPlaceTarget = activePlaceRuleId == id
        val wallNow = ZonedDateTime.now()
        val nowElapsed = SystemClock.elapsedRealtime()
        if (rule.kind == RuleKind.OPEN_LIMIT) {
            context?.let { OpenCountTracker.markRuleArmed(it, id, wallNow.toInstant().toEpochMilli(), overwrite = false) }
        }
        val openSnapshots = context?.let { computeOpenCountSnapshots(it, updated, wallNow) } ?: emptyMap()
        var nextState = current.copy(
            enabledRules = updated,
            appliedRule = updated.firstOrNull(),
            ruleEnabled = updated.isNotEmpty(),
            activeRuleSessions = nextRuleSessions,
            openCountSnapshots = openSnapshots,
            openCountVersion = current.openCountVersion + 1L,
            timeOnlySession = nextRuleSessions.keys.any { rid ->
                updated.firstOrNull { it.id == rid }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
            },
            message = R.string.engine_rule_ready,
        )
        if (wasPlaceTarget) {
            invalidateChecks()
            activePlaceRuleId = null
            context?.stopService(Intent(context, PlaceMonitor::class.java))
            nextState = nextState.copy(
                insidePlace = false,
                checkingPlace = false,
                observedAt = null,
                distanceMeters = null,
                accuracyMeters = null,
                placeSession = false,
                monitoringPlace = false,
                timeOnlySession = false,
            )
        }
        mutableState.value = projectSessionState(nextState, nowElapsed)
        persistCurrentSessions(nowElapsed, wallNow.toInstant().toEpochMilli())
        lastUsagePollElapsed = Long.MIN_VALUE
        reconcileRulesAndIntervals(nowElapsed, wallNow)
        onChange?.invoke()
        return true
    }

    /** Applies Day 15+ plan downgrade (pause excess rules) or Pro restore (re-enable paused rules). */
    fun enforcePlanAccess(hasFullAccess: Boolean) {
        val ctx = context ?: return
        if (!::ruleStore.isInitialized || ruleStore.error.value) return
        val wasFull = lastPlanAccess
        lastPlanAccess = hasFullAccess
        val current = state.value
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWallMs = System.currentTimeMillis()
        if (!hasFullAccess) {
            val (keepRules, pauseRules) = computePlanDowngrade(current.enabledRules)
            if (pauseRules.isEmpty()) return
            val lockedStillRunning = pauseRules.filter { isRuleLocked(it.id) }
            val pausableNow = pauseRules.filterNot { isRuleLocked(it.id) }
            val nextEnabled = keepRules + lockedStillRunning
            if (!ruleStore.applyList(nextEnabled)) return
            pauseRules.forEach { pausedByPlanLimitIds.add(it.id) }
            savePausedByPlanIds()
            val nextRuleSessions = current.activeRuleSessions.toMutableMap()
            var placeStopped = false
            pausableNow.forEach { rule ->
                nextRuleSessions.remove(rule.id)
                activeRuleWallEnds.remove(rule.id)
                activeRuleDayKeys.remove(rule.id)
                if (rule.kind == RuleKind.OPEN_LIMIT) {
                    OpenCountTracker.clearRuleArmed(ctx, rule.id)
                }
                if (activePlaceRuleId == rule.id) placeStopped = true
            }
            if (placeStopped) {
                invalidateChecks()
                activePlaceRuleId = null
                activePlaceSnapshot = null
                restoredPlaceNeedsReconnect = false
                ctx.stopService(Intent(ctx, PlaceMonitor::class.java))
            }
            val nextState = current.copy(
                enabledRules = nextEnabled,
                appliedRule = nextEnabled.firstOrNull(),
                ruleEnabled = nextEnabled.isNotEmpty(),
                activeRuleSessions = nextRuleSessions,
                pausedByPlanLimitIds = pausedByPlanLimitIds.toSet(),
                placeSession = if (placeStopped) false else current.placeSession,
                monitoringPlace = if (placeStopped) false else current.monitoringPlace,
                checkingPlace = if (placeStopped) false else current.checkingPlace,
                insidePlace = if (placeStopped) false else current.insidePlace,
                observedAt = if (placeStopped) null else current.observedAt,
                distanceMeters = if (placeStopped) null else current.distanceMeters,
                accuracyMeters = if (placeStopped) null else current.accuracyMeters,
                timeOnlySession = nextRuleSessions.keys.any { rid ->
                    nextEnabled.firstOrNull { it.id == rid }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
                },
            )
            mutableState.value = projectSessionState(nextState, nowElapsed)
            persistCurrentSessions(nowElapsed, nowWallMs)
            onChange?.invoke()
        } else if (wasFull == false || pausedByPlanLimitIds.isNotEmpty()) {
            if (pausedByPlanLimitIds.isEmpty()) return
            val savedById = ruleStore.rules.value.associateBy { it.id }
            val nextEnabled = current.enabledRules.toMutableList()
            val existingIds = nextEnabled.map { it.id }.toMutableSet()
            var restoredAny = false
            for (id in pausedByPlanLimitIds.toList()) {
                val saved = savedById[id] ?: continue
                if (id in existingIds) continue
                if (nextEnabled.size >= RulePolicy.MAX_ENABLED_RULES) break
                nextEnabled.add(saved)
                existingIds.add(id)
                if (saved.kind == RuleKind.OPEN_LIMIT) {
                    OpenCountTracker.markRuleArmed(ctx, saved.id, nowWallMs, overwrite = true)
                }
                restoredAny = true
            }
            pausedByPlanLimitIds.clear()
            savePausedByPlanIds()
            if (restoredAny) {
                ruleStore.applyList(nextEnabled)
            }
            mutableState.value = projectSessionState(
                current.copy(
                    enabledRules = nextEnabled,
                    appliedRule = nextEnabled.firstOrNull(),
                    ruleEnabled = nextEnabled.isNotEmpty(),
                    pausedByPlanLimitIds = emptySet(),
                ),
                nowElapsed,
            )
            if (restoredAny) {
                lastUsagePollElapsed = Long.MIN_VALUE
                reconcileRulesAndIntervals(nowElapsed, ZonedDateTime.now())
            }
            onChange?.invoke()
        }
    }

    private fun loadPausedByPlanIds(ctx: Context): Set<String> =
        ctx.getSharedPreferences("rules", Context.MODE_PRIVATE)
            .getStringSet(PREF_PAUSED_BY_PLAN, emptySet())
            .orEmpty()
            .toSet()

    private fun savePausedByPlanIds() {
        val ctx = context ?: return
        ctx.getSharedPreferences("rules", Context.MODE_PRIVATE)
            .edit()
            .putStringSet(PREF_PAUSED_BY_PLAN, pausedByPlanLimitIds.toSet())
            .commit()
    }

    fun activateRule(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        if (isActiveDeepLock()) return false
        val rule = ruleStore.rules.value.firstOrNull { it.id == id } ?: return false
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        if (!ProAccessGate.canActivateRule(hasFullAccess, rule, 0, alreadyEnabled = false)) return false
        val updated = listOf(rule)
        if (!ruleStore.applyList(updated)) return false
        if (pausedByPlanLimitIds.remove(id)) savePausedByPlanIds()
        stopInternal(null)
        suppressedAutoStartOccurrences.clear()
        suppressedDailyLimitDay.clear()
        suppressedOpenLimitUntil.clear()
        activeOpenLimitBlocks.clear()
        val wallNow = ZonedDateTime.now()
        context?.let { ctx ->
            OpenCountTracker.clearAllRuleArmed(ctx)
            if (rule.kind == RuleKind.OPEN_LIMIT) {
                OpenCountTracker.markRuleArmed(ctx, id, wallNow.toInstant().toEpochMilli(), overwrite = true)
            }
        }
        mutableState.value = state.value.copy(
            enabledRules = updated,
            appliedRule = rule,
            ruleEnabled = true,
            pausedByPlanLimitIds = pausedByPlanLimitIds.toSet(),
            message = R.string.engine_rule_ready,
        )
        reconcileRulesAndIntervals(SystemClock.elapsedRealtime(), wallNow)
        onChange?.invoke()
        return true
    }

    fun pauseRule() {
        if (isActiveDeepLock()) return
        stopInternal(R.string.engine_paused)
        val saved = !::ruleStore.isInitialized || ruleStore.applyList(emptyList())
        if (::ruleStore.isInitialized) ruleStore.clearPendingAutoEnable(null)
        suppressedAutoStartOccurrences.clear()
        suppressedDailyLimitDay.clear()
        suppressedOpenLimitUntil.clear()
        activeOpenLimitBlocks.clear()
        context?.let { OpenCountTracker.clearAllRuleArmed(it) }
        mutableState.value = state.value.copy(
            enabledRules = emptyList(),
            ruleEnabled = false,
            appliedRule = null,
            activeRuleSessions = emptyMap(),
            dailyUsageSeconds = emptyMap(),
            openCountSnapshots = emptyMap(),
            message = if (saved) R.string.engine_paused else R.string.engine_storage_error,
        )
        onChange?.invoke()
    }

    /** Activates the first saved rule when no rule is currently applied. */
    fun autoArmSavedRule(): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        if (state.value.enabledRules.isNotEmpty() || state.value.appliedRule != null) return false
        val first = ruleStore.rules.value.firstOrNull() ?: return false
        return enableRule(first.id)
    }

    fun start(
        packages: Set<String>,
        minutes: Int,
        expectedGeneration: Long = generation,
        lockMode: FocusLockMode? = null,
    ): Boolean {
        val current = state.value
        if (expectedGeneration != generation || !current.connected ||
            quickFocusSession != null || current.intervalState != null ||
            current.placeSession || current.timeOnlySession || packages.isEmpty()
        ) return false
        if (minutes !in FocusSession.durations) return false
        val safe = context?.let { packages - AppSelection.protectedPackages(it) } ?: packages
        if (safe.isEmpty()) return false
        val resolvedLockMode = lockMode ?: context?.let { quickLockMode(it) } ?: FocusLockMode.FLEXIBLE
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        if (!ProAccessGate.canQuickFocus(hasFullAccess, minutes, resolvedLockMode, isInterval = false)) return false
        context?.let { setQuickLockMode(it, resolvedLockMode) }
        val now = SystemClock.elapsedRealtime()
        val session = FocusSession.start(safe, minutes, now, resolvedLockMode)
        quickFocusSession = session
        mutableState.value = projectSessionState(
            state.value.copy(
                message = null,
                placeSession = false,
                timeOnlySession = false,
                quickSession = true,
            ),
            now,
        )
        persistCurrentSessions(now)
        onChange?.invoke()
        notify(R.string.engine_started)
        return true
    }

    fun startIntervalFocus(
        preset: IntervalPreset,
        rounds: Int = preset.defaultRounds,
        packages: Set<String>,
        lockMode: FocusLockMode? = null,
        expectedGeneration: Long = generation,
    ): Boolean {
        val current = state.value
        if (expectedGeneration != generation || !current.connected ||
            quickFocusSession != null || current.intervalState != null ||
            current.placeSession || current.timeOnlySession || packages.isEmpty()
        ) return false
        if (rounds !in preset.minRounds..preset.maxRounds) return false
        val safe = context?.let { packages - AppSelection.protectedPackages(it) } ?: packages
        if (safe.isEmpty()) return false
        val resolvedLockMode = lockMode ?: context?.let { quickLockMode(it) } ?: FocusLockMode.FLEXIBLE
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        if (!ProAccessGate.canUseIntervals(hasFullAccess) || !ProAccessGate.canUseLockMode(resolvedLockMode, hasFullAccess)) return false
        context?.let { setQuickLockMode(it, resolvedLockMode) }
        val now = SystemClock.elapsedRealtime()
        val cycle = IntervalCycleState.start(
            preset = preset,
            rounds = rounds,
            packages = safe,
            nowElapsed = now,
            lockMode = resolvedLockMode,
        )
        mutableState.value = projectSessionState(
            state.value.copy(
                intervalState = cycle,
                message = null,
                placeSession = false,
                timeOnlySession = false,
                quickSession = false,
            ),
            now,
        )
        persistCurrentSessions(now)
        context?.let { FunnelAnalytics.log(it, "interval_focus_started") }
        onChange?.invoke()
        notify(R.string.engine_started)
        return true
    }

    fun skipIntervalBreak(): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!current.connected || !storageOk) return false
        val cycle = current.intervalState ?: return false
        if (cycle.phase != IntervalPhase.REST) return false
        val now = SystemClock.elapsedRealtime()
        val next = cycle.skipBreak(now)
        mutableState.value = projectSessionState(
            state.value.copy(intervalState = next, message = R.string.engine_started),
            now,
        )
        persistCurrentSessions(now)
        onChange?.invoke()
        notify(R.string.engine_started)
        return true
    }

    fun endIntervalCycle(countEarlyExit: Boolean = true): Boolean {
        val current = state.value
        val cycle = current.intervalState ?: return false
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val deepLockProtected = storageOk
        if (cycle.isBlocking && cycle.lockMode == FocusLockMode.DEEP_LOCK && deepLockProtected) {
            return false
        }
        if (countEarlyExit && cycle.phase == IntervalPhase.FOCUS) {
            context?.let {
                FocusStatsStore.recordEarlyExit(it)
                refreshStats(it)
            }
        }
        val now = SystemClock.elapsedRealtime()
        val deepLockRemains = hasActiveDeepLockRemaining(
            quick = quickFocusSession,
            interval = null,
            ruleSessions = current.activeRuleSessions,
            strictEnforcement = deepLockProtected,
            nowElapsed = now,
        )
        mutableState.value = projectSessionState(
            current.copy(
                intervalState = null,
                message = if (deepLockRemains) R.string.access_partially_restored else R.string.access_restored,
            ),
            now,
        )
        persistCurrentSessions(now)
        onChange?.invoke()
        if (!deepLockRemains) notify(R.string.engine_ended)
        return true
    }

    internal fun startTimedForTest(
        packages: Set<String>,
        durationMillis: Long,
        lockMode: FocusLockMode = FocusLockMode.FLEXIBLE,
    ): Boolean {
        val current = state.value
        if (!current.connected || quickFocusSession != null || current.intervalState != null ||
            packages.isEmpty() || durationMillis <= 0L
        ) return false
        val safe = context?.let { packages - AppSelection.protectedPackages(it) } ?: packages
        if (safe.isEmpty()) return false
        stopInternal(null)
        val now = SystemClock.elapsedRealtime()
        val session = FocusSession(safe.toSet(), now, now + durationMillis, lockMode)
        quickFocusSession = session
        mutableState.value = projectSessionState(
            state.value.copy(
                message = null,
                placeSession = false,
                timeOnlySession = false,
                quickSession = true,
            ),
            now,
        )
        onChange?.invoke()
        return true
    }

    fun stop(message: Int = R.string.access_restored) {
        stopInternal(message)
    }

    /** Restores only Quick Focus when it is not under Deep Lock, leaving concurrent rules untouched. */
    fun restoreQuickFocusByUser(): Boolean {
        val current = state.value
        val quick = quickFocusSession ?: return false
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val deepLockProtected = storageOk
        if (deepLockProtected && quick.lockMode == FocusLockMode.DEEP_LOCK) return false
        context?.let {
            FocusStatsStore.recordEarlyExit(it)
            refreshStats(it)
        }
        quickFocusSession = null
        val nowElapsed = SystemClock.elapsedRealtime()
        val deepLockRemains = hasActiveDeepLockRemaining(
            quick = null,
            interval = current.intervalState,
            ruleSessions = current.activeRuleSessions,
            strictEnforcement = deepLockProtected,
            nowElapsed = nowElapsed,
        )
        mutableState.value = projectSessionState(
            current.copy(
                quickSession = false,
                message = if (deepLockRemains) R.string.access_partially_restored else R.string.access_restored,
            ),
            nowElapsed,
        )
        persistCurrentSessions(nowElapsed)
        onChange?.invoke()
        if (!deepLockRemains) notify(R.string.engine_ended)
        return true
    }

    /** Handles PlaceMonitor notification action without disrupting unrelated Deep Lock or Cooldown sessions. */
    fun stopPlaceMonitoringFromNotification() {
        val current = state.value
        val placeRuleId = activePlaceRuleId
        val placeSession = placeRuleId?.let { current.activeRuleSessions[it] }
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val deepLockProtected = storageOk
        val strictNonFlex = current.connected && storageOk
        val blockedByLock = (deepLockProtected && placeSession?.lockMode == FocusLockMode.DEEP_LOCK) ||
            (strictNonFlex && placeSession?.lockMode == FocusLockMode.COOLDOWN)
        if (placeRuleId != null && placeSession != null && !blockedByLock) {
            restoreRuleByUser(placeRuleId)
            return
        }
        invalidateChecks()
        context?.stopService(Intent(context, PlaceMonitor::class.java))
        mutableState.value = projectSessionState(
            current.copy(
                checkingPlace = false,
                monitoringPlace = false,
                message = if (placeSession != null) current.message else R.string.engine_monitor_stopped,
            ),
            SystemClock.elapsedRealtime(),
        )
        onChange?.invoke()
    }

    /**
     * Restores user access from non-Deep-Lock blockers and records one early exit when an active focus session stops.
     * Deep Lock sessions remain protected regardless of Accessibility connection state so disabling Accessibility cannot bypass them.
     */
    fun restoreByUser(): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val deepLockProtected = storageOk
        if (deepLockProtected &&
            quickFocusSession == null &&
            current.intervalState == null &&
            current.activeRuleSessions.isEmpty() &&
            context?.let { FocusPersistence.load(it).hasDeepLock() } == true
        ) {
            return false
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        val wallNow = ZonedDateTime.now()
        var changed = false
        var recordedEarlyExit = false

        fun countExitOnce() {
            if (!recordedEarlyExit) {
                recordedEarlyExit = true
                context?.let {
                    FocusStatsStore.recordEarlyExit(it)
                    refreshStats(it)
                }
            }
        }

        quickFocusSession?.let { quick ->
            if (!(deepLockProtected && quick.lockMode == FocusLockMode.DEEP_LOCK)) {
                countExitOnce()
                quickFocusSession = null
                changed = true
            }
        }

        current.intervalState?.let { cycle ->
            if (!(deepLockProtected && cycle.isBlocking && cycle.lockMode == FocusLockMode.DEEP_LOCK)) {
                if (cycle.phase == IntervalPhase.FOCUS) countExitOnce()
                changed = true
            }
        }
        val nextInterval = if (current.intervalState != null &&
            !(deepLockProtected && current.intervalState.isBlocking && current.intervalState.lockMode == FocusLockMode.DEEP_LOCK)
        ) null else current.intervalState

        val nextRuleSessions = current.activeRuleSessions.toMutableMap()
        val todayKey = FocusStatsStore.dayKey(wallNow.toLocalDate())
        for ((ruleId, ruleSession) in current.activeRuleSessions) {
            if (deepLockProtected && ruleSession.lockMode == FocusLockMode.DEEP_LOCK) continue
            val rule = current.enabledRules.firstOrNull { it.id == ruleId }
            if (rule?.kind == RuleKind.DAILY_LIMIT) {
                suppressedDailyLimitDay[ruleId] = todayKey
            } else {
                countExitOnce()
                if (rule?.isAutoStartSchedule == true) {
                    RulePolicy.scheduleOccurrenceStart(rule, wallNow)?.toInstant()?.toEpochMilli()?.let { occ ->
                        suppressedAutoStartOccurrences[ruleId] = occ
                    }
                }
            }
            nextRuleSessions.remove(ruleId)
            activeRuleWallEnds.remove(ruleId)
            activeRuleDayKeys.remove(ruleId)
            changed = true
        }

        // Allow restoring non-Deep-Lock OPEN_LIMIT rules alongside any other flexible sessions.
        val ctx = context
        var openLimitRestored = false
        if (ctx != null) {
            val effectiveNow = OpenCountTracker.effectiveNowMs(ctx, wallNow.toInstant().toEpochMilli())
            val protected = AppSelection.protectedPackages(ctx)
            for (rule in current.enabledRules) {
                if (rule.kind != RuleKind.OPEN_LIMIT) continue
                if (deepLockProtected && rule.lockMode == FocusLockMode.DEEP_LOCK) continue
                if (!RulePolicy.dayOn(rule.days, wallNow.dayOfWeek)) continue
                val snaps = OpenCountTracker.snapshotsForRule(ctx, rule, current.enabledRules, wallNow.toInstant().toEpochMilli(), wallNow.dayOfWeek, protected)
                snaps.forEach { (pkg, snap) ->
                    if (snap.locked) {
                        suppressedOpenLimitUntil[rule.id to pkg] = snap.nextResetAtWallMs ?: (effectiveNow + OpenCountTracker.WINDOW_MS)
                        activeOpenLimitBlocks.remove(pkg)
                        changed = true
                        openLimitRestored = true
                    }
                }
            }
        }
        if (!changed) return false
        val placeStopped = current.placeSession && activePlaceRuleId !in nextRuleSessions
        if (placeStopped) {
            invalidateChecks()
            activePlaceRuleId = null
            activePlaceSnapshot = null
            restoredPlaceNeedsReconnect = false
            ctx?.stopService(Intent(ctx, PlaceMonitor::class.java))
        }
        val deepLockRemains = hasActiveDeepLockRemaining(
            quick = quickFocusSession,
            interval = nextInterval,
            ruleSessions = nextRuleSessions,
            strictEnforcement = deepLockProtected,
            nowElapsed = nowElapsed,
        ) || (deepLockProtected && current.enabledRules.any { isOpenLimitRuleDeepLocked(it, current.enabledRules, wallNow, nowElapsed) })
        val nextState = current.copy(
            intervalState = nextInterval,
            activeRuleSessions = nextRuleSessions,
            openCountVersion = if (openLimitRestored) current.openCountVersion + 1L else current.openCountVersion,
            quickSession = quickFocusSession != null,
            placeSession = if (placeStopped) false else current.placeSession,
            monitoringPlace = if (placeStopped) false else current.monitoringPlace,
            checkingPlace = if (placeStopped) false else current.checkingPlace,
            timeOnlySession = nextRuleSessions.keys.any { id ->
                current.enabledRules.firstOrNull { it.id == id }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
            },
            insidePlace = if (placeStopped) false else current.insidePlace,
            observedAt = if (placeStopped) null else current.observedAt,
            distanceMeters = if (placeStopped) null else current.distanceMeters,
            accuracyMeters = if (placeStopped) null else current.accuracyMeters,
            message = if (deepLockRemains) R.string.access_partially_restored else R.string.access_restored,
        )
        mutableState.value = projectSessionState(nextState, nowElapsed)
        persistCurrentSessions(nowElapsed, wallNow.toInstant().toEpochMilli())
        onChange?.invoke()
        if (!deepLockRemains) notify(R.string.engine_ended)
        return true
    }

    /** Restores a single non-Deep-Lock rule session (or suppresses a locked OPEN_LIMIT package) without disturbing concurrent sessions. */
    fun restoreRuleByUser(ruleId: String, packageName: String? = null): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val deepLockProtected = storageOk
        val rule = current.enabledRules.firstOrNull { it.id == ruleId }
        val ruleSession = current.activeRuleSessions[ruleId]
        if (ruleSession == null) {
            if (rule?.kind != RuleKind.OPEN_LIMIT) return false
            if (deepLockProtected && (rule.lockMode == FocusLockMode.DEEP_LOCK || isRuleLocked(ruleId))) return false
            val ctx = context ?: return false
            val wallNow = ZonedDateTime.now()
            val effectiveNow = OpenCountTracker.effectiveNowMs(ctx, wallNow.toInstant().toEpochMilli())
            val protected = AppSelection.protectedPackages(ctx)
            val snaps = OpenCountTracker.snapshotsForRule(ctx, rule, current.enabledRules, wallNow.toInstant().toEpochMilli(), wallNow.dayOfWeek, protected)
            var restoredAny = false
            val targets = if (packageName != null) listOfNotNull(packageName.takeIf { it in snaps }) else snaps.keys.toList()
            for (pkg in targets) {
                val snap = snaps[pkg] ?: continue
                if (snap.locked) {
                    suppressedOpenLimitUntil[ruleId to pkg] = snap.nextResetAtWallMs ?: (effectiveNow + OpenCountTracker.WINDOW_MS)
                    activeOpenLimitBlocks.remove(pkg)
                    restoredAny = true
                }
            }
            if (!restoredAny) return false
            val nowElapsed = SystemClock.elapsedRealtime()
            val deepLockRemains = isActiveDeepLock()
            mutableState.value = projectSessionState(
                current.copy(
                    openCountSnapshots = computeOpenCountSnapshots(ctx, current.enabledRules, wallNow),
                    openCountVersion = current.openCountVersion + 1L,
                    message = if (deepLockRemains) R.string.access_partially_restored else R.string.access_restored,
                ),
                nowElapsed,
            )
            onChange?.invoke()
            return true
        }
        if (deepLockProtected && ruleSession.lockMode == FocusLockMode.DEEP_LOCK) return false
        val wallNow = ZonedDateTime.now()
        if (rule?.kind == RuleKind.DAILY_LIMIT) {
            suppressedDailyLimitDay[ruleId] = FocusStatsStore.dayKey(wallNow.toLocalDate())
        } else {
            context?.let {
                FocusStatsStore.recordEarlyExit(it)
                refreshStats(it)
            }
            if (rule?.isAutoStartSchedule == true) {
                RulePolicy.scheduleOccurrenceStart(rule, wallNow)?.toInstant()?.toEpochMilli()?.let { occ ->
                    suppressedAutoStartOccurrences[ruleId] = occ
                }
            }
        }
        val nextRuleSessions = current.activeRuleSessions.toMutableMap().apply { remove(ruleId) }
        activeRuleWallEnds.remove(ruleId)
        activeRuleDayKeys.remove(ruleId)
        val wasPlace = current.placeSession && (activePlaceRuleId == ruleId || current.appliedRule?.id == ruleId)
        if (wasPlace) {
            invalidateChecks()
            activePlaceRuleId = null
            activePlaceSnapshot = null
            restoredPlaceNeedsReconnect = false
            context?.stopService(Intent(context, PlaceMonitor::class.java))
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        val deepLockRemains = hasActiveDeepLockRemaining(
            quick = quickFocusSession,
            interval = current.intervalState,
            ruleSessions = nextRuleSessions,
            strictEnforcement = deepLockProtected,
            nowElapsed = nowElapsed,
        )
        val nextState = current.copy(
            activeRuleSessions = nextRuleSessions,
            placeSession = if (wasPlace) false else current.placeSession,
            monitoringPlace = if (wasPlace) false else current.monitoringPlace,
            checkingPlace = if (wasPlace) false else current.checkingPlace,
            insidePlace = if (wasPlace) false else current.insidePlace,
            observedAt = if (wasPlace) null else current.observedAt,
            distanceMeters = if (wasPlace) null else current.distanceMeters,
            accuracyMeters = if (wasPlace) null else current.accuracyMeters,
            timeOnlySession = nextRuleSessions.keys.any { id ->
                current.enabledRules.firstOrNull { it.id == id }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
            },
            message = if (deepLockRemains) R.string.access_partially_restored else R.string.access_restored,
        )
        mutableState.value = projectSessionState(nextState, nowElapsed)
        persistCurrentSessions(nowElapsed, wallNow.toInstant().toEpochMilli())
        onChange?.invoke()
        if (!deepLockRemains) notify(R.string.engine_ended)
        return true
    }

    private fun invalidateChecks() {
        generation++
        locationFailureTracker.reset()
        cancelCheck?.invoke()
        cancelCheck = null
    }

    private fun stopInternal(message: Int?, clearPersisted: Boolean = true) {
        val current = state.value
        val wasActive = current.session != null || current.intervalState != null || current.activeRuleSessions.isNotEmpty()
        invalidateChecks()
        quickFocusSession = null
        activeRuleWallEnds.clear()
        activeRuleDayKeys.clear()
        activePlaceRuleId = null
        activePlaceSnapshot = null
        restoredPlaceNeedsReconnect = false
        if (clearPersisted) {
            context?.let { FocusPersistence.clear(it) }
        }
        mutableState.value = current.copy(
            session = null,
            remaining = 0,
            message = message,
            insidePlace = false,
            checkingPlace = false,
            observedAt = null,
            distanceMeters = null,
            accuracyMeters = null,
            placeSession = false,
            monitoringPlace = false,
            timeOnlySession = false,
            quickSession = false,
            activeRuleSessions = emptyMap(),
            intervalState = null,
            deepLockActive = false,
            hasDeepLockWithoutAccessibility = false,
        )
        context?.stopService(Intent(context, PlaceMonitor::class.java))
        onChange?.invoke()
        if (wasActive) notify(R.string.engine_ended)
    }

    fun checkArrival(context: Context) {
        if (state.value.monitoringPlace) {
            mutableState.value = state.value.copy(message = R.string.engine_monitor_body)
        } else {
            requestArrival(context, start = false)
        }
    }

    fun startPlaceFocus(context: Context, ruleId: String? = state.value.appliedRule?.id) {
        initialize(context)
        val rule = ruleId?.let { id -> state.value.enabledRules.firstOrNull { it.id == id } } ?: state.value.appliedRule ?: return
        if (rule.kind != RuleKind.SCHEDULE) return
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        if (!ProAccessGate.canStartRule(hasFullAccess, rule)) return
        if (rule.anywhere) startTimeOnlyFocus(context, rule) else requestArrival(context, start = true, ruleId = rule.id)
    }

    fun startRuleFocus(context: Context, ruleId: String): Boolean {
        initialize(context)
        val rule = state.value.enabledRules.firstOrNull { it.id == ruleId } ?: return false
        if (rule.kind != RuleKind.SCHEDULE) return false
        startPlaceFocus(context, ruleId)
        return ruleId in state.value.activeRuleSessions || state.value.checkingPlace
    }

    /** D-52 on Android: a time-only rule needs no place and no location permission. */
    private fun startTimeOnlyFocus(context: Context, rule: FocusRule) {
        val current = state.value
        if (ruleStore.error.value) {
            mutableState.value = current.copy(message = R.string.engine_storage_error)
            return
        }
        if (rule.id in current.activeRuleSessions || quickFocusSession != null || current.intervalState != null) return
        if (!current.ruleEnabled || !current.connected) {
            mutableState.value = current.copy(message = R.string.engine_setup_needed)
            return
        }
        val wallNow = ZonedDateTime.now()
        if (!RulePolicy.scheduleActive(rule, wallNow)) {
            mutableState.value = current.copy(message = R.string.engine_outside_schedule)
            return
        }
        val packages = rule.packages - AppSelection.protectedPackages(context)
        if (packages.isEmpty()) {
            mutableState.value = current.copy(message = R.string.engine_setup_needed)
            return
        }
        invalidateChecks()
        val now = SystemClock.elapsedRealtime()
        val end = RulePolicy.scheduleEnd(rule, wallNow).toInstant().toEpochMilli()
        val duration = (end - wallNow.toInstant().toEpochMilli()).coerceAtLeast(1_000L)
        val session = FocusSession(packages.toSet(), now, now + duration, rule.lockMode)
        activeRuleWallEnds[rule.id] = end
        activeRuleDayKeys[rule.id] = FocusStatsStore.dayKey(wallNow.toLocalDate())
        suppressedAutoStartOccurrences.remove(rule.id)
        val nextSessions = current.activeRuleSessions + (rule.id to session)
        mutableState.value = projectSessionState(
            current.copy(
                activeRuleSessions = nextSessions,
                timeOnlySession = true,
                placeSession = false,
                checkingPlace = false,
                message = R.string.engine_started,
            ),
            now,
        )
        persistCurrentSessions(now, wallNow.toInstant().toEpochMilli())
        FunnelAnalytics.log(context, "focus_started")
        onChange?.invoke()
        notify(R.string.engine_started)
    }

    fun startPlaceMonitoring(context: Context, ruleId: String? = state.value.appliedRule?.id) {
        requestArrival(context, start = false, monitor = true, ruleId = ruleId)
    }

    /**
     * Stops place monitoring and any non-Deep-Lock active place session without ever calling stopInternal().
     * Quick Focus, interval cycles, unrelated rules, and Deep Lock sessions remain intact.
     */
    fun stopPlaceMonitoring(): Boolean {
        val current = state.value
        val placeRuleId = activePlaceRuleId
        val placeSession = placeRuleId?.let { current.activeRuleSessions[it] }
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val placeLocked = storageOk && placeSession?.lockMode == FocusLockMode.DEEP_LOCK &&
            placeSession.remaining(SystemClock.elapsedRealtime()) > 0L
        if (placeLocked) {
            return false
        }
        invalidateChecks()
        restoredPlaceNeedsReconnect = false
        context?.stopService(Intent(context, PlaceMonitor::class.java))
        val nextRuleSessions = if (placeRuleId != null && placeSession != null) {
            current.activeRuleSessions - placeRuleId
        } else {
            current.activeRuleSessions
        }
        val endedPlaceSession = placeRuleId != null && placeSession != null
        if (endedPlaceSession) {
            activeRuleWallEnds.remove(placeRuleId)
            activeRuleDayKeys.remove(placeRuleId)
        }
        activePlaceRuleId = null
        activePlaceSnapshot = null
        val nowElapsed = SystemClock.elapsedRealtime()
        mutableState.value = projectSessionState(
            current.copy(
                activeRuleSessions = nextRuleSessions,
                insidePlace = false,
                checkingPlace = false,
                observedAt = null,
                distanceMeters = null,
                accuracyMeters = null,
                placeSession = false,
                monitoringPlace = false,
                message = R.string.engine_monitor_stopped,
            ),
            nowElapsed,
        )
        persistCurrentSessions(nowElapsed)
        onChange?.invoke()
        if (endedPlaceSession) notify(R.string.engine_ended)
        return true
    }

    private fun requestArrival(
        context: Context,
        start: Boolean,
        monitor: Boolean = false,
        ruleId: String? = state.value.appliedRule?.id,
    ) {
        initialize(context)
        val current = state.value
        if (ruleStore.error.value) {
            mutableState.value = current.copy(message = R.string.engine_storage_error)
            return
        }
        val targetRule = ruleId?.let { id -> current.enabledRules.firstOrNull { it.id == id } } ?: current.appliedRule
        if (current.checkingPlace || (targetRule != null && targetRule.id in current.activeRuleSessions) || current.placeSession) return
        if (start && (quickFocusSession != null || current.intervalState != null)) return
        if (targetRule?.anywhere == true) return
        if (!current.ruleEnabled || targetRule == null || (start && !current.connected)) {
            mutableState.value = current.copy(message = R.string.engine_setup_needed)
            return
        }
        if (start) {
            val hasFullAccess = fullAccessProvider?.invoke() ?: true
            if (!ProAccessGate.canStartRule(hasFullAccess, targetRule)) {
                mutableState.value = current.copy(message = R.string.engine_setup_needed)
                return
            }
        }
        if (!PlaceMonitor.permissionReady(context)) {
            mutableState.value = current.copy(message = R.string.engine_location_needed)
            return
        }
        if (start && !RulePolicy.scheduleActive(targetRule)) {
            mutableState.value = current.copy(message = R.string.engine_outside_schedule)
            return
        }
        invalidateChecks()
        activePlaceRuleId = targetRule.id
        mutableState.value = current.copy(
            checkingPlace = true,
            monitoringPlace = monitor || current.monitoringPlace,
            message = R.string.engine_checking,
        )
        val token = generation
        if (start || monitor) {
            try {
                context.startForegroundService(
                    Intent(context, PlaceMonitor::class.java)
                        .putExtra("generation", token)
                        .putExtra("monitorOnly", !start),
                )
            } catch (_: RuntimeException) {
                locationFailure(token)
            }
        } else {
            cancelCheck = PlaceMonitor.requestFix(
                context,
                { location -> acceptLocation(location, token, false) },
                { locationFailure(token) },
            )
        }
    }

    internal fun acceptLocation(location: Location, token: Long, start: Boolean) {
        if (generation != token) return
        val current = state.value
        val rule = activePlaceRuleId?.let { id -> current.enabledRules.firstOrNull { it.id == id } }
            ?: current.appliedRule
        val targetLat = when {
            rule != null && !rule.anywhere -> rule.latitude
            activePlaceSnapshot != null && activePlaceSnapshot?.ruleId == activePlaceRuleId -> activePlaceSnapshot!!.placeLatitude
            else -> return
        }
        val targetLon = when {
            rule != null && !rule.anywhere -> rule.longitude
            activePlaceSnapshot != null && activePlaceSnapshot?.ruleId == activePlaceRuleId -> activePlaceSnapshot!!.placeLongitude
            else -> return
        }
        if (!current.ruleEnabled || (start && !current.checkingPlace)) return
        val now = SystemClock.elapsedRealtime()
        val age = now - location.elapsedRealtimeNanos / 1_000_000
        val distance = FloatArray(1)
        Location.distanceBetween(location.latitude, location.longitude, targetLat, targetLon, distance)
        val inside = RulePolicy.presence(distance[0].toDouble(), location.accuracy.toDouble(), age, current.insidePlace)
        if (!location.hasAccuracy() || inside == null) {
            if (current.placeSession && locationFailureTracker.recordFailure()) {
                locationFailure(token)
            }
            return
        }
        locationFailureTracker.reset()
        cancelCheck?.invoke()
        cancelCheck = null
        mutableState.value = current.copy(
            checkingPlace = false,
            insidePlace = inside,
            observedAt = now - age,
            distanceMeters = distance[0],
            accuracyMeters = location.accuracy,
            message = if (inside) R.string.engine_arrived else R.string.engine_outside_place,
        )
        if (inside && !current.insidePlace) notify(R.string.engine_arrived)
        if (!inside && current.insidePlace) notify(R.string.engine_left)
        if (!inside && current.placeSession) {
            finishPlaceFocus(R.string.engine_left)
            return
        }
        if (!start) return
        if (rule == null) return
        val wallNow = ZonedDateTime.now()
        if (!inside || !RulePolicy.scheduleActive(rule, wallNow) || !current.connected) {
            finishPlaceFocus(R.string.engine_not_ready)
            return
        }
        val packages = rule.packages - AppSelection.protectedPackages(context!!)
        if (packages.isEmpty()) {
            finishPlaceFocus(R.string.engine_setup_needed)
            return
        }
        val end = RulePolicy.scheduleEnd(rule, wallNow).toInstant().toEpochMilli()
        val duration = (end - wallNow.toInstant().toEpochMilli()).coerceAtLeast(1_000L)
        val session = FocusSession(packages.toSet(), now, now + duration, rule.lockMode)
        activeRuleWallEnds[rule.id] = end
        activeRuleDayKeys[rule.id] = FocusStatsStore.dayKey(wallNow.toLocalDate())
        activePlaceSnapshot = PersistedRuleSession(
            ruleId = rule.id,
            packages = packages.toSet(),
            wallStartMs = wallNow.toInstant().toEpochMilli(),
            wallEndMs = end,
            lockMode = rule.lockMode,
            dayKey = FocusStatsStore.dayKey(wallNow.toLocalDate()),
            isPlace = true,
            placeLatitude = rule.latitude,
            placeLongitude = rule.longitude,
            placeLabel = rule.placeLabel,
        )
        val nextSessions = state.value.activeRuleSessions + (rule.id to session)
        mutableState.value = projectSessionState(
            state.value.copy(
                activeRuleSessions = nextSessions,
                placeSession = true,
                timeOnlySession = false,
                message = R.string.engine_started,
            ),
            now,
        )
        persistCurrentSessions(now, wallNow.toInstant().toEpochMilli())
        context?.let { FunnelAnalytics.log(it, "focus_started") }
        onChange?.invoke()
        notify(R.string.engine_started)
    }

    private fun finishPlaceFocus(message: Int) {
        val current = state.value
        val placeRuleId = activePlaceRuleId ?: current.appliedRule?.id
        if (!current.monitoringPlace && current.activeRuleSessions.keys.all { it == placeRuleId } &&
            quickFocusSession == null && current.intervalState == null
        ) {
            stop(message)
            return
        }
        val wasActive = placeRuleId != null && placeRuleId in current.activeRuleSessions
        val nextSessions = if (placeRuleId != null) current.activeRuleSessions - placeRuleId else current.activeRuleSessions
        if (placeRuleId != null) {
            activeRuleWallEnds.remove(placeRuleId)
            activeRuleDayKeys.remove(placeRuleId)
        }
        if (!current.monitoringPlace) {
            invalidateChecks()
            activePlaceRuleId = null
            activePlaceSnapshot = null
            restoredPlaceNeedsReconnect = false
            context?.stopService(Intent(context, PlaceMonitor::class.java))
        }
        val now = SystemClock.elapsedRealtime()
        mutableState.value = projectSessionState(
            current.copy(
                activeRuleSessions = nextSessions,
                placeSession = false,
                checkingPlace = false,
                message = message,
            ),
            now,
        )
        persistCurrentSessions(now)
        onChange?.invoke()
        if (wasActive) notify(R.string.engine_ended)
    }

    internal fun locationFailure(token: Long) {
        if (generation == token) {
            val now = SystemClock.elapsedRealtime()
            val current = state.value
            val storageError = ::ruleStore.isInitialized && ruleStore.error.value
            val placeSession = activePlaceRuleId?.let { current.activeRuleSessions[it] }
            if (isPlaceSessionDeepLocked(placeSession, !storageError, now)) {
                if (current.message != R.string.engine_location_lost) {
                    mutableState.value = current.copy(message = R.string.engine_location_lost)
                }
                return
            }
            if (quickFocusSession == null && current.intervalState == null && current.activeRuleSessions.keys.all { it == activePlaceRuleId }) {
                stop(R.string.engine_location_lost)
            } else {
                finishPlaceFocus(R.string.engine_location_lost)
            }
        }
    }

    fun tick() {
        val now = SystemClock.elapsedRealtime()
        val wallNow = ZonedDateTime.now()
        val current = state.value

        if (::ruleStore.isInitialized && ruleStore.error.value &&
            (current.session != null || current.intervalState != null || current.activeRuleSessions.isNotEmpty() || current.monitoringPlace)
        ) {
            stop(R.string.engine_storage_error)
            return
        }

        fullAccessProvider?.let { provider ->
            val allowed = provider()
            if (lastPlanAccess != allowed || (!allowed && computePlanDowngrade(current.enabledRules).second.isNotEmpty()) ||
                (allowed && pausedByPlanLimitIds.isNotEmpty())
            ) {
                enforcePlanAccess(allowed)
            }
        }

        if (current.placeSession || current.monitoringPlace) {
            val missingPerm = context?.let { !PlaceMonitor.permissionReady(it) } == true
            val staleFix = !current.checkingPlace && current.observedAt?.let { now - it in 0..45_000 } != true
            if (missingPerm || (current.monitoringPlace && staleFix)) {
                val storageError = ::ruleStore.isInitialized && ruleStore.error.value
                if (!shouldStopPlaceOnLocationLoss(current, activePlaceRuleId, storageError, now, missingPerm)) {
                    // Fail-closed: Deep Lock place session stays armed until scheduled end even when GPS/permission drops.
                    val expectedMsg = if (missingPerm) R.string.engine_location_needed else R.string.engine_location_lost
                    if (missingPerm && current.monitoringPlace) {
                        context?.stopService(Intent(context, PlaceMonitor::class.java))
                        mutableState.value = current.copy(
                            monitoringPlace = false,
                            checkingPlace = false,
                            message = expectedMsg,
                        )
                    } else if (current.message != expectedMsg) {
                        mutableState.value = current.copy(message = expectedMsg)
                    }
                } else if (quickFocusSession == null && current.intervalState == null &&
                    current.activeRuleSessions.keys.all { it == activePlaceRuleId }
                ) {
                    stop(if (missingPerm) R.string.engine_location_needed else R.string.engine_location_lost)
                    return
                } else {
                    finishPlaceFocus(if (missingPerm) R.string.engine_location_needed else R.string.engine_location_lost)
                }
            }
        }

        reconcileRulesAndIntervals(now, wallNow)
        if (context != null && state.value.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT }) {
            reconcileOpenCountsAsync(context!!, now, wallNow, force = false)
        }
    }

    private fun reconcileOpenCountsAsync(
        ctx: Context,
        nowElapsed: Long,
        wallNow: ZonedDateTime,
        force: Boolean = false,
    ) {
        val openRules = state.value.enabledRules.filter { it.kind == RuleKind.OPEN_LIMIT }
        if (openRules.isEmpty() || !UsageLimitTracker.hasUsageAccess(ctx)) return
        if (!force && nowElapsed - lastOpenCountReconcileElapsed < 5_000L) return
        if (openCountReconcileInFlight.compareAndSet(false, true)) {
            lastOpenCountReconcileElapsed = nowElapsed
            val nowWallMs = wallNow.toInstant().toEpochMilli()
            val zone = wallNow.zone
            ioScope.launch {
                val updated = runCatching {
                    OpenCountTracker.reconcileWithUsageStats(ctx, openRules, nowWallMs, zone)
                }.getOrDefault(false)
                mainHandler.post {
                    openCountReconcileInFlight.set(false)
                    if (updated) {
                        val current = state.value
                        val freshWall = ZonedDateTime.now()
                        val freshElapsed = SystemClock.elapsedRealtime()
                        val snapshots = computeOpenCountSnapshots(ctx, current.enabledRules, freshWall)
                        mutableState.value = projectSessionState(
                            current.copy(
                                openCountSnapshots = snapshots,
                                openCountVersion = current.openCountVersion + 1L,
                            ),
                            freshElapsed,
                        )
                        onChange?.invoke()
                    }
                }
            }
        }
    }

    private fun refreshDailyUsage(
        ctx: Context,
        nowElapsed: Long,
        wallNow: ZonedDateTime,
        force: Boolean = false,
    ): Map<String, Long> {
        val limitRules = state.value.enabledRules.filter { it.kind == RuleKind.DAILY_LIMIT }
        if (limitRules.isEmpty()) return emptyMap()
        val usageAccess = UsageLimitTracker.hasUsageAccess(ctx)
        val todayKey = FocusStatsStore.dayKey(wallNow.toLocalDate())
        if (!force && lastUsageDayKey == todayKey &&
            nowElapsed - lastUsagePollElapsed < 5_000L && state.value.dailyUsageSeconds.isNotEmpty()
        ) {
            return state.value.dailyUsageSeconds
        }
        if (usageRefreshInFlight.compareAndSet(false, true)) {
            lastUsagePollElapsed = nowElapsed
            lastUsageDayKey = todayKey
            val snapshotRules = limitRules.map { it.id to it.packages }
            ioScope.launch {
                val computed = runCatching {
                    snapshotRules.associate { (id, pkgs) ->
                        id to UsageLimitTracker.measureTodaySeconds(ctx, pkgs, nowElapsed, wallNow)
                    }
                }.getOrNull()
                mainHandler.post {
                    usageRefreshInFlight.set(false)
                    if (computed != null) {
                        val current = state.value
                        if (computed != current.dailyUsageSeconds || usageAccess != current.hasUsageAccess) {
                            mutableState.value = current.copy(dailyUsageSeconds = computed, hasUsageAccess = usageAccess)
                            reconcileRulesAndIntervals(SystemClock.elapsedRealtime(), ZonedDateTime.now())
                        }
                    }
                }
            }
        }
        return state.value.dailyUsageSeconds
    }

    private fun reconcileRulesAndIntervals(nowElapsed: Long, wallNow: ZonedDateTime) {
        val ctx = context
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        val today = wallNow.toLocalDate()
        val todayKey = FocusStatsStore.dayKey(today)

        val nextRuleSessions = current.activeRuleSessions.toMutableMap()
        var sessionEndedNaturally = false
        var placeCompleted = false
        var anyNotificationNeeded = false
        var latestMessage = current.message

        // 1. Complete or expire existing rule sessions.
        for ((ruleId, ruleSession) in current.activeRuleSessions.entries.toList()) {
            val rule = current.enabledRules.firstOrNull { it.id == ruleId }
            val expiredByTime = ruleSession.remaining(nowElapsed) == 0L
            // Monotonic clock guards active Deep Lock sessions from wall-clock-forward bypass within the same boot.
            val scheduleEnded = rule?.kind == RuleKind.SCHEDULE &&
                ruleSession.lockMode != FocusLockMode.DEEP_LOCK && (
                    !RulePolicy.scheduleActive(rule, wallNow) ||
                        (activeRuleWallEnds[ruleId]?.let { nowWallMs >= it } == true)
                    )
            val dailyReset = rule?.kind == RuleKind.DAILY_LIMIT && (
                activeRuleDayKeys[ruleId] != todayKey ||
                    !RulePolicy.dayOn(rule.days, wallNow.dayOfWeek)
                )
            if (rule == null || expiredByTime || scheduleEnded || dailyReset) {
                if (rule != null && rule.kind == RuleKind.SCHEDULE && (expiredByTime || scheduleEnded)) {
                    recordCompletedSession(ctx, "rule-$ruleId|${ruleSession.startedAt}|${ruleSession.endsAt}", ruleSession, nowElapsed)
                    sessionEndedNaturally = true
                }
                nextRuleSessions.remove(ruleId)
                activeRuleWallEnds.remove(ruleId)
                activeRuleDayKeys.remove(ruleId)
                if (activePlaceRuleId == ruleId) placeCompleted = true
                anyNotificationNeeded = true
            }
        }

        // 2. Refresh daily usage & trigger DAILY_LIMIT or autoStart SCHEDULE rules when connected.
        val usageMap = if (ctx != null && current.enabledRules.any { it.kind == RuleKind.DAILY_LIMIT }) {
            refreshDailyUsage(ctx, nowElapsed, wallNow)
        } else {
            emptyMap()
        }

        if (current.connected && storageOk) {
            val hasFullAccess = fullAccessProvider?.invoke() ?: true
            val protected = ctx?.let { AppSelection.protectedPackages(it) } ?: emptySet()
            val tomorrowStartMs = today.plusDays(1).atStartOfDay(wallNow.zone).toInstant().toEpochMilli()
            val millisToMidnight = (tomorrowStartMs - nowWallMs).coerceAtLeast(60_000L)

            for (rule in current.enabledRules) {
                if (rule.id in nextRuleSessions) continue
                if (!ProAccessGate.canStartRule(hasFullAccess, rule)) continue
                val safe = rule.packages - protected
                if (safe.isEmpty()) continue
                when (rule.kind) {
                    RuleKind.DAILY_LIMIT -> {
                        val dayOn = RulePolicy.dayOn(rule.days, wallNow.dayOfWeek)
                        val usedSec = usageMap[rule.id] ?: 0L
                        val limitSec = rule.effectiveDailyLimitMinutes * 60L
                        if (dayOn && usedSec >= limitSec && suppressedDailyLimitDay[rule.id] != todayKey) {
                            nextRuleSessions[rule.id] = FocusSession(
                                packages = safe.toSet(),
                                startedAt = nowElapsed,
                                endsAt = nowElapsed + millisToMidnight,
                                lockMode = rule.lockMode,
                            )
                            activeRuleWallEnds[rule.id] = tomorrowStartMs
                            activeRuleDayKeys[rule.id] = todayKey
                            anyNotificationNeeded = true
                        }
                    }
                    RuleKind.SCHEDULE -> {
                        if (rule.isAutoStartSchedule && RulePolicy.scheduleActive(rule, wallNow)) {
                            val occStart = RulePolicy.scheduleOccurrenceStart(rule, wallNow)?.toInstant()?.toEpochMilli()
                            if (occStart != null && suppressedAutoStartOccurrences[rule.id] != occStart) {
                                val endWall = RulePolicy.scheduleEnd(rule, wallNow).toInstant().toEpochMilli()
                                val duration = (endWall - nowWallMs).coerceAtLeast(1_000L)
                                nextRuleSessions[rule.id] = FocusSession(
                                    packages = safe.toSet(),
                                    startedAt = nowElapsed,
                                    endsAt = nowElapsed + duration,
                                    lockMode = rule.lockMode,
                                )
                                activeRuleWallEnds[rule.id] = endWall
                                activeRuleDayKeys[rule.id] = todayKey
                                anyNotificationNeeded = true
                            }
                        }
                    }
                    RuleKind.OPEN_LIMIT -> {
                        // Evaluated per-package in onForegroundPackage so exhausting one app never blocks others.
                    }
                }
            }
        }

        // 3. Advance Quick Focus single session.
        quickFocusSession?.let { quick ->
            if (quick.remaining(nowElapsed) == 0L) {
                recordCompletedSession(ctx, "quick|${quick.startedAt}|${quick.endsAt}", quick, nowElapsed)
                quickFocusSession = null
                sessionEndedNaturally = true
                anyNotificationNeeded = true
            }
        }

        // 4. Advance Interval Focus state machine.
        var nextInterval = current.intervalState
        var intervalEndedNaturally = false
        if (nextInterval != null) {
            val prevPhase = nextInterval.phase
            val (advanced, completedRounds) = nextInterval.advance(nowElapsed)
            for (round in completedRounds) {
                if (ctx != null) {
                    FocusStatsStore.recordCompletedSession(
                        context = ctx,
                        sessionKey = "interval|${nextInterval.cycleId}|r$round",
                        minutes = nextInterval.preset.focusMinutes,
                    )
                    RoomHabitatStore.awardCompletedSession(ctx, "interval|${nextInterval.cycleId}|r$round")
                }
            }
            if (completedRounds.isNotEmpty() && ctx != null) refreshStats(ctx)
            if (advanced == null) {
                sessionEndedNaturally = true
                intervalEndedNaturally = true
                anyNotificationNeeded = true
                notify(R.string.session_finished)
            } else if (prevPhase != advanced.phase) {
                anyNotificationNeeded = true
                notify(if (advanced.phase == IntervalPhase.REST) R.string.engine_ended else R.string.engine_started)
            }
            nextInterval = advanced
        }

        if (sessionEndedNaturally) {
            latestMessage = R.string.session_finished
            if (nextInterval == null && !intervalEndedNaturally) notify(R.string.engine_ended)
        }

        if (placeCompleted) {
            if (!current.monitoringPlace) {
                invalidateChecks()
                activePlaceRuleId = null
                ctx?.stopService(Intent(ctx, PlaceMonitor::class.java))
            }
        }

        val openSnapshots = if (ctx != null && state.value.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT }) {
            computeOpenCountSnapshots(ctx, state.value.enabledRules, wallNow)
        } else {
            emptyMap()
        }
        val updatedState = state.value.copy(
            activeRuleSessions = nextRuleSessions,
            intervalState = nextInterval,
            dailyUsageSeconds = usageMap,
            openCountSnapshots = openSnapshots,
            quickSession = quickFocusSession != null,
            placeSession = if (placeCompleted) false else state.value.placeSession,
            timeOnlySession = nextRuleSessions.keys.any { id ->
                state.value.enabledRules.firstOrNull { it.id == id }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
            },
            message = latestMessage,
        )
        val projected = projectSessionState(updatedState, nowElapsed)
        val changed = projected != state.value
        val sessionsChanged = projected.activeRuleSessions != state.value.activeRuleSessions ||
            projected.intervalState != state.value.intervalState ||
            projected.quickSession != state.value.quickSession
        mutableState.value = projected
        if (sessionsChanged) persistCurrentSessions(nowElapsed, nowWallMs)
        if (changed && anyNotificationNeeded) onChange?.invoke()
    }

    private fun projectSessionState(base: FocusState, nowElapsed: Long): FocusState {
        val quickOrInterval = quickFocusSession ?: base.intervalState?.toFocusSession()
        val primaryRule = if (quickOrInterval == null) {
            pickPrimaryRuleEntry(base.activeRuleSessions, base.appliedRule?.id, nowElapsed)
        } else {
            null
        }
        val projectedSession: FocusSession? = quickOrInterval ?: primaryRule?.second

        val projectedRemaining: Long = when {
            quickFocusSession != null -> quickFocusSession!!.remaining(nowElapsed)
            base.intervalState != null -> base.intervalState.remaining(nowElapsed)
            projectedSession != null -> projectedSession.remaining(nowElapsed)
            else -> 0L
        }
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val wallNow = ZonedDateTime.now()
        val deepLockActive = storageOk && (
            quickFocusSession?.let { it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(nowElapsed) > 0L } == true ||
                base.intervalState?.let { it.isBlocking && it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(nowElapsed) > 0L } == true ||
                base.activeRuleSessions.values.any { it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(nowElapsed) > 0L } ||
                base.enabledRules.any { isOpenLimitRuleDeepLocked(it, base.enabledRules, wallNow, nowElapsed) }
            )

        return base.copy(
            session = projectedSession,
            remaining = projectedRemaining,
            primaryRuleId = primaryRule?.first,
            deepLockActive = deepLockActive,
            hasDeepLockWithoutAccessibility = deepLockActive && !base.connected,
            pausedByPlanLimitIds = pausedByPlanLimitIds.toSet(),
        )
    }

    private fun pickPrimaryRuleEntry(
        ruleSessions: Map<String, FocusSession>,
        preferredId: String?,
        nowElapsed: Long,
    ): Pair<String, FocusSession>? {
        if (ruleSessions.isEmpty()) return null
        preferredId?.let { id ->
            ruleSessions[id]?.takeIf { it.remaining(nowElapsed) > 0L }?.let { return id to it }
        }
        return ruleSessions.entries
            .filter { it.value.remaining(nowElapsed) > 0L }
            .maxWithOrNull(compareBy<Map.Entry<String, FocusSession>> { lockPriority(it.value.lockMode) }.thenBy { it.value.remaining(nowElapsed) })
            ?.let { it.key to it.value }
    }

    private fun recordCompletedSession(
        ctx: Context?,
        key: String,
        session: FocusSession,
        nowElapsed: Long,
    ) {
        if (ctx == null) return
        val elapsedMillis = (nowElapsed - session.startedAt).coerceAtLeast(60_000L)
        val minutes = ((elapsedMillis + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
        FocusStatsStore.recordCompletedSession(ctx, key, minutes)
        RoomHabitatStore.awardCompletedSession(ctx, key)
        refreshStats(ctx)
    }

    private fun refreshStats(ctx: Context) {
        val snap = FocusStatsStore.snapshot(ctx)
        mutableStats.value = snap
        mutableInsights.value = FocusStatsStore.insightsSnapshot(ctx)
        RoomHabitatStore.syncDailyAndStreakRewards(
            context = ctx,
            hasEnabledRules = state.value.enabledRules.isNotEmpty(),
            statsSnapshot = snap,
        )
    }

    fun onForegroundPackage(
        packageName: String,
        imePackages: Set<String> = emptySet(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        wallNow: ZonedDateTime = ZonedDateTime.now(),
    ): BlockingMatch? {
        val ctx = context ?: return null
        val current = state.value
        val storageError = ::ruleStore.isInitialized && ruleStore.error.value
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        val engine = OpenCountTracker.engine(ctx)
        val isTransient = engine.isTransientOverlay(packageName, imePackages)

        if (!isTransient) {
            activeOpenLimitBlocks.keys.toList().forEach { activeOpenLimitBlocks.remove(it) }
        }

        // Priority 1: Schedule, Daily Limit, Quick Focus, and Interval always enforce first.
        val existingMatch = blockingMatchFor(packageName, nowElapsed, includeOpenLimit = false)
        if (existingMatch != null) {
            if (!isTransient) {
                engine.clearActiveVisit(forPackage = packageName, nowElapsedMs = nowElapsed)
            }
            return existingMatch
        }

        val activeOpenRules = current.enabledRules.filter { it.kind == RuleKind.OPEN_LIMIT }
        if (!current.connected || storageError || activeOpenRules.isEmpty()) {
            return null
        }

        val effectiveNow = OpenCountTracker.effectiveNowMs(ctx, nowWallMs)
        suppressedOpenLimitUntil.entries.removeAll { (_, until) -> effectiveNow >= until }
        val hasFullAccess = fullAccessProvider?.invoke() ?: true

        val eligibleRules = activeOpenRules.filter { rule ->
            if (!ProAccessGate.canStartRule(hasFullAccess, rule)) return@filter false
            if (rule.lockMode == FocusLockMode.DEEP_LOCK) return@filter true
            val until = suppressedOpenLimitUntil[rule.id to packageName] ?: return@filter true
            effectiveNow >= until
        }

        val protected = AppSelection.protectedPackages(ctx)
        val decision = OpenCountTracker.evaluateForeground(
            context = ctx,
            packageName = packageName,
            activeOpenLimitRules = eligibleRules,
            nowWallMs = nowWallMs,
            dayOfWeek = wallNow.dayOfWeek,
            imePackages = imePackages,
            protectedPackages = protected,
            nowElapsedMs = nowElapsed,
        )
        if (decision.kind == OpenEntryDecisionKind.UNTRACKED) {
            return null
        }

        val updatedSnapshots = computeOpenCountSnapshots(ctx, current.enabledRules, wallNow)
        val nextVersion = current.openCountVersion + 1L
        if (decision.kind == OpenEntryDecisionKind.BLOCKED) {
            val effectiveAfter = OpenCountTracker.effectiveNowMs(ctx, nowWallMs)
            val remaining = ((decision.nextResetAtWallMs ?: effectiveAfter) - effectiveAfter).coerceAtLeast(1_000L)
            val match = BlockingMatch(
                packageName = packageName,
                lockMode = decision.lockMode,
                remainingMillis = remaining,
                reason = BlockReason.OPEN_LIMIT,
                sourceLabel = decision.ruleName,
                ruleId = decision.ruleId,
                openUsed = decision.used,
                openLimit = decision.limit,
                nextResetAtWallMs = decision.nextResetAtWallMs,
            )
            activeOpenLimitBlocks[packageName] = ActiveOpenLimitBlock(
                match = match,
                blockedUntilElapsedMs = nowElapsed + remaining,
            )
            mutableState.value = projectSessionState(
                current.copy(openCountSnapshots = updatedSnapshots, openCountVersion = nextVersion),
                nowElapsed,
            )
            onChange?.invoke()
            return match
        }

        mutableState.value = projectSessionState(
            current.copy(openCountSnapshots = updatedSnapshots, openCountVersion = nextVersion),
            nowElapsed,
        )
        return null
    }

    fun blockingMatchFor(
        packageName: String,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        includeOpenLimit: Boolean = true,
    ): BlockingMatch? {
        val current = state.value
        val storageError = ::ruleStore.isInitialized && ruleStore.error.value
        val protected = context?.let { AppSelection.protectedPackages(it) } ?: emptySet()
        val rulePairs = current.activeRuleSessions.map { (id, session) ->
            current.enabledRules.firstOrNull { it.id == id } to session
        }
        val existing = resolveBlockingMatch(
            packageName = packageName,
            nowElapsed = nowElapsed,
            protectedPackages = protected,
            connected = current.connected,
            storageError = storageError,
            quickOrInterval = quickFocusSession ?: current.intervalState?.toFocusSession(),
            ruleSessions = rulePairs,
        )
        if (existing != null || !includeOpenLimit) return existing
        if (!current.connected || storageError || packageName.isBlank() || packageName in protected) return null
        val block = activeOpenLimitBlocks[packageName]
        if (block != null) {
            val wallNowMs = context?.let { OpenCountTracker.effectiveNowMs(it, System.currentTimeMillis()) }
                ?: System.currentTimeMillis()
            val wallRemaining = ((block.match.nextResetAtWallMs ?: wallNowMs) - wallNowMs).coerceAtLeast(0L)
            val monoRemaining = if (block.match.lockMode == FocusLockMode.DEEP_LOCK) {
                (block.blockedUntilElapsedMs - nowElapsed).coerceAtLeast(0L)
            } else {
                0L
            }
            val remaining = maxOf(wallRemaining, monoRemaining)
            if (remaining > 0L) {
                return block.match.copy(remainingMillis = remaining)
            }
            activeOpenLimitBlocks.remove(packageName)
        }
        return openCountLockMatchFor(packageName)
    }

    internal fun openCountLockMatchFor(
        packageName: String,
        wallNow: ZonedDateTime = ZonedDateTime.now(),
    ): BlockingMatch? {
        val ctx = context ?: return null
        val current = state.value
        val storageError = ::ruleStore.isInitialized && ruleStore.error.value
        val protected = AppSelection.protectedPackages(ctx)
        if (!current.connected || storageError || packageName.isBlank() || packageName in protected) return null
        val engine = OpenCountTracker.engine(ctx)
        val nowWallMs = wallNow.toInstant().toEpochMilli()
        val effectiveNow = OpenCountTracker.effectiveNowMs(ctx, nowWallMs)
        val hasFullAccess = fullAccessProvider?.invoke() ?: true
        val matchingRules = current.enabledRules.filter { rule ->
            rule.kind == RuleKind.OPEN_LIMIT &&
                RulePolicy.dayOn(rule.days, wallNow.dayOfWeek) &&
                packageName in rule.packages &&
                ProAccessGate.canStartRule(hasFullAccess, rule) &&
                (rule.lockMode == FocusLockMode.DEEP_LOCK || (suppressedOpenLimitUntil[rule.id to packageName] ?: 0L) <= effectiveNow)
        }
        if (matchingRules.isEmpty()) return null
        val limit = matchingRules.minOf { it.openLimitFor(packageName) }
        val winningRule = matchingRules.maxWithOrNull(
            compareBy<FocusRule> { lockPriority(it.lockMode) }
                .thenBy { -it.openLimitFor(packageName) },
        ) ?: return null
        val snap = OpenCountTracker.snapshot(ctx, packageName, limit, nowWallMs)
        return resolveOpenCountLockMatch(
            packageName = packageName,
            snapshot = snap,
            winningRule = winningRule,
            effectiveNowWallMs = effectiveNow,
            activePackage = engine.currentActivePackage(),
            connected = current.connected,
            storageError = storageError,
            protectedPackages = protected,
        )
    }

    internal fun resolveOpenCountLockMatch(
        packageName: String,
        snapshot: OpenCountSnapshot,
        winningRule: FocusRule,
        effectiveNowWallMs: Long,
        activePackage: String?,
        connected: Boolean,
        storageError: Boolean,
        protectedPackages: Set<String>,
    ): BlockingMatch? {
        if (!connected || storageError || packageName.isBlank() || packageName in protectedPackages) return null
        if (!snapshot.locked) return null
        if (activePackage == packageName) return null
        val remaining = ((snapshot.nextResetAtWallMs ?: effectiveNowWallMs) - effectiveNowWallMs).coerceAtLeast(1_000L)
        return BlockingMatch(
            packageName = packageName,
            lockMode = winningRule.lockMode,
            remainingMillis = remaining,
            reason = BlockReason.OPEN_LIMIT,
            sourceLabel = winningRule.name,
            ruleId = winningRule.id,
            openUsed = snapshot.used,
            openLimit = snapshot.limit,
            nextResetAtWallMs = snapshot.nextResetAtWallMs,
        )
    }

    internal fun resolveBlockingMatch(
        packageName: String,
        nowElapsed: Long,
        protectedPackages: Set<String>,
        connected: Boolean,
        storageError: Boolean,
        quickOrInterval: FocusSession?,
        ruleSessions: List<Pair<FocusRule?, FocusSession>>,
    ): BlockingMatch? {
        if (!connected || storageError || packageName.isBlank() || packageName in protectedPackages) return null

        val matches = mutableListOf<BlockingMatch>()
        if (quickOrInterval != null && quickOrInterval.blocks(packageName, nowElapsed, protectedPackages)) {
            matches.add(
                BlockingMatch(
                    packageName = packageName,
                    lockMode = quickOrInterval.lockMode,
                    remainingMillis = quickOrInterval.remaining(nowElapsed),
                    reason = BlockReason.FOCUS_SESSION,
                ),
            )
        }
        for ((rule, session) in ruleSessions) {
            if (session.blocks(packageName, nowElapsed, protectedPackages)) {
                matches.add(
                    BlockingMatch(
                        packageName = packageName,
                        lockMode = session.lockMode,
                        remainingMillis = session.remaining(nowElapsed),
                        reason = if (rule?.kind == RuleKind.DAILY_LIMIT) BlockReason.DAILY_LIMIT else BlockReason.FOCUS_SESSION,
                        sourceLabel = rule?.name,
                        ruleId = rule?.id,
                    ),
                )
            }
        }
        if (matches.isEmpty()) return null
        return matches.maxWithOrNull(
            compareBy<BlockingMatch> { lockPriority(it.lockMode) }
                .thenBy { if (it.reason == BlockReason.FOCUS_SESSION) 1 else 0 }
                .thenBy { it.remainingMillis },
        )
    }

    internal fun lockPriority(mode: FocusLockMode): Int = when (mode) {
        FocusLockMode.DEEP_LOCK -> 2
        FocusLockMode.COOLDOWN -> 1
        FocusLockMode.FLEXIBLE -> 0
    }

    private fun notify(message: Int) {
        if (notificationsEnabled.value) context?.let { EngineNotifications.send(it, message) }
    }

    private const val PREF_PAUSED_BY_PLAN = "paused_by_plan_limit_ids"
}
