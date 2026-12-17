package com.exchip.offzone

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek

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
 * - Counts real foreground entries per package with a 3-second bounce debounce.
 * - Ignores transient overlays (IME, SystemUI, own app, permission/system dialogs) so active visits never split.
 * - Defends against wall-clock rollback via monotonic [maxObservedWallMs].
 */
internal class OpenCountEngine(
    private val backing: BackingStore,
    private val ownPackageName: String = DEFAULT_OWN_PACKAGE,
) {
    private val timestampsByPackage: MutableMap<String, MutableList<Long>> = mutableMapOf()
    private var maxObservedWallMs: Long = 0L
    private var activePackage: String? = null
    private val lastExitedAt: MutableMap<String, Long> = mutableMapOf()

    init {
        loadFromBacking()
    }

    @Synchronized
    fun reload() {
        timestampsByPackage.clear()
        lastExitedAt.clear()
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
    }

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
    fun clearActiveVisit(forPackage: String? = null, nowWallMs: Long? = null) {
        val prev = activePackage ?: return
        if (forPackage != null && prev != forPackage && nowWallMs != null) {
            val now = maxOf(nowWallMs, maxObservedWallMs)
            lastExitedAt[prev] = now
        }
        activePackage = null
    }

    @Synchronized
    fun clearAll() {
        timestampsByPackage.clear()
        lastExitedAt.clear()
        activePackage = null
        maxObservedWallMs = 0L
        persist()
    }

    fun isTransientOverlay(packageName: String, imePackages: Set<String> = emptySet()): Boolean =
        packageName == ownPackageName ||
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

        val prev = activePackage
        if (prev != null && prev != packageName) {
            lastExitedAt[prev] = now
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

        // Brief bounce away and back within 3 seconds keeps the existing visit open.
        val exitedAt = lastExitedAt[packageName]
        if (exitedAt != null && now - exitedAt in 0..OpenCountTracker.EXIT_DEBOUNCE_MS) {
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
        ),
    )

    internal data class PersistedOpenCounts(
        val timestampsByPackage: Map<String, List<Long>> = emptyMap(),
        val maxObservedWallMs: Long = 0L,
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
            )
            return true
        }
    }

    internal class PrefsBackingStore(private val prefs: SharedPreferences) : BackingStore {
        override fun load(): PersistedOpenCounts {
            val maxObs = prefs.getLong(KEY_MAX_OBSERVED_WALL_MS, 0L).coerceAtLeast(0L)
            val raw = prefs.getString(KEY_TIMESTAMPS, null) ?: return PersistedOpenCounts(maxObservedWallMs = maxObs)
            val map = runCatching { decodeTimestamps(raw) }.getOrElse { err ->
                Log.w(TAG, "Failed to parse open count timestamps", err)
                emptyMap()
            }
            return PersistedOpenCounts(timestampsByPackage = map, maxObservedWallMs = maxObs)
        }

        override fun save(data: PersistedOpenCounts): Boolean {
            val payload = encodeTimestamps(data.timestampsByPackage)
            // Initial attempt + 2 retries = 3 total atomic commits.
            repeat(MAX_COMMIT_ATTEMPTS) { attempt ->
                val ok = prefs.edit()
                    .putString(KEY_TIMESTAMPS, payload)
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
        private const val KEY_MAX_OBSERVED_WALL_MS = "max_observed_wall_ms"
        private const val MAX_COMMIT_ATTEMPTS = 3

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
    const val MIN_LIMIT = 1
    const val MAX_LIMIT = 50

    val TRANSIENT_OVERLAY_PACKAGES: Set<String> = setOf(
        "com.android.systemui",
        "android",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.intentresolver",
    )

    @Volatile
    private var sharedEngine: OpenCountEngine? = null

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
    }

    internal fun reload(context: Context) {
        engine(context).reload()
    }

    internal fun resetForTest(context: Context) {
        engine(context).clearAll()
    }

    fun effectiveNowMs(context: Context, nowWallMs: Long = System.currentTimeMillis()): Long =
        engine(context).effectiveNowMs(nowWallMs)

    fun observeClock(context: Context, nowWallMs: Long = System.currentTimeMillis(), persistIfAdvanced: Boolean = false): Long =
        engine(context).observeClock(nowWallMs, persistIfAdvanced)

    fun evaluateForeground(
        context: Context,
        packageName: String,
        activeOpenLimitRules: List<FocusRule>,
        nowWallMs: Long = System.currentTimeMillis(),
        dayOfWeek: DayOfWeek = java.time.ZonedDateTime.now().dayOfWeek,
        imePackages: Set<String> = emptySet(),
        protectedPackages: Set<String> = emptySet(),
    ): OpenEntryDecision = engine(context).evaluateForeground(
        packageName = packageName,
        activeOpenLimitRules = activeOpenLimitRules,
        nowWallMs = nowWallMs,
        dayOfWeek = dayOfWeek,
        imePackages = imePackages,
        protectedPackages = protectedPackages,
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
