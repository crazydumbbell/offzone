package com.exchip.offzone

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.inputmethod.InputMethodManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

data class OpenCountSnapshot(
    val used: Int,
    val limit: Int,
    val nextResetAtWallMs: Long?,
    val locked: Boolean,
)

enum class OpenEntryDecisionKind {
    UNTRACKED,
    ALLOWED,
    BLOCKED,
}

data class OpenEntryDecision(
    val kind: OpenEntryDecisionKind,
    val packageName: String,
    val used: Int = 0,
    val limit: Int = 0,
    val nextResetAtWallMs: Long? = null,
    val lockMode: FocusLockMode = FocusLockMode.FLEXIBLE,
    val ruleId: String? = null,
    val ruleName: String? = null,
)

/**
 * Pure Kotlin rolling 24-hour per-app open count engine.
 * - Counts real foreground entries per package with a 3-second bounce debounce for non-launcher switches.
 * - Immediately ends active visits (0ms) when returning to own app, going to a home launcher, or screen off.
 * - Ignores transient overlays (IME, SystemUI, permission/system dialogs) so active visits never split.
 * - Defends against wall-clock rollback via monotonic [maxObservedWallMs].
 */
internal class OpenCountEngine(
    private val backing: BackingStore,
    private val ownPackageName: String = DEFAULT_OWN_PACKAGE,
) {
    private val timestampsByPackage: MutableMap<String, MutableList<Long>> = mutableMapOf()
    private val armedAtByRuleId: MutableMap<String, Long> = mutableMapOf()
    private var maxObservedWallMs: Long = 0L
    private var activePackage: String? = null
    private val lastExitedAt: MutableMap<String, Long> = mutableMapOf()
    private val lastLaunchRecordedAt: MutableMap<String, Long> = mutableMapOf()

    init {
        loadFromBacking()
    }

    @Synchronized
    fun reload() {
        timestampsByPackage.clear()
        armedAtByRuleId.clear()
        lastExitedAt.clear()
        lastLaunchRecordedAt.clear()
        activePackage = null
        loadFromBacking()
    }

    private fun loadFromBacking() {
        val loaded = backing.load()
        maxObservedWallMs = loaded.maxObservedWallMs.coerceAtLeast(0L)
        loaded.timestampsByPackage.forEach { (pkg, list) ->
            if (pkg.isNotBlank() && list.isNotEmpty()) {
                timestampsByPackage[pkg] = list.filter { it >= 0L }.sorted().toMutableList()
            }
        }
        loaded.armedAtByRuleId.forEach { (ruleId, ts) ->
            if (ruleId.isNotBlank() && ts >= 0L) {
                armedAtByRuleId[ruleId] = ts
            }
        }
    }

    @Synchronized
    fun markRuleArmed(ruleId: String, nowWallMs: Long, overwrite: Boolean = false) {
        if (ruleId.isBlank()) return
        val now = maxOf(nowWallMs, maxObservedWallMs)
        var changed = false
        if (nowWallMs > maxObservedWallMs) {
            maxObservedWallMs = nowWallMs
            changed = true
        }
        if (overwrite || ruleId !in armedAtByRuleId) {
            armedAtByRuleId[ruleId] = now
            changed = true
        }
        if (changed) persist()
    }

    @Synchronized
    fun clearRuleArmed(ruleId: String) {
        if (armedAtByRuleId.remove(ruleId) != null) {
            persist()
        }
    }

    @Synchronized
    fun clearAllRuleArmed() {
        if (armedAtByRuleId.isNotEmpty()) {
            armedAtByRuleId.clear()
            persist()
        }
    }

    @Synchronized
    fun armedAt(ruleId: String): Long? = armedAtByRuleId[ruleId]

    @Synchronized
    fun earliestArmedAt(ruleIds: Collection<String>): Long? =
        ruleIds.mapNotNull { armedAtByRuleId[it] }.minOrNull()

    @Synchronized
    fun effectiveNowMs(rawNowWallMs: Long): Long = maxOf(rawNowWallMs, maxObservedWallMs)

    @Synchronized
    fun observeClock(rawNowWallMs: Long, persistIfAdvanced: Boolean = true): Long {
        val advanced = rawNowWallMs > maxObservedWallMs
        if (advanced) {
            maxObservedWallMs = rawNowWallMs
            if (persistIfAdvanced) persist()
        }
        return maxObservedWallMs
    }

    @Synchronized
    fun currentActivePackage(): String? = activePackage

    @Synchronized
    fun onOwnAppForegrounded(nowWallMs: Long = System.currentTimeMillis()) {
        val clockAdvanced = nowWallMs > maxObservedWallMs
        if (clockAdvanced) maxObservedWallMs = nowWallMs
        confirmHardExit()
        if (clockAdvanced) persist()
    }

    @Synchronized
    fun onScreenOff(nowWallMs: Long = System.currentTimeMillis()) {
        val clockAdvanced = nowWallMs > maxObservedWallMs
        if (clockAdvanced) maxObservedWallMs = nowWallMs
        confirmHardExit()
        if (clockAdvanced) persist()
    }

    private fun confirmHardExit() {
        activePackage = null
        lastExitedAt.clear()
        lastLaunchRecordedAt.clear()
    }

    private fun handleHomeLauncherForeground(nowElapsedMs: Long) {
        val prev = activePackage
        activePackage = null
        lastExitedAt.clear()
        // Keep lastLaunchRecordedAt only while within LAUNCH_SETTLE_MS so trailing launcher animations
        // (e.g., One UI folder close / zoom transition) never split one icon tap into two opens.
        lastLaunchRecordedAt.entries.removeAll { (pkg, launchedAt) ->
            nowElapsedMs - launchedAt !in 0..OpenCountTracker.LAUNCH_SETTLE_MS ||
                (prev != null && pkg != prev && nowElapsedMs - launchedAt > OpenCountTracker.LAUNCH_SETTLE_MS)
        }
    }

    @Synchronized
    fun clearActiveVisit(forPackage: String? = null, nowElapsedMs: Long? = null) {
        val prev = activePackage ?: return
        if (forPackage != null && prev != forPackage && nowElapsedMs != null) {
            lastExitedAt[prev] = nowElapsedMs
        }
        activePackage = null
    }

    @Synchronized
    fun clearAll() {
        timestampsByPackage.clear()
        armedAtByRuleId.clear()
        lastExitedAt.clear()
        lastLaunchRecordedAt.clear()
        activePackage = null
        maxObservedWallMs = 0L
        persist()
    }

    /**
     * Reconciles OS `UsageStatsManager` activity-resume events into the rolling 24h open-count ledger so missed
     * AccessibilityService transitions (e.g., OEM gesture nav or rapid app switching) never drop open counts.
     * Only counts opens at or after each rule's `armedAt` timestamp and deduplicates within ±4s of existing opens.
     */
    @Synchronized
    fun reconcileUsageEvents(
        events: List<UsageEventSample>,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        imePackages: Set<String> = emptySet(),
        protectedPackages: Set<String> = emptySet(),
        homeLauncherPackages: Set<String> = emptySet(),
    ): Boolean {
        val openRules = activeOpenLimitRules.filter { it.kind == RuleKind.OPEN_LIMIT }
        if (openRules.isEmpty()) return false

        val previousMax = maxObservedWallMs
        val now = maxOf(nowWallMs, maxObservedWallMs)
        var changed = nowWallMs > previousMax
        if (nowWallMs > previousMax) {
            maxObservedWallMs = nowWallMs
        }
        if (pruneAll(now)) changed = true

        // Ensure every armed rule has an anchor so opens before enabling the rule are never counted retroactively.
        val armedByRule = mutableMapOf<String, Long>()
        for (rule in openRules) {
            val existing = armedAtByRuleId[rule.id]
            if (existing != null) {
                armedByRule[rule.id] = existing
            } else {
                armedAtByRuleId[rule.id] = now
                armedByRule[rule.id] = now
                changed = true
            }
        }

        val trackedPackages = openRules
            .flatMap { it.packages }
            .filter { it.isNotBlank() && it !in protectedPackages }
            .toSet()
        if (trackedPackages.isEmpty() || events.isEmpty()) {
            if (changed) persist()
            return false
        }

        data class TrackedVisit(
            val packageName: String,
            val startMs: Long,
            var endMs: Long,
            val tracked: Boolean,
        )

        val cutoff = now - OpenCountTracker.WINDOW_MS
        val visits = mutableListOf<TrackedVisit>()
        val lastTrackedVisitByPkg = mutableMapOf<String, TrackedVisit>()
        val lastVisitLaunchAt = mutableMapOf<String, Long>()
        var currentVisit: TrackedVisit? = null
        val lastExited = mutableMapOf<String, Long>()

        fun closeCurrentVisit(atMs: Long) {
            val visit = currentVisit ?: return
            if (atMs > visit.endMs) visit.endMs = atMs
            currentVisit = null
        }

        for (sample in events.sortedBy { it.timestampMs }) {
            val ts = sample.timestampMs
            if (ts <= cutoff || ts > now) continue
            when (sample.type) {
                UsageEventType.SCREEN_OFF -> {
                    closeCurrentVisit(ts)
                    lastExited.clear()
                    lastVisitLaunchAt.clear()
                }
                UsageEventType.BACKGROUND -> {
                    // Do not close the active visit on bare ACTIVITY_PAUSED: transient system overlays
                    // (share sheet, permission prompt, keyboard, in-app dialogs) pause the app for >3s
                    // without leaving it. Real exits emit SCREEN_OFF or a different non-transient FOREGROUND.
                }
                UsageEventType.FOREGROUND -> {
                    val pkg = sample.packageName
                    if (pkg.isBlank() || isTransientOverlay(pkg, imePackages)) continue
                    if (pkg == ownPackageName) {
                        closeCurrentVisit(ts)
                        lastExited.clear()
                        lastVisitLaunchAt.clear()
                        continue
                    }
                    if (pkg in homeLauncherPackages) {
                        closeCurrentVisit(ts)
                        lastExited.clear()
                        lastVisitLaunchAt.entries.removeAll { (_, launchedAt) ->
                            ts - launchedAt !in 0..OpenCountTracker.LAUNCH_SETTLE_MS
                        }
                        continue
                    }
                    val prevVisit = currentVisit
                    if (prevVisit != null && prevVisit.packageName == pkg) {
                        if (ts > prevVisit.endMs) prevVisit.endMs = ts
                        continue
                    }
                    if (prevVisit != null) {
                        closeCurrentVisit(ts)
                        lastExited[prevVisit.packageName] = ts
                    }
                    if (pkg !in trackedPackages) {
                        currentVisit = TrackedVisit(pkg, ts, ts, tracked = false)
                        continue
                    }

                    val exitedAt = lastExited[pkg]
                    val launchedAt = lastVisitLaunchAt[pkg]
                    val withinBounce = exitedAt != null && ts - exitedAt in 0..OpenCountTracker.EXIT_DEBOUNCE_MS
                    val withinLaunchSettle = launchedAt != null && ts - launchedAt in 0..OpenCountTracker.LAUNCH_SETTLE_MS
                    if (withinBounce || withinLaunchSettle) {
                        val existing = lastTrackedVisitByPkg[pkg]
                        if (existing != null) {
                            if (ts > existing.endMs) existing.endMs = ts
                            currentVisit = existing
                            lastExited.remove(pkg)
                            continue
                        }
                    }

                    val nextVisit = TrackedVisit(pkg, ts, ts, tracked = true)
                    visits.add(nextVisit)
                    lastTrackedVisitByPkg[pkg] = nextVisit
                    lastVisitLaunchAt[pkg] = ts
                    currentVisit = nextVisit
                    lastExited.remove(pkg)
                }
            }
        }
        // Any still-open visit extends through `now` so Accessibility timestamps inside it deduplicate cleanly.
        closeCurrentVisit(now)

        var addedCount = 0
        for (visit in visits) {
            val pkg = visit.packageName
            val ts = visit.startMs
            val eventDay = Instant.ofEpochMilli(ts).atZone(zone).dayOfWeek
            val matchingRules = openRules.filter { rule ->
                pkg in rule.packages &&
                    RulePolicy.dayOn(rule.days, eventDay) &&
                    ts >= (armedByRule[rule.id] ?: now)
            }
            if (matchingRules.isEmpty()) continue

            val entries = timestampsByPackage.getOrPut(pkg) { mutableListOf() }
            val windowStart = visit.startMs - OpenCountTracker.RECONCILE_DEDUP_MS
            val windowEnd = visit.endMs + OpenCountTracker.RECONCILE_DEDUP_MS
            val alreadyRecorded = entries.any { existingTs -> existingTs in windowStart..windowEnd }
            if (!alreadyRecorded) {
                val limit = matchingRules.minOf { it.openLimitFor(pkg) }
                if (entries.size < limit) {
                    entries.add(ts)
                    entries.sort()
                    addedCount++
                }
            }
        }

        if (addedCount > 0 || changed) {
            persist()
        }
        return addedCount > 0
    }

    fun isTransientOverlay(packageName: String, imePackages: Set<String> = emptySet()): Boolean =
        packageName in OpenCountTracker.TRANSIENT_OVERLAY_PACKAGES ||
            packageName in imePackages

    @Synchronized
    fun evaluateForeground(
        packageName: String,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long,
        dayOfWeek: DayOfWeek,
        imePackages: Set<String> = emptySet(),
        protectedPackages: Set<String> = emptySet(),
        homeLauncherPackages: Set<String> = emptySet(),
        nowElapsedMs: Long = nowWallMs,
    ): OpenEntryDecision {
        if (packageName.isBlank()) {
            return OpenEntryDecision(OpenEntryDecisionKind.UNTRACKED, packageName)
        }
        val previousMax = maxObservedWallMs
        val now = maxOf(nowWallMs, maxObservedWallMs)
        val clockAdvanced = nowWallMs > previousMax
        if (clockAdvanced) {
            maxObservedWallMs = nowWallMs
        }

        if (isTransientOverlay(packageName, imePackages)) {
            return OpenEntryDecision(OpenEntryDecisionKind.UNTRACKED, packageName)
        }

        // Returning to Offzone ends the active visit immediately (0ms hard exit).
        if (packageName == ownPackageName) {
            confirmHardExit()
            if (clockAdvanced) persist()
            return OpenEntryDecision(OpenEntryDecisionKind.UNTRACKED, packageName)
        }

        // Going to the home launcher ends the active visit while preserving a short launch-settle
        // guard so OEM launch/folder animations cannot turn one icon tap into two opens.
        if (packageName in homeLauncherPackages) {
            handleHomeLauncherForeground(nowElapsedMs)
            if (clockAdvanced) persist()
            return OpenEntryDecision(OpenEntryDecisionKind.UNTRACKED, packageName)
        }

        val prev = activePackage
        if (prev != null && prev != packageName) {
            lastExitedAt[prev] = nowElapsedMs
            activePackage = null
        }

        if (packageName in protectedPackages) {
            if (clockAdvanced) persist()
            return OpenEntryDecision(OpenEntryDecisionKind.UNTRACKED, packageName)
        }

        val matching = activeOpenLimitRules.filter { rule ->
            rule.kind == RuleKind.OPEN_LIMIT &&
                RulePolicy.dayOn(rule.days, dayOfWeek) &&
                packageName in rule.packages
        }
        if (matching.isEmpty()) {
            val pruned = pruneAll(now)
            if (pruned || clockAdvanced) persist()
            return OpenEntryDecision(OpenEntryDecisionKind.UNTRACKED, packageName)
        }

        val pruned = pruneAll(now)
        val limit = matching.minOf { it.openLimitFor(packageName) }
        val strictestLockMode = matching.maxWith(compareBy { FocusController.lockPriority(it.lockMode) }).lockMode
        val winningRule = matching.maxWith(
            compareBy<FocusRule> { FocusController.lockPriority(it.lockMode) }
                .thenBy { -it.openLimitFor(packageName) },
        )

        val entries = timestampsByPackage.getOrPut(packageName) { mutableListOf() }

        // Same active visit: never double-count in-app activity transitions.
        if (prev == packageName) {
            if (pruned || clockAdvanced) persist()
            return OpenEntryDecision(
                kind = OpenEntryDecisionKind.ALLOWED,
                packageName = packageName,
                used = entries.size,
                limit = limit,
                nextResetAtWallMs = entries.minOrNull()?.plus(OpenCountTracker.WINDOW_MS),
                lockMode = strictestLockMode,
                ruleId = winningRule.id,
                ruleName = winningRule.name,
            )
        }

        // Brief bounce away and back within 3 seconds, or an OEM launcher/window flicker during the
        // initial launch settle window (<= 2.5s), keeps the existing visit open without double-counting.
        // Uses monotonic nowElapsedMs so rolling wall clock back can never freeze the settle guard.
        val exitedAt = lastExitedAt[packageName]
        val launchedAt = lastLaunchRecordedAt[packageName]
        val withinBounce = exitedAt != null && nowElapsedMs - exitedAt in 0..OpenCountTracker.EXIT_DEBOUNCE_MS
        val withinLaunchSettle = launchedAt != null && nowElapsedMs - launchedAt in 0..OpenCountTracker.LAUNCH_SETTLE_MS
        if (withinBounce || withinLaunchSettle) {
            activePackage = packageName
            lastExitedAt.remove(packageName)
            if (pruned || clockAdvanced) persist()
            return OpenEntryDecision(
                kind = OpenEntryDecisionKind.ALLOWED,
                packageName = packageName,
                used = entries.size,
                limit = limit,
                nextResetAtWallMs = entries.minOrNull()?.plus(OpenCountTracker.WINDOW_MS),
                lockMode = strictestLockMode,
                ruleId = winningRule.id,
                ruleName = winningRule.name,
            )
        }

        if (entries.size < limit) {
            entries.add(now)
            activePackage = packageName
            lastLaunchRecordedAt[packageName] = nowElapsedMs
            lastExitedAt.remove(packageName)
            persist()
            return OpenEntryDecision(
                kind = OpenEntryDecisionKind.ALLOWED,
                packageName = packageName,
                used = entries.size,
                limit = limit,
                nextResetAtWallMs = entries.minOrNull()?.plus(OpenCountTracker.WINDOW_MS),
                lockMode = strictestLockMode,
                ruleId = winningRule.id,
                ruleName = winningRule.name,
            )
        }

        // Blocked: do not append a timestamp and do not mark activePackage so retries stay blocked.
        if (pruned || clockAdvanced) persist()
        return OpenEntryDecision(
            kind = OpenEntryDecisionKind.BLOCKED,
            packageName = packageName,
            used = entries.size,
            limit = limit,
            nextResetAtWallMs = entries.minOrNull()?.plus(OpenCountTracker.WINDOW_MS),
            lockMode = strictestLockMode,
            ruleId = winningRule.id,
            ruleName = winningRule.name,
        )
    }

    @Synchronized
    fun snapshot(packageName: String, limit: Int, nowWallMs: Long): OpenCountSnapshot {
        val clampedLimit = limit.coerceIn(OpenCountTracker.MIN_LIMIT, OpenCountTracker.MAX_LIMIT)
        val now = maxOf(nowWallMs, maxObservedWallMs)
        val cutoff = now - OpenCountTracker.WINDOW_MS
        val active = timestampsByPackage[packageName].orEmpty().filter { it > cutoff }
        val used = active.size
        return OpenCountSnapshot(
            used = used,
            limit = clampedLimit,
            nextResetAtWallMs = active.minOrNull()?.plus(OpenCountTracker.WINDOW_MS),
            locked = used >= clampedLimit,
        )
    }

    @Synchronized
    fun snapshotsForRule(
        rule: FocusRule,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long,
        dayOfWeek: DayOfWeek,
        protectedPackages: Set<String> = emptySet(),
    ): Map<String, OpenCountSnapshot> {
        if (rule.kind != RuleKind.OPEN_LIMIT) return emptyMap()
        val matchingActive = activeOpenLimitRules.filter {
            it.kind == RuleKind.OPEN_LIMIT && RulePolicy.dayOn(it.days, dayOfWeek)
        }
        return rule.packages
            .filter { it !in protectedPackages }
            .associateWith { pkg ->
                val effectiveLimit = matchingActive
                    .filter { pkg in it.packages }
                    .minOfOrNull { it.openLimitFor(pkg) }
                    ?: rule.openLimitFor(pkg)
                snapshot(pkg, effectiveLimit, nowWallMs)
            }
    }

    @Synchronized
    fun isRuleDeepLocked(
        rule: FocusRule,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long,
        dayOfWeek: DayOfWeek,
        protectedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (rule.kind != RuleKind.OPEN_LIMIT || rule.lockMode != FocusLockMode.DEEP_LOCK) return false
        if (!RulePolicy.dayOn(rule.days, dayOfWeek)) return false
        return snapshotsForRule(rule, activeOpenLimitRules, nowWallMs, dayOfWeek, protectedPackages)
            .values
            .any { it.locked }
    }

    private fun pruneAll(now: Long): Boolean {
        val cutoff = now - OpenCountTracker.WINDOW_MS
        var changed = false
        val iterator = timestampsByPackage.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val before = entry.value.size
            entry.value.removeAll { it <= cutoff }
            if (entry.value.size != before) changed = true
            if (entry.value.isEmpty()) iterator.remove()
        }
        return changed
    }

    private fun persist(): Boolean = backing.save(
        PersistedOpenCounts(
            timestampsByPackage = timestampsByPackage
                .filterValues { it.isNotEmpty() }
                .mapValues { it.value.sorted() },
            maxObservedWallMs = maxObservedWallMs,
            armedAtByRuleId = armedAtByRuleId.toMap(),
        ),
    )

    internal data class PersistedOpenCounts(
        val timestampsByPackage: Map<String, List<Long>> = emptyMap(),
        val maxObservedWallMs: Long = 0L,
        val armedAtByRuleId: Map<String, Long> = emptyMap(),
    )

    internal interface BackingStore {
        fun load(): PersistedOpenCounts
        fun save(data: PersistedOpenCounts): Boolean
    }

    internal class InMemoryBackingStore(
        initial: PersistedOpenCounts = PersistedOpenCounts(),
        var failRemaining: Int = 0,
    ) : BackingStore {
        var stored: PersistedOpenCounts = initial
            private set
        var saveAttempts: Int = 0
            private set

        override fun load(): PersistedOpenCounts = PersistedOpenCounts(
            timestampsByPackage = stored.timestampsByPackage.mapValues { it.value.toList() },
            maxObservedWallMs = stored.maxObservedWallMs,
            armedAtByRuleId = stored.armedAtByRuleId.toMap(),
        )

        override fun save(data: PersistedOpenCounts): Boolean {
            saveAttempts++
            if (failRemaining > 0) {
                failRemaining--
                return false
            }
            stored = PersistedOpenCounts(
                timestampsByPackage = data.timestampsByPackage.mapValues { it.value.toList() },
                maxObservedWallMs = data.maxObservedWallMs,
                armedAtByRuleId = data.armedAtByRuleId.toMap(),
            )
            return true
        }
    }

    internal class PrefsBackingStore(private val prefs: SharedPreferences) : BackingStore {
        override fun load(): PersistedOpenCounts {
            val maxObs = prefs.getLong(KEY_MAX_OBSERVED_WALL_MS, 0L).coerceAtLeast(0L)
            val armedMap = prefs.getString(KEY_RULE_ARMED_AT, null)?.let { rawArmed ->
                runCatching { decodeArmedAt(rawArmed) }.getOrElse { err ->
                    Log.w(TAG, "Failed to parse open count armed timestamps", err)
                    emptyMap()
                }
            }.orEmpty()
            val raw = prefs.getString(KEY_TIMESTAMPS, null)
                ?: return PersistedOpenCounts(maxObservedWallMs = maxObs, armedAtByRuleId = armedMap)
            val map = runCatching { decodeTimestamps(raw) }.getOrElse { err ->
                Log.w(TAG, "Failed to parse open count timestamps", err)
                emptyMap()
            }
            return PersistedOpenCounts(
                timestampsByPackage = map,
                maxObservedWallMs = maxObs,
                armedAtByRuleId = armedMap,
            )
        }

        override fun save(data: PersistedOpenCounts): Boolean {
            val payload = encodeTimestamps(data.timestampsByPackage)
            val armedPayload = encodeArmedAt(data.armedAtByRuleId)
            // Initial attempt + 2 retries = 3 total atomic commits.
            repeat(MAX_COMMIT_ATTEMPTS) { attempt ->
                val ok = prefs.edit()
                    .putString(KEY_TIMESTAMPS, payload)
                    .putString(KEY_RULE_ARMED_AT, armedPayload)
                    .putLong(KEY_MAX_OBSERVED_WALL_MS, data.maxObservedWallMs)
                    .commit()
                if (ok) return true
                Log.w(TAG, "SharedPreferences commit failed on attempt ${attempt + 1}/$MAX_COMMIT_ATTEMPTS")
            }
            return false
        }
    }

    companion object {
        private const val TAG = "OpenCountEngine"
        private const val DEFAULT_OWN_PACKAGE = "com.exchip.offzone"
        private const val KEY_TIMESTAMPS = "timestamps"
        private const val KEY_RULE_ARMED_AT = "rule_armed_at"
        private const val KEY_MAX_OBSERVED_WALL_MS = "max_observed_wall_ms"
        private const val MAX_COMMIT_ATTEMPTS = 3

        internal fun encodeArmedAt(map: Map<String, Long>): String {
            val root = JSONObject()
            map.toSortedMap().forEach { (ruleId, ts) ->
                if (ruleId.isNotBlank() && ts >= 0L) {
                    root.put(ruleId, ts)
                }
            }
            return root.toString()
        }

        internal fun decodeArmedAt(raw: String): Map<String, Long> {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, Long>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val ts = root.optLong(id, -1L)
                if (id.isNotBlank() && ts >= 0L) out[id] = ts
            }
            return out
        }

        internal fun encodeTimestamps(map: Map<String, List<Long>>): String {
            val root = JSONObject()
            map.toSortedMap().forEach { (pkg, list) ->
                if (pkg.isNotBlank() && list.isNotEmpty()) {
                    val arr = JSONArray()
                    list.forEach { arr.put(it) }
                    root.put(pkg, arr)
                }
            }
            return root.toString()
        }

        internal fun decodeTimestamps(raw: String): Map<String, List<Long>> {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, List<Long>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val arr = root.optJSONArray(pkg) ?: continue
                val list = mutableListOf<Long>()
                for (i in 0 until arr.length()) {
                    val ts = arr.optLong(i, -1L)
                    if (ts >= 0L) list.add(ts)
                }
                if (list.isNotEmpty()) out[pkg] = list.sorted()
            }
            return out
        }
    }
}

object OpenCountTracker {
    const val PREFS_NAME = "open_count_tracker"
    const val WINDOW_MS = 86_400_000L
    const val EXIT_DEBOUNCE_MS = 3_000L
    const val LAUNCH_SETTLE_MS = 2_500L
    const val RECONCILE_DEDUP_MS = 4_000L
    const val MIN_LIMIT = 1
    const val MAX_LIMIT = 50
    private const val LAUNCHER_CACHE_TTL_MS = 60_000L

    val TRANSIENT_OVERLAY_PACKAGES: Set<String> = setOf(
        "com.android.systemui",
        "android",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.intentresolver",
        "com.samsung.android.intentresolver",
        "com.samsung.android.app.cocktailbarservice",
        "com.samsung.android.app.aodservice",
        "com.samsung.android.app.smartcapture",
        "com.samsung.android.biometrics.app.setting",
        "com.samsung.android.samsungpassautofill",
        "com.samsung.android.autofill.service",
        "com.samsung.android.app.appsedge",
        "com.samsung.android.app.taskedge",
        "com.samsung.android.app.clipboardedge",
        "com.samsung.android.sidegesturepad",
        "com.samsung.android.game.gametools",
        "com.samsung.android.game.gos",
        "com.google.android.gms",
    )

    @Volatile
    private var sharedEngine: OpenCountEngine? = null
    @Volatile
    private var cachedHomeLaunchers: Set<String> = emptySet()
    @Volatile
    private var cachedHomeLaunchersAtMs: Long = Long.MIN_VALUE

    internal fun engine(context: Context): OpenCountEngine =
        sharedEngine ?: synchronized(this) {
            sharedEngine ?: OpenCountEngine(
                backing = OpenCountEngine.PrefsBackingStore(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                ),
                ownPackageName = context.applicationContext.packageName,
            ).also { sharedEngine = it }
        }

    fun initialize(context: Context) {
        engine(context)
        homeLauncherPackages(context)
    }

    internal fun reload(context: Context) {
        cachedHomeLaunchers = emptySet()
        cachedHomeLaunchersAtMs = Long.MIN_VALUE
        engine(context).reload()
    }

    internal fun resetForTest(context: Context) {
        cachedHomeLaunchers = emptySet()
        cachedHomeLaunchersAtMs = Long.MIN_VALUE
        engine(context).clearAll()
    }

    internal fun resolveHomeLauncherPackages(context: Context): Set<String> {
        val pm = context.packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val defaultPkg = runCatching {
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        val allHome = runCatching {
            pm.queryIntentActivities(homeIntent, 0).mapNotNull { it.activityInfo?.packageName }
        }.getOrDefault(emptyList())
        return buildSet {
            defaultPkg?.takeIf { it.isNotBlank() && it !in TRANSIENT_OVERLAY_PACKAGES }?.let(::add)
            allHome.forEach { pkg ->
                if (pkg.isNotBlank() && pkg !in TRANSIENT_OVERLAY_PACKAGES && pkg != "com.android.settings") {
                    add(pkg)
                }
            }
        }
    }

    fun homeLauncherPackages(context: Context): Set<String> {
        val nowElapsed = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }
        val existing = cachedHomeLaunchers
        if (existing.isNotEmpty() && nowElapsed - cachedHomeLaunchersAtMs in 0..LAUNCHER_CACHE_TTL_MS) {
            return existing
        }
        val resolved = resolveHomeLauncherPackages(context)
        cachedHomeLaunchers = resolved
        cachedHomeLaunchersAtMs = nowElapsed
        return resolved
    }

    fun onOwnAppForegrounded(context: Context, nowMs: Long = System.currentTimeMillis()) {
        engine(context).onOwnAppForegrounded(nowMs)
    }

    fun onOwnAppForegrounded(nowMs: Long = System.currentTimeMillis()) {
        sharedEngine?.onOwnAppForegrounded(nowMs)
    }

    fun onScreenOff(context: Context, nowMs: Long = System.currentTimeMillis()) {
        engine(context).onScreenOff(nowMs)
    }

    fun onScreenOff(nowMs: Long = System.currentTimeMillis()) {
        sharedEngine?.onScreenOff(nowMs)
    }

    fun effectiveNowMs(context: Context, nowWallMs: Long = System.currentTimeMillis()): Long =
        engine(context).effectiveNowMs(nowWallMs)

    fun observeClock(context: Context, nowWallMs: Long = System.currentTimeMillis(), persistIfAdvanced: Boolean = false): Long =
        engine(context).observeClock(nowWallMs, persistIfAdvanced)

    fun markRuleArmed(context: Context, ruleId: String, nowWallMs: Long = System.currentTimeMillis(), overwrite: Boolean = false) {
        engine(context).markRuleArmed(ruleId, nowWallMs, overwrite)
    }

    fun clearRuleArmed(context: Context, ruleId: String) {
        engine(context).clearRuleArmed(ruleId)
    }

    fun clearAllRuleArmed(context: Context) {
        engine(context).clearAllRuleArmed()
    }

    private fun resolveImePackages(context: Context): Set<String> {
        val imm = runCatching { context.getSystemService(InputMethodManager::class.java) }.getOrNull()
        return runCatching {
            buildSet {
                imm?.enabledInputMethodList?.forEach { add(it.packageName) }
                imm?.inputMethodList?.forEach { add(it.packageName) }
            }
        }.getOrDefault(emptySet())
    }

    /**
     * Queries Android `UsageStatsManager` (when Usage Access is granted) to backfill any missed app opens
     * for armed `OPEN_LIMIT` rules since each rule was enabled. Safe to call on a background IO dispatcher.
     */
    fun reconcileWithUsageStats(
        context: Context,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        imePackages: Set<String> = emptySet(),
    ): Boolean {
        val openRules = activeOpenLimitRules.filter { it.kind == RuleKind.OPEN_LIMIT }
        if (openRules.isEmpty() || !UsageLimitTracker.hasUsageAccess(context)) return false
        val effectiveImes = imePackages.ifEmpty { resolveImePackages(context) }
        val eng = engine(context)
        val effectiveNow = eng.effectiveNowMs(nowWallMs)
        openRules.forEach { rule -> eng.markRuleArmed(rule.id, effectiveNow, overwrite = false) }
        val earliestArmed = eng.earliestArmedAt(openRules.map { it.id }) ?: effectiveNow
        val queryStart = maxOf(effectiveNow - WINDOW_MS, earliestArmed - 60_000L).coerceAtMost(effectiveNow)
        val samples = runCatching {
            val manager = context.getSystemService(UsageStatsManager::class.java) ?: return false
            val events = manager.queryEvents(queryStart, effectiveNow) ?: return false
            val collected = mutableListOf<UsageEventSample>()
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val mappedType = when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventType.FOREGROUND
                    UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventType.BACKGROUND
                    16, 26 -> UsageEventType.SCREEN_OFF
                    else -> null
                } ?: continue
                val pkg = event.packageName ?: continue
                collected.add(
                    UsageEventSample(
                        packageName = pkg,
                        type = mappedType,
                        timestampMs = event.timeStamp,
                        className = event.className,
                    ),
                )
            }
            collected
        }.getOrNull() ?: return false

        val protected = AppSelection.protectedPackages(context)
        val launchers = homeLauncherPackages(context)
        return eng.reconcileUsageEvents(
            events = samples,
            activeOpenLimitRules = openRules,
            nowWallMs = effectiveNow,
            zone = zone,
            imePackages = effectiveImes,
            protectedPackages = protected,
            homeLauncherPackages = launchers,
        )
    }

    fun evaluateForeground(
        context: Context,
        packageName: String,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long = System.currentTimeMillis(),
        dayOfWeek: DayOfWeek = java.time.ZonedDateTime.now().dayOfWeek,
        imePackages: Set<String> = emptySet(),
        protectedPackages: Set<String> = emptySet(),
        homeLauncherPackages: Set<String> = homeLauncherPackages(context),
        nowElapsedMs: Long = nowWallMs,
    ): OpenEntryDecision = engine(context).evaluateForeground(
        packageName = packageName,
        activeOpenLimitRules = activeOpenLimitRules,
        nowWallMs = nowWallMs,
        dayOfWeek = dayOfWeek,
        imePackages = imePackages,
        protectedPackages = protectedPackages,
        homeLauncherPackages = homeLauncherPackages,
        nowElapsedMs = nowElapsedMs,
    )

    fun snapshot(
        context: Context,
        packageName: String,
        limit: Int,
        nowWallMs: Long = System.currentTimeMillis(),
    ): OpenCountSnapshot = engine(context).snapshot(packageName, limit, nowWallMs)

    fun snapshotsForRule(
        context: Context,
        rule: FocusRule,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long = System.currentTimeMillis(),
        dayOfWeek: DayOfWeek = java.time.ZonedDateTime.now().dayOfWeek,
        protectedPackages: Set<String> = emptySet(),
    ): Map<String, OpenCountSnapshot> = engine(context).snapshotsForRule(
        rule = rule,
        activeOpenLimitRules = activeOpenLimitRules,
        nowWallMs = nowWallMs,
        dayOfWeek = dayOfWeek,
        protectedPackages = protectedPackages,
    )

    fun isRuleDeepLocked(
        context: Context,
        rule: FocusRule,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long = System.currentTimeMillis(),
        dayOfWeek: DayOfWeek = java.time.ZonedDateTime.now().dayOfWeek,
        protectedPackages: Set<String> = emptySet(),
    ): Boolean = engine(context).isRuleDeepLocked(
        rule = rule,
        activeOpenLimitRules = activeOpenLimitRules,
        nowWallMs = nowWallMs,
        dayOfWeek = dayOfWeek,
        protectedPackages = protectedPackages,
    )
}

internal fun formatOpenLimitDuration(context: Context, millis: Long): String {
    val totalMinutes = ((millis.coerceAtLeast(0L) + 59_999L) / 60_000L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> context.getString(R.string.open_limit_duration_hm, hours.toInt(), minutes.toInt())
        hours > 0L -> context.getString(R.string.open_limit_duration_h, hours.toInt())
        else -> context.getString(R.string.open_limit_duration_m, minutes.toInt())
    }
}
