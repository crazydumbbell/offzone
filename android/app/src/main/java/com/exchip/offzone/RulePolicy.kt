package com.exchip.offzone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

enum class FocusLockMode(val wire: String) {
    DEEP_LOCK("deepLock"),
    COOLDOWN("cooldown"),
    FLEXIBLE("flexible");

    companion object {
        const val COOLDOWN_SECONDS = 45
        fun fromWire(value: String?): FocusLockMode =
            entries.firstOrNull { it.wire == value } ?: COOLDOWN
    }
}

data class FocusStatsSnapshot(
    val todayMinutes: Int = 0,
    val totalMinutes: Int = 0,
    val completedSessions: Int = 0,
    val streakDays: Int = 0,
)

object FocusStatsStore {
    private const val PREFS_NAME = "focus_stats"
    private const val KEY_DAILY = "daily_minutes"
    private const val KEY_SESSIONS = "total_sessions"
    private const val KEY_RECORDED = "recorded_keys"

    fun dayKey(date: LocalDate): String =
        "%04d-%02d-%02d".format(date.year, date.monthValue, date.dayOfMonth)

    fun recordCompletedSession(
        context: Context,
        sessionKey: String,
        minutes: Int,
        endedDate: LocalDate = LocalDate.now(),
    ) {
        val clamped = minutes.coerceIn(0, 24 * 60)
        if (clamped <= 0 || sessionKey.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val recordedJson = runCatching { JSONArray(prefs.getString(KEY_RECORDED, "[]") ?: "[]") }.getOrDefault(JSONArray())
        val recorded = (0 until recordedJson.length()).map { recordedJson.optString(it) }.toMutableList()
        if (sessionKey in recorded) return
        recorded.add(sessionKey)
        val trimmed = if (recorded.size > 96) recorded.takeLast(96) else recorded

        val dailyJson = runCatching { JSONObject(prefs.getString(KEY_DAILY, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val key = dayKey(endedDate)
        dailyJson.put(key, dailyJson.optInt(key, 0) + clamped)

        prefs.edit()
            .putString(KEY_RECORDED, JSONArray(trimmed).toString())
            .putString(KEY_DAILY, dailyJson.toString())
            .putInt(KEY_SESSIONS, prefs.getInt(KEY_SESSIONS, 0) + 1)
            .apply()
    }

    fun snapshot(context: Context, today: LocalDate = LocalDate.now()): FocusStatsSnapshot {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dailyJson = runCatching { JSONObject(prefs.getString(KEY_DAILY, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val daily = mutableMapOf<String, Int>()
        val keys = dailyJson.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            daily[k] = dailyJson.optInt(k, 0).coerceAtLeast(0)
        }
        val completedSessions = prefs.getInt(KEY_SESSIONS, 0).coerceAtLeast(0)
        return computeSnapshot(daily, completedSessions, today)
    }

    internal fun computeSnapshot(
        dailyMinutes: Map<String, Int>,
        completedSessions: Int,
        today: LocalDate,
    ): FocusStatsSnapshot {
        val todayMinutes = dailyMinutes[dayKey(today)]?.coerceAtLeast(0) ?: 0
        val totalMinutes = dailyMinutes.values.sumOf { it.coerceAtLeast(0) }
        var streak = 0
        var cursor: LocalDate? = when {
            todayMinutes > 0 -> today
            (dailyMinutes[dayKey(today.minusDays(1))] ?: 0) > 0 -> today.minusDays(1)
            else -> null
        }
        while (cursor != null && (dailyMinutes[dayKey(cursor)] ?: 0) > 0) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return FocusStatsSnapshot(
            todayMinutes = todayMinutes,
            totalMinutes = totalMinutes,
            completedSessions = completedSessions.coerceAtLeast(0),
            streakDays = streak,
        )
    }
}

data class FocusRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val packages: Set<String>,
    val startMinutes: Int,
    val endMinutes: Int,
    val latitude: Double,
    val longitude: Double,
    val placeLabel: String = "",
    /** Bit (DayOfWeek.value - 1). An overnight occurrence belongs to the day it starts. */
    val days: Int = RulePolicy.EVERY_DAY,
    /** Time-only rule: no place, never reads location; still starts only with an explicit Start focus inside its schedule. */
    val anywhere: Boolean = false,
    val lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
) {
    fun valid(): Boolean = id.isNotBlank() && name.isNotBlank() && name.length <= 120 &&
        packages.isNotEmpty() && packages.none { it.isBlank() } &&
        startMinutes in 0..1439 && endMinutes in 0..1439 &&
        RulePolicy.intervalMinutes(startMinutes, endMinutes) >= 15 && days in 1..RulePolicy.EVERY_DAY &&
        latitude.isFinite() && latitude in -90.0..90.0 && longitude.isFinite() && longitude in -180.0..180.0
}

object RulePolicy {
    const val EVERY_DAY = 0x7F
    const val WEEKDAYS = 0x1F
    fun dayOn(days: Int, day: DayOfWeek) = days and (1 shl (day.value - 1)) != 0
    fun intervalMinutes(start: Int, end: Int) = (end - start + 1440) % 1440
    fun scheduleActive(minute: Int, start: Int, end: Int): Boolean =
        minute in 0..1439 && start in 0..1439 && end in 0..1439 && start != end &&
            if (start < end) minute >= start && minute < end else minute >= start || minute < end
    fun scheduleActive(rule: FocusRule, now: ZonedDateTime = ZonedDateTime.now()): Boolean {
        val minute = now.hour * 60 + now.minute
        if (!scheduleActive(minute, rule.startMinutes, rule.endMinutes)) return false
        val carried = rule.startMinutes > rule.endMinutes && minute < rule.endMinutes
        return dayOn(rule.days, if (carried) now.dayOfWeek.minus(1) else now.dayOfWeek)
    }
    fun nextStart(rule: FocusRule, now: ZonedDateTime = ZonedDateTime.now()): ZonedDateTime? =
        (0L..7L).map { now.toLocalDate().plusDays(it) }.filter { dayOn(rule.days, it.dayOfWeek) }
            .map { it.atTime(rule.startMinutes / 60, rule.startMinutes % 60).atZone(now.zone) }
            .firstOrNull { it.isAfter(now) }
    fun scheduleEnd(rule: FocusRule, now: ZonedDateTime = ZonedDateTime.now()): ZonedDateTime {
        var end = now.toLocalDate().atTime(rule.endMinutes / 60, rule.endMinutes % 60).atZone(now.zone)
        if (!end.isAfter(now)) end = now.toLocalDate().plusDays(1)
            .atTime(rule.endMinutes / 60, rule.endMinutes % 60).atZone(now.zone)
        return end
    }
    /** Boundary hysteresis can retain presence, but cannot invent an arrival. */
    fun presence(distance: Double, accuracy: Double, ageMillis: Long, wasInside: Boolean): Boolean? {
        if (!distance.isFinite() || distance < 0 || !accuracy.isFinite() || accuracy !in 0.0..100.0 || ageMillis !in 0..30_000) return null
        if (distance + accuracy <= 150) return true
        if (distance - accuracy > 200) return false
        return wasInside
    }
}
