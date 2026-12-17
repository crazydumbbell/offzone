package com.exchip.offzone

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

data class PersistedFocusSession(
    val packages: Set<String>,
    val wallStartMs: Long,
    val wallEndMs: Long,
    val lockMode: FocusLockMode,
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
)

data class PersistedRuleSession(
    val ruleId: String,
    val packages: Set<String>,
    val wallStartMs: Long,
    val wallEndMs: Long,
    val lockMode: FocusLockMode,
    val dayKey: String,
    val isPlace: Boolean = false,
)

data class PersistedFocusSnapshot(
    val quick: PersistedFocusSession? = null,
    val interval: PersistedIntervalState? = null,
    val ruleSessions: List<PersistedRuleSession> = emptyList(),
    val suppressedAutoStart: Map<String, Long> = emptyMap(),
    val suppressedDailyLimit: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = quick == null && interval == null && ruleSessions.isEmpty() &&
            suppressedAutoStart.isEmpty() && suppressedDailyLimit.isEmpty()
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
 * Wall-clock-backed persistence for active focus sessions so Deep Lock, Quick Focus,
 * Interval cycles, and TimeOnly/DailyLimit sessions survive process death, accessibility
 * reconnects, and device reboots until their scheduled wall-clock end time.
 */
object FocusPersistence {
    private const val PREFS_NAME = "active_focus_sessions"
    private const val KEY_SNAPSHOT = "snapshot"

    fun load(context: Context): PersistedFocusSnapshot {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SNAPSHOT, null)
            ?: return PersistedFocusSnapshot()
        return runCatching { decodeJson(raw) }.getOrElse { PersistedFocusSnapshot() }
    }

    fun save(context: Context, snapshot: PersistedFocusSnapshot): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (snapshot.isEmpty) {
            return prefs.edit().remove(KEY_SNAPSHOT).commit()
        }
        return prefs.edit().putString(KEY_SNAPSHOT, encodeJson(snapshot)).commit()
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) {
            remove(KEY_SNAPSHOT)
        }
    }

    internal fun restoreQuickSession(
        persisted: PersistedFocusSession?,
        nowElapsedMs: Long,
        nowWallMs: Long,
    ): FocusSession? {
        if (persisted == null || persisted.packages.isEmpty() || persisted.wallEndMs <= nowWallMs) return null
        val elapsedSinceStart = (nowWallMs - persisted.wallStartMs).coerceAtLeast(0L)
        val remaining = (persisted.wallEndMs - nowWallMs).coerceAtLeast(1L)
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
    ): Pair<IntervalCycleState?, List<Int>> {
        if (persisted == null || persisted.packages.isEmpty()) return null to emptyList()
        if (persisted.totalRounds !in persisted.preset.minRounds..persisted.preset.maxRounds) return null to emptyList()
        if (persisted.currentRound !in 1..persisted.totalRounds) return null to emptyList()

        // Fast-forward completed phases in wall-clock time so small post-reboot elapsedRealtime values stay exact.
        var phase = persisted.phase
        var round = persisted.currentRound
        var wallStart = persisted.wallPhaseStartMs
        var wallEnd = persisted.wallPhaseEndMs
        val completedRounds = mutableListOf<Int>()

        while (wallEnd <= nowWallMs) {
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

        val elapsedInPhase = (nowWallMs - wallStart).coerceAtLeast(0L)
        val remainingMs = (wallEnd - nowWallMs).coerceAtLeast(1L)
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
    ): FocusSession? {
        if (persisted.packages.isEmpty() || persisted.wallEndMs <= nowWallMs) return null
        val elapsedSinceStart = (nowWallMs - persisted.wallStartMs).coerceAtLeast(0L)
        val remaining = (persisted.wallEndMs - nowWallMs).coerceAtLeast(1L)
        return FocusSession(
            packages = persisted.packages.toSet(),
            startedAt = (nowElapsedMs - elapsedSinceStart).coerceAtLeast(0L),
            endsAt = nowElapsedMs + remaining,
            lockMode = persisted.lockMode,
        )
    }

    internal fun encodeMap(snapshot: PersistedFocusSnapshot): Map<String, Any?> = buildMap {
        snapshot.quick?.let { q ->
            put(
                "quick",
                mapOf(
                    "packages" to q.packages.sorted(),
                    "wallStartMs" to q.wallStartMs,
                    "wallEndMs" to q.wallEndMs,
                    "lockMode" to q.lockMode.wire,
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
        @Suppress("UNCHECKED_CAST")
        val quickMap = map["quick"] as? Map<String, Any?>
        val quick = quickMap?.let { q ->
            val pkgs = (q["packages"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }?.toSet().orEmpty()
            val start = (q["wallStartMs"] as? Number)?.toLong() ?: return@let null
            val end = (q["wallEndMs"] as? Number)?.toLong() ?: return@let null
            if (pkgs.isEmpty() || end <= start) null
            else PersistedFocusSession(pkgs, start, end, FocusLockMode.fromWire(q["lockMode"] as? String))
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
            if (pkgs.isEmpty() || totalRounds !in preset.minRounds..preset.maxRounds || currentRound !in 1..totalRounds) null
            else PersistedIntervalState(cycleId, preset, currentRound, totalRounds, phase, start, end, pkgs, FocusLockMode.fromWire(iv["lockMode"] as? String))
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
            if (pkgs.isEmpty() || end <= start) null
            else PersistedRuleSession(ruleId, pkgs, start, end, FocusLockMode.fromWire(rs["lockMode"] as? String), dayKey, isPlace)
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

        return PersistedFocusSnapshot(quick, interval, ruleList, autoSuppressed, limitSuppressed)
    }

    private fun encodeJson(snapshot: PersistedFocusSnapshot): String {
        val root = JSONObject()
        snapshot.quick?.let { q ->
            root.put(
                "quick",
                JSONObject()
                    .put("packages", JSONArray(q.packages.sorted()))
                    .put("wallStartMs", q.wallStartMs)
                    .put("wallEndMs", q.wallEndMs)
                    .put("lockMode", q.lockMode.wire),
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
                    .put("lockMode", iv.lockMode.wire),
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
                        .put("isPlace", rs.isPlace),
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
        root.optJSONObject("quick")?.let { q ->
            val pkgs = q.getJSONArray("packages")
            map["quick"] = mapOf(
                "packages" to (0 until pkgs.length()).map { pkgs.getString(it) },
                "wallStartMs" to q.getLong("wallStartMs"),
                "wallEndMs" to q.getLong("wallEndMs"),
                "lockMode" to q.optString("lockMode"),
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
