package com.exchip.offzone

import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

data class PersistedFocusSession(
    val packages: Set<String>,
    val wallStartMs: Long,
    val wallEndMs: Long,
    val lockMode: FocusLockMode,
    val remainingMs: Long = -1L,
    val elapsedSinceStartMs: Long = -1L,
)

data class PersistedIntervalState(
    val cycleId: String,
    val preset: IntervalPreset,
    val currentRound: Int,
    val totalRounds: Int,
    val phase: IntervalPhase,
    val wallPhaseStartMs: Long,
    val wallPhaseEndMs: Long,
    val packages: Set<String>,
    val lockMode: FocusLockMode,
    val remainingMs: Long = -1L,
    val elapsedInPhaseMs: Long = -1L,
)

data class PersistedRuleSession(
    val ruleId: String,
    val packages: Set<String>,
    val wallStartMs: Long,
    val wallEndMs: Long,
    val lockMode: FocusLockMode,
    val dayKey: String,
    val isPlace: Boolean = false,
    val remainingMs: Long = -1L,
    val elapsedSinceStartMs: Long = -1L,
    val placeLatitude: Double = 0.0,
    val placeLongitude: Double = 0.0,
    val placeLabel: String = "",
)

data class PersistedFocusSnapshot(
    val quick: PersistedFocusSession? = null,
    val interval: PersistedIntervalState? = null,
    val ruleSessions: List<PersistedRuleSession> = emptyList(),
    val suppressedAutoStart: Map<String, Long> = emptyMap(),
    val suppressedDailyLimit: Map<String, String> = emptyMap(),
    val savedBootCount: Int = -1,
    val savedElapsedMs: Long = -1L,
    val activePlaceRuleId: String? = null,
) {
    val isEmpty: Boolean
        get() = quick == null && interval == null && ruleSessions.isEmpty() &&
            suppressedAutoStart.isEmpty() && suppressedDailyLimit.isEmpty()

    /** True when any unexpired-at-save Deep Lock session is present in this snapshot. */
    fun hasDeepLock(): Boolean =
        quick?.lockMode == FocusLockMode.DEEP_LOCK ||
            (interval?.phase == IntervalPhase.FOCUS && interval.lockMode == FocusLockMode.DEEP_LOCK) ||
            ruleSessions.any { it.lockMode == FocusLockMode.DEEP_LOCK }
}

/** Tracks consecutive invalid location fixes before ending an active place session. */
internal class LocationFailureTracker(val threshold: Int = DEFAULT_THRESHOLD) {
    init {
        require(threshold >= 1)
    }

    var count: Int = 0
        private set

    fun recordFailure(): Boolean {
        count++
        return count >= threshold
    }

    fun reset() {
        count = 0
    }

    companion object {
        const val DEFAULT_THRESHOLD = 3
    }
}

/**
 * Monotonic + wall-clock-backed persistence for active focus sessions so Deep Lock, Quick Focus,
 * Interval cycles, Place sessions, and TimeOnly/DailyLimit sessions survive process death,
 * accessibility reconnects, clock-forward tampering within the same boot, and device reboots.
 */
object FocusPersistence {
    private const val TAG = "FocusPersistence"
    private const val PREFS_NAME = "active_focus_sessions"
    private const val KEY_SNAPSHOT = "snapshot"

    fun currentBootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    fun load(context: Context): PersistedFocusSnapshot {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SNAPSHOT, null)
            ?: return PersistedFocusSnapshot()
        return runCatching { decodeJson(raw) }.getOrElse { err ->
            Log.w(TAG, "Failed to decode persisted focus snapshot", err)
            PersistedFocusSnapshot()
        }
    }

    fun save(context: Context, snapshot: PersistedFocusSnapshot): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val payload = if (snapshot.isEmpty) null else encodeJson(snapshot)
        repeat(2) { attempt ->
            val ok = if (payload == null) {
                prefs.edit().remove(KEY_SNAPSHOT).commit()
            } else {
                prefs.edit().putString(KEY_SNAPSHOT, payload).commit()
            }
            if (ok) return true
            Log.w(TAG, "SharedPreferences commit failed on save attempt ${attempt + 1}")
        }
        return false
    }

    fun clear(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        repeat(2) { attempt ->
            if (prefs.edit().remove(KEY_SNAPSHOT).commit()) return true
            Log.w(TAG, "SharedPreferences commit failed on clear attempt ${attempt + 1}")
        }
        return false
    }

    internal fun canUseMonotonic(
        savedBootCount: Int,
        currentBootCount: Int,
        savedElapsedMs: Long,
        nowElapsedMs: Long,
        remainingMs: Long,
    ): Boolean = savedBootCount >= 0 &&
        currentBootCount == savedBootCount &&
        savedElapsedMs >= 0L &&
        nowElapsedMs >= savedElapsedMs &&
        remainingMs >= 0L

    internal fun restoreQuickSession(
        persisted: PersistedFocusSession?,
        nowElapsedMs: Long,
        nowWallMs: Long,
        savedBootCount: Int = -1,
        currentBootCount: Int = -1,
        savedElapsedMs: Long = -1L,
    ): FocusSession? {
        if (persisted == null || persisted.packages.isEmpty()) return null
        val (elapsedSinceStart, remaining) = if (canUseMonotonic(savedBootCount, currentBootCount, savedElapsedMs, nowElapsedMs, persisted.remainingMs)) {
            val delta = nowElapsedMs - savedElapsedMs
            val rem = persisted.remainingMs - delta
            if (rem <= 0L) return null
            val startedElapsed = if (persisted.elapsedSinceStartMs >= 0L) persisted.elapsedSinceStartMs + delta else (nowWallMs - persisted.wallStartMs).coerceAtLeast(0L)
            startedElapsed to rem
        } else {
            if (persisted.wallEndMs <= nowWallMs) return null
            (nowWallMs - persisted.wallStartMs).coerceAtLeast(0L) to (persisted.wallEndMs - nowWallMs).coerceAtLeast(1L)
        }
        return FocusSession(
            packages = persisted.packages.toSet(),
            startedAt = (nowElapsedMs - elapsedSinceStart).coerceAtLeast(0L),
            endsAt = nowElapsedMs + remaining,
            lockMode = persisted.lockMode,
        )
    }

    internal fun restoreIntervalState(
        persisted: PersistedIntervalState?,
        nowElapsedMs: Long,
        nowWallMs: Long,
        savedBootCount: Int = -1,
        currentBootCount: Int = -1,
        savedElapsedMs: Long = -1L,
    ): Pair<IntervalCycleState?, List<Int>> {
        if (persisted == null || persisted.packages.isEmpty()) return null to emptyList()
        if (persisted.totalRounds !in persisted.preset.minRounds..persisted.preset.maxRounds) return null to emptyList()
        if (persisted.currentRound !in 1..persisted.totalRounds) return null to emptyList()

        // Same boot: advance using monotonic elapsedRealtime delta so advancing wall clock cannot skip phases.
        val effectiveNowMs = if (canUseMonotonic(savedBootCount, currentBootCount, savedElapsedMs, nowElapsedMs, persisted.remainingMs)) {
            val delta = nowElapsedMs - savedElapsedMs
            (persisted.wallPhaseEndMs - persisted.remainingMs) + delta
        } else {
            nowWallMs
        }

        // Fast-forward completed phases so small post-reboot elapsedRealtime values stay exact.
        var phase = persisted.phase
        var round = persisted.currentRound
        var wallStart = persisted.wallPhaseStartMs
        var wallEnd = persisted.wallPhaseEndMs
        val completedRounds = mutableListOf<Int>()

        while (wallEnd <= effectiveNowMs) {
            when (phase) {
                IntervalPhase.FOCUS -> {
                    completedRounds.add(round)
                    if (round >= persisted.totalRounds) {
                        return null to completedRounds
                    }
                    phase = IntervalPhase.REST
                    wallStart = wallEnd
                    wallEnd = wallStart + persisted.preset.breakMinutes * 60_000L
                }
                IntervalPhase.REST -> {
                    round += 1
                    phase = IntervalPhase.FOCUS
                    wallStart = wallEnd
                    wallEnd = wallStart + persisted.preset.focusMinutes * 60_000L
                }
            }
        }

        val elapsedInPhase = (effectiveNowMs - wallStart).coerceAtLeast(0L)
        val remainingMs = (wallEnd - effectiveNowMs).coerceAtLeast(1L)
        val startedAt = (nowElapsedMs - elapsedInPhase).coerceAtLeast(0L)
        val endsAt = nowElapsedMs + remainingMs
        val cycle = IntervalCycleState(
            cycleId = persisted.cycleId,
            preset = persisted.preset,
            currentRound = round,
            totalRounds = persisted.totalRounds,
            phase = phase,
            phaseStartedAt = startedAt,
            phaseEndsAt = endsAt,
            packages = persisted.packages.toSet(),
            lockMode = persisted.lockMode,
        )
        return cycle to completedRounds
    }

    internal fun restoreRuleSession(
        persisted: PersistedRuleSession,
        nowElapsedMs: Long,
        nowWallMs: Long,
        savedBootCount: Int = -1,
        currentBootCount: Int = -1,
        savedElapsedMs: Long = -1L,
    ): FocusSession? {
        if (persisted.packages.isEmpty()) return null
        val (elapsedSinceStart, remaining) = if (canUseMonotonic(savedBootCount, currentBootCount, savedElapsedMs, nowElapsedMs, persisted.remainingMs)) {
            val delta = nowElapsedMs - savedElapsedMs
            val rem = persisted.remainingMs - delta
            if (rem <= 0L) return null
            val startedElapsed = if (persisted.elapsedSinceStartMs >= 0L) persisted.elapsedSinceStartMs + delta else (nowWallMs - persisted.wallStartMs).coerceAtLeast(0L)
            startedElapsed to rem
        } else {
            if (persisted.wallEndMs <= nowWallMs) return null
            (nowWallMs - persisted.wallStartMs).coerceAtLeast(0L) to (persisted.wallEndMs - nowWallMs).coerceAtLeast(1L)
        }
        return FocusSession(
            packages = persisted.packages.toSet(),
            startedAt = (nowElapsedMs - elapsedSinceStart).coerceAtLeast(0L),
            endsAt = nowElapsedMs + remaining,
            lockMode = persisted.lockMode,
        )
    }

    internal fun encodeMap(snapshot: PersistedFocusSnapshot): Map<String, Any?> = buildMap {
        put("savedBootCount", snapshot.savedBootCount)
        put("savedElapsedMs", snapshot.savedElapsedMs)
        snapshot.activePlaceRuleId?.let { put("activePlaceRuleId", it) }
        snapshot.quick?.let { q ->
            put(
                "quick",
                mapOf(
                    "packages" to q.packages.sorted(),
                    "wallStartMs" to q.wallStartMs,
                    "wallEndMs" to q.wallEndMs,
                    "lockMode" to q.lockMode.wire,
                    "remainingMs" to q.remainingMs,
                    "elapsedSinceStartMs" to q.elapsedSinceStartMs,
                ),
            )
        }
        snapshot.interval?.let { iv ->
            put(
                "interval",
                mapOf(
                    "cycleId" to iv.cycleId,
                    "preset" to iv.preset.wire,
                    "currentRound" to iv.currentRound,
                    "totalRounds" to iv.totalRounds,
                    "phase" to iv.phase.name,
                    "wallPhaseStartMs" to iv.wallPhaseStartMs,
                    "wallPhaseEndMs" to iv.wallPhaseEndMs,
                    "packages" to iv.packages.sorted(),
                    "lockMode" to iv.lockMode.wire,
                    "remainingMs" to iv.remainingMs,
                    "elapsedInPhaseMs" to iv.elapsedInPhaseMs,
                ),
            )
        }
        if (snapshot.ruleSessions.isNotEmpty()) {
            put(
                "ruleSessions",
                snapshot.ruleSessions.map { rs ->
                    mapOf(
                        "ruleId" to rs.ruleId,
                        "packages" to rs.packages.sorted(),
                        "wallStartMs" to rs.wallStartMs,
                        "wallEndMs" to rs.wallEndMs,
                        "lockMode" to rs.lockMode.wire,
                        "dayKey" to rs.dayKey,
                        "isPlace" to rs.isPlace,
                        "remainingMs" to rs.remainingMs,
                        "elapsedSinceStartMs" to rs.elapsedSinceStartMs,
                        "placeLatitude" to rs.placeLatitude,
                        "placeLongitude" to rs.placeLongitude,
                        "placeLabel" to rs.placeLabel,
                    )
                },
            )
        }
        if (snapshot.suppressedAutoStart.isNotEmpty()) {
            put("suppressedAutoStart", snapshot.suppressedAutoStart.toMap())
        }
        if (snapshot.suppressedDailyLimit.isNotEmpty()) {
            put("suppressedDailyLimit", snapshot.suppressedDailyLimit.toMap())
        }
    }

    internal fun decodeMap(map: Map<String, Any?>): PersistedFocusSnapshot {
        val savedBootCount = (map["savedBootCount"] as? Number)?.toInt() ?: -1
        val savedElapsedMs = (map["savedElapsedMs"] as? Number)?.toLong() ?: -1L
        val activePlaceRuleId = (map["activePlaceRuleId"] as? String)?.takeIf { it.isNotBlank() }

        @Suppress("UNCHECKED_CAST")
        val quickMap = map["quick"] as? Map<String, Any?>
        val quick = quickMap?.let { q ->
            val pkgs = (q["packages"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }?.toSet().orEmpty()
            val start = (q["wallStartMs"] as? Number)?.toLong() ?: return@let null
            val end = (q["wallEndMs"] as? Number)?.toLong() ?: return@let null
            val rem = (q["remainingMs"] as? Number)?.toLong() ?: -1L
            val elapsed = (q["elapsedSinceStartMs"] as? Number)?.toLong() ?: -1L
            if (pkgs.isEmpty() || end <= start) null
            else PersistedFocusSession(pkgs, start, end, FocusLockMode.fromWire(q["lockMode"] as? String), rem, elapsed)
        }

        @Suppress("UNCHECKED_CAST")
        val ivMap = map["interval"] as? Map<String, Any?>
        val interval = ivMap?.let { iv ->
            val pkgs = (iv["packages"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }?.toSet().orEmpty()
            val cycleId = (iv["cycleId"] as? String)?.takeIf { it.isNotBlank() } ?: return@let null
            val preset = IntervalPreset.fromWire(iv["preset"] as? String)
            val currentRound = (iv["currentRound"] as? Number)?.toInt() ?: return@let null
            val totalRounds = (iv["totalRounds"] as? Number)?.toInt() ?: return@let null
            val phase = runCatching { IntervalPhase.valueOf(iv["phase"] as String) }.getOrNull() ?: return@let null
            val start = (iv["wallPhaseStartMs"] as? Number)?.toLong() ?: return@let null
            val end = (iv["wallPhaseEndMs"] as? Number)?.toLong() ?: return@let null
            val rem = (iv["remainingMs"] as? Number)?.toLong() ?: -1L
            val elapsed = (iv["elapsedInPhaseMs"] as? Number)?.toLong() ?: -1L
            if (pkgs.isEmpty() || totalRounds !in preset.minRounds..preset.maxRounds || currentRound !in 1..totalRounds) null
            else PersistedIntervalState(cycleId, preset, currentRound, totalRounds, phase, start, end, pkgs, FocusLockMode.fromWire(iv["lockMode"] as? String), rem, elapsed)
        }

        val ruleList = (map["ruleSessions"] as? List<*>)?.mapNotNull { entry ->
            @Suppress("UNCHECKED_CAST")
            val rs = entry as? Map<String, Any?> ?: return@mapNotNull null
            val ruleId = (rs["ruleId"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val pkgs = (rs["packages"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }?.toSet().orEmpty()
            val start = (rs["wallStartMs"] as? Number)?.toLong() ?: return@mapNotNull null
            val end = (rs["wallEndMs"] as? Number)?.toLong() ?: return@mapNotNull null
            val dayKey = (rs["dayKey"] as? String).orEmpty()
            val isPlace = (rs["isPlace"] as? Boolean) ?: false
            val rem = (rs["remainingMs"] as? Number)?.toLong() ?: -1L
            val elapsed = (rs["elapsedSinceStartMs"] as? Number)?.toLong() ?: -1L
            val lat = (rs["placeLatitude"] as? Number)?.toDouble() ?: 0.0
            val lon = (rs["placeLongitude"] as? Number)?.toDouble() ?: 0.0
            val label = (rs["placeLabel"] as? String).orEmpty()
            if (pkgs.isEmpty() || end <= start) null
            else PersistedRuleSession(
                ruleId = ruleId,
                packages = pkgs,
                wallStartMs = start,
                wallEndMs = end,
                lockMode = FocusLockMode.fromWire(rs["lockMode"] as? String),
                dayKey = dayKey,
                isPlace = isPlace,
                remainingMs = rem,
                elapsedSinceStartMs = elapsed,
                placeLatitude = lat,
                placeLongitude = lon,
                placeLabel = label,
            )
        }.orEmpty()

        @Suppress("UNCHECKED_CAST")
        val autoSuppressed = (map["suppressedAutoStart"] as? Map<String, Any?>)
            ?.mapNotNull { (k, v) -> (v as? Number)?.toLong()?.let { k to it } }
            ?.toMap()
            .orEmpty()

        @Suppress("UNCHECKED_CAST")
        val limitSuppressed = (map["suppressedDailyLimit"] as? Map<String, Any?>)
            ?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }
            ?.toMap()
            .orEmpty()

        return PersistedFocusSnapshot(
            quick = quick,
            interval = interval,
            ruleSessions = ruleList,
            suppressedAutoStart = autoSuppressed,
            suppressedDailyLimit = limitSuppressed,
            savedBootCount = savedBootCount,
            savedElapsedMs = savedElapsedMs,
            activePlaceRuleId = activePlaceRuleId,
        )
    }

    private fun encodeJson(snapshot: PersistedFocusSnapshot): String {
        val root = JSONObject()
        root.put("savedBootCount", snapshot.savedBootCount)
        root.put("savedElapsedMs", snapshot.savedElapsedMs)
        snapshot.activePlaceRuleId?.let { root.put("activePlaceRuleId", it) }
        snapshot.quick?.let { q ->
            root.put(
                "quick",
                JSONObject()
                    .put("packages", JSONArray(q.packages.sorted()))
                    .put("wallStartMs", q.wallStartMs)
                    .put("wallEndMs", q.wallEndMs)
                    .put("lockMode", q.lockMode.wire)
                    .put("remainingMs", q.remainingMs)
                    .put("elapsedSinceStartMs", q.elapsedSinceStartMs),
            )
        }
        snapshot.interval?.let { iv ->
            root.put(
                "interval",
                JSONObject()
                    .put("cycleId", iv.cycleId)
                    .put("preset", iv.preset.wire)
                    .put("currentRound", iv.currentRound)
                    .put("totalRounds", iv.totalRounds)
                    .put("phase", iv.phase.name)
                    .put("wallPhaseStartMs", iv.wallPhaseStartMs)
                    .put("wallPhaseEndMs", iv.wallPhaseEndMs)
                    .put("packages", JSONArray(iv.packages.sorted()))
                    .put("lockMode", iv.lockMode.wire)
                    .put("remainingMs", iv.remainingMs)
                    .put("elapsedInPhaseMs", iv.elapsedInPhaseMs),
            )
        }
        if (snapshot.ruleSessions.isNotEmpty()) {
            val arr = JSONArray()
            snapshot.ruleSessions.forEach { rs ->
                arr.put(
                    JSONObject()
                        .put("ruleId", rs.ruleId)
                        .put("packages", JSONArray(rs.packages.sorted()))
                        .put("wallStartMs", rs.wallStartMs)
                        .put("wallEndMs", rs.wallEndMs)
                        .put("lockMode", rs.lockMode.wire)
                        .put("dayKey", rs.dayKey)
                        .put("isPlace", rs.isPlace)
                        .put("remainingMs", rs.remainingMs)
                        .put("elapsedSinceStartMs", rs.elapsedSinceStartMs)
                        .put("placeLatitude", rs.placeLatitude)
                        .put("placeLongitude", rs.placeLongitude)
                        .put("placeLabel", rs.placeLabel),
                )
            }
            root.put("ruleSessions", arr)
        }
        if (snapshot.suppressedAutoStart.isNotEmpty()) {
            val obj = JSONObject()
            snapshot.suppressedAutoStart.forEach { (k, v) -> obj.put(k, v) }
            root.put("suppressedAutoStart", obj)
        }
        if (snapshot.suppressedDailyLimit.isNotEmpty()) {
            val obj = JSONObject()
            snapshot.suppressedDailyLimit.forEach { (k, v) -> obj.put(k, v) }
            root.put("suppressedDailyLimit", obj)
        }
        return root.toString()
    }

    private fun decodeJson(raw: String): PersistedFocusSnapshot {
        val root = JSONObject(raw)
        val map = mutableMapOf<String, Any?>()
        if (root.has("savedBootCount")) map["savedBootCount"] = root.optInt("savedBootCount", -1)
        if (root.has("savedElapsedMs")) map["savedElapsedMs"] = root.optLong("savedElapsedMs", -1L)
        if (root.has("activePlaceRuleId")) map["activePlaceRuleId"] = root.optString("activePlaceRuleId").takeIf { it.isNotBlank() }
        root.optJSONObject("quick")?.let { q ->
            val pkgs = q.getJSONArray("packages")
            map["quick"] = mapOf(
                "packages" to (0 until pkgs.length()).map { pkgs.getString(it) },
                "wallStartMs" to q.getLong("wallStartMs"),
                "wallEndMs" to q.getLong("wallEndMs"),
                "lockMode" to q.optString("lockMode"),
                "remainingMs" to q.optLong("remainingMs", -1L),
                "elapsedSinceStartMs" to q.optLong("elapsedSinceStartMs", -1L),
            )
        }
        root.optJSONObject("interval")?.let { iv ->
            val pkgs = iv.getJSONArray("packages")
            map["interval"] = mapOf(
                "cycleId" to iv.getString("cycleId"),
                "preset" to iv.getString("preset"),
                "currentRound" to iv.getInt("currentRound"),
                "totalRounds" to iv.getInt("totalRounds"),
                "phase" to iv.getString("phase"),
                "wallPhaseStartMs" to iv.getLong("wallPhaseStartMs"),
                "wallPhaseEndMs" to iv.getLong("wallPhaseEndMs"),
                "packages" to (0 until pkgs.length()).map { pkgs.getString(it) },
                "lockMode" to iv.optString("lockMode"),
                "remainingMs" to iv.optLong("remainingMs", -1L),
                "elapsedInPhaseMs" to iv.optLong("elapsedInPhaseMs", -1L),
            )
        }
        root.optJSONArray("ruleSessions")?.let { arr ->
            map["ruleSessions"] = (0 until arr.length()).map { i ->
                val rs = arr.getJSONObject(i)
                val pkgs = rs.getJSONArray("packages")
                mapOf(
                    "ruleId" to rs.getString("ruleId"),
                    "packages" to (0 until pkgs.length()).map { pkgs.getString(it) },
                    "wallStartMs" to rs.getLong("wallStartMs"),
                    "wallEndMs" to rs.getLong("wallEndMs"),
                    "lockMode" to rs.optString("lockMode"),
                    "dayKey" to rs.optString("dayKey"),
                    "isPlace" to rs.optBoolean("isPlace", false),
                    "remainingMs" to rs.optLong("remainingMs", -1L),
                    "elapsedSinceStartMs" to rs.optLong("elapsedSinceStartMs", -1L),
                    "placeLatitude" to rs.optDouble("placeLatitude", 0.0),
                    "placeLongitude" to rs.optDouble("placeLongitude", 0.0),
                    "placeLabel" to rs.optString("placeLabel", ""),
                )
            }
        }
        root.optJSONObject("suppressedAutoStart")?.let { obj ->
            val out = mutableMapOf<String, Long>()
            obj.keys().forEach { k -> out[k] = obj.getLong(k) }
            map["suppressedAutoStart"] = out
        }
        root.optJSONObject("suppressedDailyLimit")?.let { obj ->
            val out = mutableMapOf<String, String>()
            obj.keys().forEach { k -> out[k] = obj.getString(k) }
            map["suppressedDailyLimit"] = out
        }
        return decodeMap(map)
    }
}
