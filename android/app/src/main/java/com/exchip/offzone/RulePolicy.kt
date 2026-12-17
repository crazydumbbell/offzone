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

enum class RuleKind(val wire: String) {
    SCHEDULE("schedule"),
    DAILY_LIMIT("dailyLimit"),
    OPEN_LIMIT("openLimit");

    companion object {
        fun fromWire(value: String?): RuleKind =
            entries.firstOrNull { it.wire == value } ?: SCHEDULE
    }
}

enum class SmartTemplateId(val wire: String) {
    DEEP_WORK("deepWork"),
    SLEEP_SHIELD("sleepShield"),
    SOCIAL_LIMIT("socialLimit"),
    STUDY_ZONE("studyZone");

    companion object {
        fun fromWire(value: String?): SmartTemplateId? =
            entries.firstOrNull { it.wire == value }
    }
}

data class SmartRuleTemplate(
    val id: String,
    val templateId: SmartTemplateId,
    val titleRes: Int,
    val kind: RuleKind,
    val startMinutes: Int,
    val endMinutes: Int,
    val dailyLimitMinutes: Int,
    val days: Int,
    val requiresPlaceByDefault: Boolean,
    val lockMode: FocusLockMode,
    val autoStart: Boolean,
) {
    val anywhereDefault: Boolean get() = !requiresPlaceByDefault

    /** Creates a draft [FocusRule] pre-populated from this template. */
    fun toRule(
        name: String,
        packages: Set<String> = emptySet(),
        id: String = UUID.randomUUID().toString(),
    ): FocusRule = FocusRule(
        id = id,
        name = name,
        packages = packages,
        startMinutes = startMinutes,
        endMinutes = endMinutes,
        latitude = 0.0,
        longitude = 0.0,
        placeLabel = "",
        days = days,
        anywhere = !requiresPlaceByDefault,
        lockMode = lockMode,
        kind = kind,
        dailyLimitMinutes = dailyLimitMinutes,
        autoStart = autoStart,
        templateId = this.id,
    )

    companion object {
        val deepWork = SmartRuleTemplate(
            id = SmartTemplateId.DEEP_WORK.wire,
            templateId = SmartTemplateId.DEEP_WORK,
            titleRes = R.string.template_deep_work,
            kind = RuleKind.SCHEDULE,
            startMinutes = 9 * 60,
            endMinutes = 12 * 60,
            dailyLimitMinutes = 30,
            days = RulePolicy.WEEKDAYS,
            requiresPlaceByDefault = false,
            lockMode = FocusLockMode.DEEP_LOCK,
            autoStart = false,
        )

        val sleepShield = SmartRuleTemplate(
            id = SmartTemplateId.SLEEP_SHIELD.wire,
            templateId = SmartTemplateId.SLEEP_SHIELD,
            titleRes = R.string.template_sleep_shield,
            kind = RuleKind.SCHEDULE,
            startMinutes = 23 * 60,
            endMinutes = 7 * 60,
            dailyLimitMinutes = 30,
            days = RulePolicy.EVERY_DAY,
            requiresPlaceByDefault = false,
            lockMode = FocusLockMode.COOLDOWN,
            autoStart = true,
        )

        val socialLimit = SmartRuleTemplate(
            id = SmartTemplateId.SOCIAL_LIMIT.wire,
            templateId = SmartTemplateId.SOCIAL_LIMIT,
            titleRes = R.string.template_social_limit,
            kind = RuleKind.DAILY_LIMIT,
            startMinutes = 0,
            endMinutes = 1439,
            dailyLimitMinutes = 30,
            days = RulePolicy.EVERY_DAY,
            requiresPlaceByDefault = false,
            lockMode = FocusLockMode.COOLDOWN,
            autoStart = false,
        )

        val studyZone = SmartRuleTemplate(
            id = SmartTemplateId.STUDY_ZONE.wire,
            templateId = SmartTemplateId.STUDY_ZONE,
            titleRes = R.string.template_study_zone,
            kind = RuleKind.SCHEDULE,
            startMinutes = 9 * 60,
            endMinutes = 21 * 60,
            dailyLimitMinutes = 30,
            days = RulePolicy.EVERY_DAY,
            requiresPlaceByDefault = true,
            lockMode = FocusLockMode.DEEP_LOCK,
            autoStart = false,
        )

        val all: List<SmartRuleTemplate> = listOf(deepWork, sleepShield, socialLimit, studyZone)

        fun byId(id: String?): SmartRuleTemplate? = all.firstOrNull { it.id == id }
    }
}

data class FocusStatsSnapshot(
    val todayMinutes: Int = 0,
    val totalMinutes: Int = 0,
    val completedSessions: Int = 0,
    val streakDays: Int = 0,
)

data class DailyFocusPoint(
    val dayKey: String,
    val date: LocalDate,
    val minutes: Int,
    val sessions: Int,
)

data class FocusInsightsSnapshot(
    val todayMinutes: Int = 0,
    val weekMinutes: Int = 0,
    val totalMinutes: Int = 0,
    val completedSessions: Int = 0,
    val earlyExitCount: Int = 0,
    val streakDays: Int = 0,
    val completionRatePercent: Int? = null,
    val last7Days: List<DailyFocusPoint> = emptyList(),
)

object FocusStatsStore {
    private const val PREFS_NAME = "focus_stats"
    private const val KEY_DAILY = "daily_minutes"
    private const val KEY_DAILY_SESSIONS = "daily_sessions"
    private const val KEY_SESSIONS = "total_sessions"
    private const val KEY_EARLY_EXITS = "early_exits"
    private const val KEY_RECORDED = "recorded_keys"

    internal interface StatsStorage {
        fun getRecordedKeys(): List<String>
        fun setRecordedKeys(keys: List<String>)
        fun getDailyMinutes(): MutableMap<String, Int>
        fun setDailyMinutes(map: Map<String, Int>)
        fun getDailySessions(): MutableMap<String, Int>
        fun setDailySessions(map: Map<String, Int>)
        fun getTotalSessions(): Int
        fun setTotalSessions(value: Int)
        fun getEarlyExits(): Int
        fun setEarlyExits(value: Int)
    }

    internal class InMemoryStatsStorage : StatsStorage {
        private val recorded = mutableListOf<String>()
        private val minutes = mutableMapOf<String, Int>()
        private val sessions = mutableMapOf<String, Int>()
        private var totalSessions = 0
        private var earlyExits = 0

        override fun getRecordedKeys(): List<String> = recorded.toList()
        override fun setRecordedKeys(keys: List<String>) {
            recorded.clear()
            recorded.addAll(keys)
        }
        override fun getDailyMinutes(): MutableMap<String, Int> = minutes.toMutableMap()
        override fun setDailyMinutes(map: Map<String, Int>) {
            minutes.clear()
            minutes.putAll(map)
        }
        override fun getDailySessions(): MutableMap<String, Int> = sessions.toMutableMap()
        override fun setDailySessions(map: Map<String, Int>) {
            sessions.clear()
            sessions.putAll(map)
        }
        override fun getTotalSessions(): Int = totalSessions
        override fun setTotalSessions(value: Int) { totalSessions = value }
        override fun getEarlyExits(): Int = earlyExits
        override fun setEarlyExits(value: Int) { earlyExits = value }
    }

    private fun storage(context: Context): StatsStorage {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return object : StatsStorage {
            override fun getRecordedKeys(): List<String> {
                val arr = runCatching { JSONArray(prefs.getString(KEY_RECORDED, "[]") ?: "[]") }.getOrDefault(JSONArray())
                return (0 until arr.length()).map { arr.optString(it) }
            }
            override fun setRecordedKeys(keys: List<String>) {
                prefs.edit().putString(KEY_RECORDED, JSONArray(keys).toString()).apply()
            }
            override fun getDailyMinutes(): MutableMap<String, Int> = readIntMap(prefs.getString(KEY_DAILY, "{}")).toMutableMap()
            override fun setDailyMinutes(map: Map<String, Int>) {
                prefs.edit().putString(KEY_DAILY, JSONObject(map).toString()).apply()
            }
            override fun getDailySessions(): MutableMap<String, Int> = readIntMap(prefs.getString(KEY_DAILY_SESSIONS, "{}")).toMutableMap()
            override fun setDailySessions(map: Map<String, Int>) {
                prefs.edit().putString(KEY_DAILY_SESSIONS, JSONObject(map).toString()).apply()
            }
            override fun getTotalSessions(): Int = prefs.getInt(KEY_SESSIONS, 0).coerceAtLeast(0)
            override fun setTotalSessions(value: Int) {
                prefs.edit().putInt(KEY_SESSIONS, value).apply()
            }
            override fun getEarlyExits(): Int = prefs.getInt(KEY_EARLY_EXITS, 0).coerceAtLeast(0)
            override fun setEarlyExits(value: Int) {
                prefs.edit().putInt(KEY_EARLY_EXITS, value).apply()
            }
        }
    }

    fun dayKey(date: LocalDate): String =
        "%04d-%02d-%02d".format(date.year, date.monthValue, date.dayOfMonth)

    @Synchronized
    fun recordCompletedSession(
        context: Context,
        sessionKey: String,
        minutes: Int,
        endedDate: LocalDate = LocalDate.now(),
    ) {
        val clamped = minutes.coerceIn(0, 24 * 60)
        if (clamped <= 0 || sessionKey.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString(KEY_RECORDED, "[]") ?: "[]") }.getOrDefault(JSONArray())
        val recorded = (0 until arr.length()).mapTo(mutableListOf()) { arr.optString(it) }
        if (sessionKey in recorded) return
        recorded.add(sessionKey)
        val trimmed = if (recorded.size > 96) recorded.takeLast(96) else recorded

        val key = dayKey(endedDate)
        val dailyMinutes = readIntMap(prefs.getString(KEY_DAILY, "{}")).toMutableMap()
        dailyMinutes[key] = (dailyMinutes[key] ?: 0) + clamped
        val dailySessions = readIntMap(prefs.getString(KEY_DAILY_SESSIONS, "{}")).toMutableMap()
        dailySessions[key] = (dailySessions[key] ?: 0) + 1
        val nextTotal = prefs.getInt(KEY_SESSIONS, 0).coerceAtLeast(0) + 1

        prefs.edit()
            .putString(KEY_RECORDED, JSONArray(trimmed).toString())
            .putString(KEY_DAILY, JSONObject(dailyMinutes).toString())
            .putString(KEY_DAILY_SESSIONS, JSONObject(dailySessions).toString())
            .putInt(KEY_SESSIONS, nextTotal)
            .apply()
    }

    internal fun recordCompletedSession(
        store: StatsStorage,
        sessionKey: String,
        minutes: Int,
        endedDate: LocalDate = LocalDate.now(),
    ) {
        val clamped = minutes.coerceIn(0, 24 * 60)
        if (clamped <= 0 || sessionKey.isBlank()) return
        val recorded = store.getRecordedKeys().toMutableList()
        if (sessionKey in recorded) return
        recorded.add(sessionKey)
        val trimmed = if (recorded.size > 96) recorded.takeLast(96) else recorded

        val key = dayKey(endedDate)
        val dailyMinutes = store.getDailyMinutes()
        dailyMinutes[key] = (dailyMinutes[key] ?: 0) + clamped

        val dailySessions = store.getDailySessions()
        dailySessions[key] = (dailySessions[key] ?: 0) + 1

        store.setRecordedKeys(trimmed)
        store.setDailyMinutes(dailyMinutes)
        store.setDailySessions(dailySessions)
        store.setTotalSessions(store.getTotalSessions() + 1)
    }

    /** Records a user-initiated early exit from an active focus session. */
    @Synchronized
    fun recordEarlyExit(context: Context) = recordEarlyExit(storage(context))

    internal fun recordEarlyExit(store: StatsStorage) {
        store.setEarlyExits(store.getEarlyExits().coerceAtLeast(0) + 1)
    }

    fun snapshot(context: Context, today: LocalDate = LocalDate.now()): FocusStatsSnapshot =
        snapshot(storage(context), today)

    internal fun snapshot(store: StatsStorage, today: LocalDate = LocalDate.now()): FocusStatsSnapshot =
        computeSnapshot(store.getDailyMinutes(), store.getTotalSessions(), today)

    fun insightsSnapshot(context: Context, today: LocalDate = LocalDate.now()): FocusInsightsSnapshot =
        insightsSnapshot(storage(context), today)

    internal fun insightsSnapshot(store: StatsStorage, today: LocalDate = LocalDate.now()): FocusInsightsSnapshot =
        computeInsightsSnapshot(
            dailyMinutes = store.getDailyMinutes(),
            dailySessions = store.getDailySessions(),
            completedSessions = store.getTotalSessions(),
            earlyExitCount = store.getEarlyExits(),
            today = today,
        )

    private fun readIntMap(raw: String?): Map<String, Int> {
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrDefault(JSONObject())
        val map = mutableMapOf<String, Int>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = json.optInt(k, 0).coerceAtLeast(0)
        }
        return map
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

    internal fun computeInsightsSnapshot(
        dailyMinutes: Map<String, Int>,
        dailySessions: Map<String, Int>,
        completedSessions: Int,
        earlyExitCount: Int,
        today: LocalDate,
    ): FocusInsightsSnapshot {
        val base = computeSnapshot(dailyMinutes, completedSessions, today)
        val safeExits = earlyExitCount.coerceAtLeast(0)
        val attempts = base.completedSessions + safeExits
        val rate = if (attempts == 0) null else ((base.completedSessions * 100 + attempts / 2) / attempts).coerceIn(0, 100)
        val last7Days = (6L downTo 0L).map { offset ->
            val date = today.minusDays(offset)
            val key = dayKey(date)
            DailyFocusPoint(
                dayKey = key,
                date = date,
                minutes = dailyMinutes[key]?.coerceAtLeast(0) ?: 0,
                sessions = dailySessions[key]?.coerceAtLeast(0) ?: 0,
            )
        }
        return FocusInsightsSnapshot(
            todayMinutes = base.todayMinutes,
            weekMinutes = last7Days.sumOf { it.minutes },
            totalMinutes = base.totalMinutes,
            completedSessions = base.completedSessions,
            earlyExitCount = safeExits,
            streakDays = base.streakDays,
            completionRatePercent = rate,
            last7Days = last7Days,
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
    /** Time-only rule: no place, never reads location; starts on explicit Start focus unless [autoStart] is enabled. */
    val anywhere: Boolean = false,
    val lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
    val kind: RuleKind = RuleKind.SCHEDULE,
    val dailyLimitMinutes: Int = 30,
    val autoStart: Boolean = false,
    val templateId: String? = null,
    val dailyOpenLimit: Int = 3,
    val perAppOpenLimits: Map<String, Int> = emptyMap(),
) {
    val effectiveDailyLimitMinutes: Int
        get() = dailyLimitMinutes.coerceIn(5, 12 * 60)

    val effectiveDailyOpenLimit: Int
        get() = dailyOpenLimit.coerceIn(1, 50)

    fun openLimitFor(packageName: String): Int =
        (perAppOpenLimits[packageName] ?: dailyOpenLimit).coerceIn(1, 50)

    val isAutoStartSchedule: Boolean
        get() = kind == RuleKind.SCHEDULE && anywhere && autoStart

    fun valid(): Boolean {
        val baseValid = id.isNotBlank() && name.isNotBlank() && name.length <= 120 &&
            packages.isNotEmpty() && packages.none { it.isBlank() } &&
            days in 1..RulePolicy.EVERY_DAY &&
            latitude.isFinite() && latitude in -90.0..90.0 &&
            longitude.isFinite() && longitude in -180.0..180.0
        if (!baseValid) return false
        return when (kind) {
            RuleKind.DAILY_LIMIT -> dailyLimitMinutes in 5..720 &&
                startMinutes in 0..1439 && endMinutes in 0..1439
            RuleKind.OPEN_LIMIT -> dailyOpenLimit in 1..50 &&
                perAppOpenLimits.all { (pkg, limit) -> pkg.isNotBlank() && limit in 1..50 } &&
                startMinutes in 0..1439 && endMinutes in 0..1439
            RuleKind.SCHEDULE -> startMinutes in 0..1439 && endMinutes in 0..1439 &&
                RulePolicy.intervalMinutes(startMinutes, endMinutes) >= 15
        }
    }
}

object RulePolicy {
    const val EVERY_DAY = 0x7F
    const val WEEKDAYS = 0x1F
    const val MAX_ENABLED_RULES = 10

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

    /** Returns the wall-clock start of the currently active schedule occurrence, or null if inactive. */
    fun scheduleOccurrenceStart(rule: FocusRule, now: ZonedDateTime = ZonedDateTime.now()): ZonedDateTime? {
        if (!scheduleActive(rule, now)) return null
        val minute = now.hour * 60 + now.minute
        val carried = rule.startMinutes > rule.endMinutes && minute < rule.endMinutes
        val startDate = if (carried) now.toLocalDate().minusDays(1) else now.toLocalDate()
        return startDate.atTime(rule.startMinutes / 60, rule.startMinutes % 60).atZone(now.zone)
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
