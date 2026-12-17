package com.exchip.offzone

import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import java.time.ZonedDateTime

enum class BlockReason {
    FOCUS_SESSION,
    DAILY_LIMIT,
}

data class BlockingMatch(
    val packageName: String,
    val lockMode: FocusLockMode,
    val remainingMillis: Long,
    val reason: BlockReason,
    val sourceLabel: String? = null,
    val ruleId: String? = null,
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
    private var cancelCheck: (() -> Unit)? = null

    private var quickFocusSession: FocusSession? = null
    private var activeRuleWallEnds: MutableMap<String, Long> = mutableMapOf()
    private var activeRuleDayKeys: MutableMap<String, String> = mutableMapOf()
    private var activePlaceRuleId: String? = null
    private var suppressedAutoStartOccurrences: MutableMap<String, Long> = mutableMapOf()
    private var suppressedDailyLimitDay: MutableMap<String, String> = mutableMapOf()
    private var lastUsagePollElapsed = Long.MIN_VALUE
    private var lastUsageDayKey: String? = null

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
        mutableNotifications.value = AppSelection.preferences(appContext).getBoolean("zoneNotifications", false)
        refreshStats(appContext)
        val usageAccess = UsageLimitTracker.hasUsageAccess(appContext)
        // Applied configuration survives; intent to block never survives process death/reboot.
        runCatching { ruleStore.appliedList() }.onSuccess { enabled ->
            mutableState.value = state.value.copy(
                enabledRules = enabled,
                appliedRule = enabled.firstOrNull(),
                ruleEnabled = enabled.isNotEmpty(),
                hasUsageAccess = usageAccess,
            )
        }.onFailure {
            mutableState.value = state.value.copy(
                message = R.string.engine_storage_error,
                hasUsageAccess = usageAccess,
            )
        }
    }

    fun quickLockMode(context: Context): FocusLockMode {
        val raw = AppSelection.preferences(context).getString("quickLockMode", null)
        return if (raw == null) FocusLockMode.DEEP_LOCK else FocusLockMode.fromWire(raw)
    }

    fun setQuickLockMode(context: Context, mode: FocusLockMode) {
        AppSelection.preferences(context).edit { putString("quickLockMode", mode.wire) }
    }

    fun isActiveDeepLock(): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!current.connected || !storageOk) return false
        val now = SystemClock.elapsedRealtime()
        if (quickFocusSession?.let { it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(now) > 0L } == true) {
            return true
        }
        if (current.intervalState?.let { it.isBlocking && it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(now) > 0L } == true) {
            return true
        }
        return current.activeRuleSessions.values.any {
            it.lockMode == FocusLockMode.DEEP_LOCK && it.remaining(now) > 0L
        }
    }

    fun isRuleLocked(id: String): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (!current.connected || !storageOk) return false
        val ruleSession = current.activeRuleSessions[id] ?: return false
        return ruleSession.lockMode == FocusLockMode.DEEP_LOCK &&
            ruleSession.remaining(SystemClock.elapsedRealtime()) > 0L
    }

    fun needsBackgroundTicker(): Boolean {
        val current = state.value
        if (!current.connected) return false
        return current.session != null ||
            current.intervalState != null ||
            current.activeRuleSessions.isNotEmpty() ||
            current.enabledRules.any { it.kind == RuleKind.DAILY_LIMIT || it.isAutoStartSchedule }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        context?.let { AppSelection.preferences(it).edit { putBoolean("zoneNotifications", enabled) } }
        mutableNotifications.value = enabled
        if (!enabled) context?.getSystemService(android.app.NotificationManager::class.java)?.cancel(EngineNotifications.EVENT_ID)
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
    }

    fun connect() {
        val current = state.value
        val notice = when {
            current.session != null || current.intervalState != null ||
                current.activeRuleSessions.isNotEmpty() || current.monitoringPlace || current.checkingPlace -> R.string.service_stopped
            current.message in setOf(
                R.string.service_stopped, R.string.blocking_error,
                R.string.engine_storage_error, R.string.engine_location_lost, R.string.engine_location_needed,
                R.string.engine_setup_needed, R.string.engine_not_ready,
            ) -> current.message
            else -> R.string.engine_reconnected
        }
        stopInternal(notice)
        val usageAccess = context?.let { UsageLimitTracker.hasUsageAccess(it) } ?: current.hasUsageAccess
        mutableState.value = state.value.copy(connected = true, hasUsageAccess = usageAccess)
    }

    fun disconnect() {
        stopInternal(R.string.service_stopped)
        mutableState.value = state.value.copy(connected = false)
        onChange = null
    }

    fun enableRule(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        val rule = ruleStore.rules.value.firstOrNull { it.id == id } ?: return false
        val currentEnabled = state.value.enabledRules
        val existingIndex = currentEnabled.indexOfFirst { it.id == id }
        if (existingIndex >= 0) {
            return if (currentEnabled[existingIndex] == rule) true else applyRuleChanges(id)
        }
        if (currentEnabled.size >= RulePolicy.MAX_ENABLED_RULES) return false
        val updated = currentEnabled + rule
        if (!ruleStore.applyList(updated)) return false
        suppressedAutoStartOccurrences.remove(id)
        suppressedDailyLimitDay.remove(id)
        mutableState.value = state.value.copy(
            enabledRules = updated,
            appliedRule = updated.firstOrNull(),
            ruleEnabled = updated.isNotEmpty(),
            message = R.string.engine_rule_ready,
        )
        lastUsagePollElapsed = Long.MIN_VALUE
        reconcileRulesAndIntervals(SystemClock.elapsedRealtime(), ZonedDateTime.now())
        onChange?.invoke()
        return true
    }

    fun disableRule(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        if (isRuleLocked(id)) return false
        val current = state.value
        val updatedEnabled = current.enabledRules.filterNot { it.id == id }
        if (!ruleStore.applyList(updatedEnabled)) return false

        val nextRuleSessions = current.activeRuleSessions.toMutableMap().apply { remove(id) }
        activeRuleWallEnds.remove(id)
        activeRuleDayKeys.remove(id)
        suppressedAutoStartOccurrences.remove(id)
        suppressedDailyLimitDay.remove(id)

        val wasPlaceTarget = activePlaceRuleId == id
        var nextState = current.copy(
            enabledRules = updatedEnabled,
            appliedRule = updatedEnabled.firstOrNull(),
            ruleEnabled = updatedEnabled.isNotEmpty(),
            activeRuleSessions = nextRuleSessions,
            dailyUsageSeconds = current.dailyUsageSeconds - id,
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
        val wasPlaceTarget = activePlaceRuleId == id
        var nextState = current.copy(
            enabledRules = updated,
            appliedRule = updated.firstOrNull(),
            ruleEnabled = updated.isNotEmpty(),
            activeRuleSessions = nextRuleSessions,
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
        mutableState.value = projectSessionState(nextState, SystemClock.elapsedRealtime())
        lastUsagePollElapsed = Long.MIN_VALUE
        reconcileRulesAndIntervals(SystemClock.elapsedRealtime(), ZonedDateTime.now())
        onChange?.invoke()
        return true
    }

    fun activateRule(id: String): Boolean {
        if (!::ruleStore.isInitialized || ruleStore.error.value) return false
        if (isActiveDeepLock()) return false
        val rule = ruleStore.rules.value.firstOrNull { it.id == id } ?: return false
        val updated = listOf(rule)
        if (!ruleStore.applyList(updated)) return false
        stopInternal(null)
        suppressedAutoStartOccurrences.clear()
        suppressedDailyLimitDay.clear()
        mutableState.value = state.value.copy(
            enabledRules = updated,
            appliedRule = rule,
            ruleEnabled = true,
            message = R.string.engine_rule_ready,
        )
        onChange?.invoke()
        return true
    }

    fun pauseRule() {
        stopInternal(R.string.engine_paused)
        val saved = !::ruleStore.isInitialized || ruleStore.applyList(emptyList())
        suppressedAutoStartOccurrences.clear()
        suppressedDailyLimitDay.clear()
        mutableState.value = state.value.copy(
            enabledRules = emptyList(),
            ruleEnabled = false,
            appliedRule = null,
            activeRuleSessions = emptyMap(),
            dailyUsageSeconds = emptyMap(),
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
        val resolvedLockMode = lockMode ?: context?.let { quickLockMode(it) } ?: FocusLockMode.DEEP_LOCK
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
        val resolvedLockMode = lockMode ?: context?.let { quickLockMode(it) } ?: FocusLockMode.DEEP_LOCK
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
        onChange?.invoke()
        notify(R.string.engine_started)
        return true
    }

    fun endIntervalCycle(countEarlyExit: Boolean = true): Boolean {
        val current = state.value
        val cycle = current.intervalState ?: return false
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (cycle.isBlocking && cycle.lockMode == FocusLockMode.DEEP_LOCK && current.connected && storageOk) {
            return false
        }
        if (countEarlyExit && cycle.phase == IntervalPhase.FOCUS) {
            context?.let {
                FocusStatsStore.recordEarlyExit(it)
                refreshStats(it)
            }
        }
        val now = SystemClock.elapsedRealtime()
        mutableState.value = projectSessionState(
            current.copy(intervalState = null, message = R.string.access_restored),
            now,
        )
        onChange?.invoke()
        notify(R.string.engine_ended)
        return true
    }

    internal fun startTimedForTest(packages: Set<String>, durationMillis: Long): Boolean {
        val current = state.value
        if (!current.connected || quickFocusSession != null || current.intervalState != null ||
            packages.isEmpty() || durationMillis <= 0L
        ) return false
        val safe = context?.let { packages - AppSelection.protectedPackages(it) } ?: packages
        if (safe.isEmpty()) return false
        stopInternal(null)
        val now = SystemClock.elapsedRealtime()
        val session = FocusSession(safe.toSet(), now, now + durationMillis)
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

    /** Restores only Quick Focus when it is not under strict Deep Lock, leaving concurrent rules untouched. */
    fun restoreQuickFocusByUser(): Boolean {
        val current = state.value
        val quick = quickFocusSession ?: return false
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (current.connected && storageOk && quick.lockMode == FocusLockMode.DEEP_LOCK) return false
        context?.let {
            FocusStatsStore.recordEarlyExit(it)
            refreshStats(it)
        }
        quickFocusSession = null
        val nowElapsed = SystemClock.elapsedRealtime()
        mutableState.value = projectSessionState(
            current.copy(quickSession = false, message = R.string.access_restored),
            nowElapsed,
        )
        onChange?.invoke()
        notify(R.string.engine_ended)
        return true
    }

    /** Handles PlaceMonitor notification action without disrupting unrelated Deep Lock or Cooldown sessions. */
    fun stopPlaceMonitoringFromNotification() {
        val current = state.value
        val placeRuleId = activePlaceRuleId
        val placeSession = placeRuleId?.let { current.activeRuleSessions[it] }
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val strictEnforcement = current.connected && storageOk
        val canEndPlaceSession = placeSession != null && !(strictEnforcement && placeSession.lockMode != FocusLockMode.FLEXIBLE)
        if (canEndPlaceSession && placeRuleId != null) {
            restoreRuleByUser(placeRuleId)
            return
        }
        invalidateChecks()
        context?.stopService(Intent(context, PlaceMonitor::class.java))
        mutableState.value = current.copy(
            checkingPlace = false,
            monitoringPlace = false,
            message = if (placeSession != null) current.message else R.string.engine_monitor_stopped,
        )
        onChange?.invoke()
    }

    /** Restores user access from non-Deep-Lock blockers and records one early exit when an active focus session stops. */
    fun restoreByUser(): Boolean {
        val current = state.value
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        val strictEnforcement = current.connected && storageOk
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
            if (!(strictEnforcement && quick.lockMode == FocusLockMode.DEEP_LOCK)) {
                countExitOnce()
                quickFocusSession = null
                changed = true
            }
        }

        current.intervalState?.let { cycle ->
            if (!(strictEnforcement && cycle.isBlocking && cycle.lockMode == FocusLockMode.DEEP_LOCK)) {
                if (cycle.phase == IntervalPhase.FOCUS) countExitOnce()
                changed = true
            }
        }
        val nextInterval = if (current.intervalState != null &&
            !(strictEnforcement && current.intervalState.isBlocking && current.intervalState.lockMode == FocusLockMode.DEEP_LOCK)
        ) null else current.intervalState

        val nextRuleSessions = current.activeRuleSessions.toMutableMap()
        val todayKey = FocusStatsStore.dayKey(wallNow.toLocalDate())
        for ((ruleId, ruleSession) in current.activeRuleSessions) {
            if (strictEnforcement && ruleSession.lockMode == FocusLockMode.DEEP_LOCK) continue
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

        if (!changed) return false
        val placeStopped = current.placeSession && activePlaceRuleId !in nextRuleSessions
        if (placeStopped) {
            invalidateChecks()
            activePlaceRuleId = null
            context?.stopService(Intent(context, PlaceMonitor::class.java))
        }
        val nextState = current.copy(
            intervalState = nextInterval,
            activeRuleSessions = nextRuleSessions,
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
            message = R.string.access_restored,
        )
        mutableState.value = projectSessionState(nextState, nowElapsed)
        onChange?.invoke()
        notify(R.string.engine_ended)
        return true
    }

    /** Restores a single non-Deep-Lock rule session without disturbing concurrent sessions. */
    fun restoreRuleByUser(ruleId: String): Boolean {
        val current = state.value
        val ruleSession = current.activeRuleSessions[ruleId] ?: return false
        val storageOk = !::ruleStore.isInitialized || !ruleStore.error.value
        if (current.connected && storageOk && ruleSession.lockMode == FocusLockMode.DEEP_LOCK) return false
        val rule = current.enabledRules.firstOrNull { it.id == ruleId }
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
            context?.stopService(Intent(context, PlaceMonitor::class.java))
        }
        val nowElapsed = SystemClock.elapsedRealtime()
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
            message = R.string.access_restored,
        )
        mutableState.value = projectSessionState(nextState, nowElapsed)
        onChange?.invoke()
        notify(R.string.engine_ended)
        return true
    }

    private fun invalidateChecks() {
        generation++
        cancelCheck?.invoke()
        cancelCheck = null
    }

    private fun stopInternal(message: Int?) {
        val current = state.value
        val wasActive = current.session != null || current.intervalState != null || current.activeRuleSessions.isNotEmpty()
        invalidateChecks()
        quickFocusSession = null
        activeRuleWallEnds.clear()
        activeRuleDayKeys.clear()
        activePlaceRuleId = null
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
        FunnelAnalytics.log(context, "focus_started")
        onChange?.invoke()
        notify(R.string.engine_started)
    }

    fun startPlaceMonitoring(context: Context, ruleId: String? = state.value.appliedRule?.id) {
        requestArrival(context, start = false, monitor = true, ruleId = ruleId)
    }

    fun stopPlaceMonitoring() {
        stopInternal(R.string.engine_monitor_stopped)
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
            ?: return
        if (!current.ruleEnabled || (start && !current.checkingPlace)) return
        val now = SystemClock.elapsedRealtime()
        val age = now - location.elapsedRealtimeNanos / 1_000_000
        val distance = FloatArray(1)
        Location.distanceBetween(location.latitude, location.longitude, rule.latitude, rule.longitude, distance)
        val inside = RulePolicy.presence(distance[0].toDouble(), location.accuracy.toDouble(), age, current.insidePlace)
        if (!location.hasAccuracy() || inside == null) {
            if (current.placeSession) locationFailure(token)
            return
        }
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
        onChange?.invoke()
        if (wasActive) notify(R.string.engine_ended)
    }

    internal fun locationFailure(token: Long) {
        if (generation == token) {
            if (quickFocusSession == null && state.value.intervalState == null && state.value.activeRuleSessions.keys.all { it == activePlaceRuleId }) {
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

        if (current.placeSession || current.monitoringPlace) {
            if (context?.let { PlaceMonitor.permissionReady(it) } != true ||
                (!current.checkingPlace && current.observedAt?.let { now - it in 0..30_000 } != true)
            ) {
                if (quickFocusSession == null && current.intervalState == null &&
                    current.activeRuleSessions.keys.all { it == activePlaceRuleId }
                ) {
                    stop(R.string.engine_location_lost)
                    return
                } else {
                    finishPlaceFocus(R.string.engine_location_lost)
                }
            }
        }

        reconcileRulesAndIntervals(now, wallNow)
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
        if (!force && usageAccess && lastUsageDayKey == todayKey &&
            nowElapsed - lastUsagePollElapsed < 2_000L && state.value.dailyUsageSeconds.isNotEmpty()
        ) {
            return state.value.dailyUsageSeconds
        }
        lastUsagePollElapsed = nowElapsed
        lastUsageDayKey = todayKey
        val computed = limitRules.associate { rule ->
            rule.id to UsageLimitTracker.measureTodaySeconds(ctx, rule.packages, nowElapsed, wallNow)
        }
        if (computed != state.value.dailyUsageSeconds || usageAccess != state.value.hasUsageAccess) {
            mutableState.value = state.value.copy(dailyUsageSeconds = computed, hasUsageAccess = usageAccess)
        }
        return computed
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
            val scheduleEnded = rule?.kind == RuleKind.SCHEDULE && (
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
            val protected = ctx?.let { AppSelection.protectedPackages(it) } ?: emptySet()
            val tomorrowStartMs = today.plusDays(1).atStartOfDay(wallNow.zone).toInstant().toEpochMilli()
            val millisToMidnight = (tomorrowStartMs - nowWallMs).coerceAtLeast(60_000L)

            for (rule in current.enabledRules) {
                if (rule.id in nextRuleSessions) continue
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

        val updatedState = state.value.copy(
            activeRuleSessions = nextRuleSessions,
            intervalState = nextInterval,
            dailyUsageSeconds = usageMap,
            quickSession = quickFocusSession != null,
            placeSession = if (placeCompleted) false else state.value.placeSession,
            timeOnlySession = nextRuleSessions.keys.any { id ->
                state.value.enabledRules.firstOrNull { it.id == id }?.let { it.kind == RuleKind.SCHEDULE && it.anywhere } == true
            },
            message = latestMessage,
        )
        val projected = projectSessionState(updatedState, nowElapsed)
        val changed = projected != state.value
        mutableState.value = projected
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

        return base.copy(
            session = projectedSession,
            remaining = projectedRemaining,
            primaryRuleId = primaryRule?.first,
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
        refreshStats(ctx)
    }

    private fun refreshStats(ctx: Context) {
        mutableStats.value = FocusStatsStore.snapshot(ctx)
        mutableInsights.value = FocusStatsStore.insightsSnapshot(ctx)
    }

    fun blockingMatchFor(
        packageName: String,
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): BlockingMatch? {
        val current = state.value
        val storageError = ::ruleStore.isInitialized && ruleStore.error.value
        val protected = context?.let { AppSelection.protectedPackages(it) } ?: emptySet()
        val rulePairs = current.activeRuleSessions.map { (id, session) ->
            current.enabledRules.firstOrNull { it.id == id } to session
        }
        return resolveBlockingMatch(
            packageName = packageName,
            nowElapsed = nowElapsed,
            protectedPackages = protected,
            connected = current.connected,
            storageError = storageError,
            quickOrInterval = quickFocusSession ?: current.intervalState?.toFocusSession(),
            ruleSessions = rulePairs,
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
}
