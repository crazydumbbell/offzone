package com.exchip.offzone

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

enum class UsageEventType {
    FOREGROUND,
    BACKGROUND,
    SCREEN_OFF,
}

data class UsageEventSample(
    val packageName: String,
    val type: UsageEventType,
    val timestampMs: Long,
    val className: String? = null,
)

/**
 * Tracks per-package foreground usage today using Android UsageStatsManager when granted,
 * with a privacy-preserving local fallback fed by [FocusAccessibilityService].
 */
object UsageLimitTracker {
    private const val FALLBACK_PREFS = "daily_usage_fallback"
    private const val DAY_KEY_PREFIX = "day_"
    private const val FLUSH_INTERVAL_MS = 15_000L
    private const val MAX_CHUNK_MS = 12L * 3_600_000L
    private const val MAX_RETENTION_DAYS = 7L

    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val uid = context.applicationInfo.uid
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, context.packageName)
        } else {
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, uid, context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Measures shared foreground seconds today across [packages] using `UsageStatsManager`
     * when Usage Access is granted, or the local [FallbackAccumulator] otherwise.
     */
    fun measureTodaySeconds(
        context: Context,
        packages: Set<String>,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        nowWall: ZonedDateTime = ZonedDateTime.now(),
    ): Long {
        if (packages.isEmpty()) return 0L
        if (hasUsageAccess(context)) {
            val zone = nowWall.zone ?: ZoneId.systemDefault()
            val dayStartMs = nowWall.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            val nowMs = nowWall.toInstant().toEpochMilli().coerceAtLeast(dayStartMs)
            queryUsageStatsSeconds(context, packages, dayStartMs, nowMs)?.let { return it }
        }
        return FallbackAccumulator.todaySeconds(context, packages, nowElapsedMs, nowWall.toLocalDate())
    }

    private fun queryUsageStatsSeconds(
        context: Context,
        packages: Set<String>,
        dayStartMs: Long,
        nowMs: Long,
    ): Long? = runCatching {
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val events = manager.queryEvents(dayStartMs, nowMs) ?: return null
        val samples = mutableListOf<UsageEventSample>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val mappedType = mapEventType(event.eventType) ?: continue
            val pkg = event.packageName ?: continue
            if (mappedType == UsageEventType.SCREEN_OFF || pkg in packages) {
                samples.add(
                    UsageEventSample(
                        packageName = pkg,
                        type = mappedType,
                        timestampMs = event.timeStamp,
                        className = event.className,
                    ),
                )
            }
        }
        computeForegroundSecondsFromEvents(samples, packages, dayStartMs, nowMs)
    }.getOrNull()

    private fun mapEventType(eventType: Int): UsageEventType? = when (eventType) {
        UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventType.FOREGROUND
        UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventType.BACKGROUND
        16, 26 -> UsageEventType.SCREEN_OFF // SCREEN_NON_INTERACTIVE (API 28+), DEVICE_SHUTDOWN
        else -> null
    }

    /**
     * Pairs chronological foreground/background events per package and merges overlapping intervals
     * across [targetPackages] so shared budgets never double-count split-screen or multi-activity switches.
     */
    internal fun computeForegroundSecondsFromEvents(
        events: List<UsageEventSample>,
        targetPackages: Set<String>,
        dayStartMs: Long,
        nowMs: Long,
    ): Long {
        if (targetPackages.isEmpty() || nowMs <= dayStartMs) return 0L

        data class ActivePkg(var startMs: Long, val activeClasses: MutableSet<String> = mutableSetOf(), var openDepth: Int = 0)

        val activeByPackage = mutableMapOf<String, ActivePkg>()
        val intervals = mutableListOf<Pair<Long, Long>>()

        fun closePackage(pkg: String, endMs: Long) {
            val active = activeByPackage.remove(pkg) ?: return
            val clampedStart = active.startMs.coerceIn(dayStartMs, nowMs)
            val clampedEnd = endMs.coerceIn(clampedStart, nowMs)
            if (clampedEnd > clampedStart) {
                intervals.add(clampedStart to clampedEnd)
            }
        }

        for (sample in events.sortedBy { it.timestampMs }) {
            val ts = sample.timestampMs.coerceIn(dayStartMs, nowMs)
            when (sample.type) {
                UsageEventType.SCREEN_OFF -> {
                    activeByPackage.keys.toList().forEach { pkg -> closePackage(pkg, ts) }
                }
                UsageEventType.FOREGROUND -> {
                    if (sample.packageName !in targetPackages) continue
                    val state = activeByPackage.getOrPut(sample.packageName) { ActivePkg(startMs = ts) }
                    if (sample.className.isNullOrBlank()) {
                        state.openDepth++
                    } else {
                        state.activeClasses.add(sample.className)
                    }
                }
                UsageEventType.BACKGROUND -> {
                    if (sample.packageName !in targetPackages) continue
                    val state = activeByPackage[sample.packageName] ?: continue
                    if (sample.className.isNullOrBlank()) {
                        state.openDepth = (state.openDepth - 1).coerceAtLeast(0)
                    } else {
                        state.activeClasses.remove(sample.className)
                    }
                    if (state.activeClasses.isEmpty() && state.openDepth == 0) {
                        closePackage(sample.packageName, ts)
                    }
                }
            }
        }
        activeByPackage.keys.toList().forEach { pkg -> closePackage(pkg, nowMs) }

        if (intervals.isEmpty()) return 0L
        val sorted = intervals.sortedBy { it.first }
        var totalMs = 0L
        var currentStart = sorted.first().first
        var currentEnd = sorted.first().second
        for (i in 1 until sorted.size) {
            val (s, e) = sorted[i]
            if (s <= currentEnd) {
                if (e > currentEnd) currentEnd = e
            } else {
                totalMs += (currentEnd - currentStart)
                currentStart = s
                currentEnd = e
            }
        }
        totalMs += (currentEnd - currentStart)
        return (totalMs / 1000L).coerceAtLeast(0L)
    }

    internal interface BackingStore {
        fun readDayMap(dayKey: String): MutableMap<String, Long>
        fun writeDayMap(dayKey: String, map: Map<String, Long>, keepFromDayKey: String)
    }

    internal class PrefsBackingStore(private val prefs: SharedPreferences) : BackingStore {
        override fun readDayMap(dayKey: String): MutableMap<String, Long> {
            val raw = prefs.getString("$DAY_KEY_PREFIX$dayKey", null) ?: return mutableMapOf()
            val json = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            val out = mutableMapOf<String, Long>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                out[pkg] = json.optLong(pkg, 0L).coerceAtLeast(0L)
            }
            return out
        }

        override fun writeDayMap(dayKey: String, map: Map<String, Long>, keepFromDayKey: String) {
            val json = JSONObject()
            map.forEach { (pkg, sec) -> if (sec > 0L) json.put(pkg, sec) }
            val editor = prefs.edit().putString("$DAY_KEY_PREFIX$dayKey", json.toString())
            val minKey = "$DAY_KEY_PREFIX$keepFromDayKey"
            prefs.all.keys.filter { it.startsWith(DAY_KEY_PREFIX) && it < minKey }.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    /**
     * Local foreground-seconds accumulator fed by [FocusAccessibilityService] window changes,
     * screen-off broadcasts, and periodic 15s flushes so daily limits enforce without Usage Access.
     */
    internal class FallbackEngine(private val backing: BackingStore) {
        private var currentPackage: String? = null
        private var startedElapsedMs: Long = 0L
        private var lastFlushElapsedMs: Long = 0L
        private var activeDayKey: String? = null

        @Synchronized
        fun onForegroundPackage(packageName: String, nowElapsedMs: Long, today: LocalDate) {
            if (packageName.isBlank()) return
            val todayKey = FocusStatsStore.dayKey(today)
            if (currentPackage == packageName && activeDayKey == todayKey) {
                flushIfDue(nowElapsedMs, today)
                return
            }
            commitActiveSlice(nowElapsedMs, today)
            currentPackage = packageName
            startedElapsedMs = nowElapsedMs
            lastFlushElapsedMs = nowElapsedMs
            activeDayKey = todayKey
        }

        @Synchronized
        fun onScreenOff(nowElapsedMs: Long, today: LocalDate) {
            commitActiveSlice(nowElapsedMs, today)
            currentPackage = null
            startedElapsedMs = 0L
            lastFlushElapsedMs = 0L
            activeDayKey = null
        }

        @Synchronized
        fun flushIfDue(nowElapsedMs: Long, today: LocalDate) {
            val pkg = currentPackage ?: return
            val todayKey = FocusStatsStore.dayKey(today)
            if (activeDayKey != todayKey) {
                commitActiveSlice(nowElapsedMs, today)
                currentPackage = pkg
                startedElapsedMs = nowElapsedMs
                lastFlushElapsedMs = nowElapsedMs
                activeDayKey = todayKey
                return
            }
            if (nowElapsedMs - lastFlushElapsedMs >= FLUSH_INTERVAL_MS) {
                val committedSeconds = commitActiveSlice(nowElapsedMs, today)
                currentPackage = pkg
                // Preserve sub-second remainder across periodic flushes on the same day to avoid cumulative undercount.
                startedElapsedMs += committedSeconds * 1000L
                lastFlushElapsedMs = nowElapsedMs
                activeDayKey = todayKey
            }
        }

        @Synchronized
        fun todaySeconds(packages: Set<String>, nowElapsedMs: Long, today: LocalDate): Long {
            if (packages.isEmpty()) return 0L
            val todayKey = FocusStatsStore.dayKey(today)
            val saved = backing.readDayMap(todayKey)
            var total = packages.sumOf { saved[it] ?: 0L }
            val activePkg = currentPackage
            if (activePkg != null && activePkg in packages && activeDayKey == todayKey) {
                val liveMs = (nowElapsedMs - startedElapsedMs).coerceIn(0L, MAX_CHUNK_MS)
                total += liveMs / 1000L
            }
            return total.coerceAtLeast(0L)
        }

        private fun commitActiveSlice(nowElapsedMs: Long, today: LocalDate): Long {
            val pkg = currentPackage ?: return 0L
            val dayKey = activeDayKey ?: FocusStatsStore.dayKey(today)
            val deltaSeconds = ((nowElapsedMs - startedElapsedMs).coerceIn(0L, MAX_CHUNK_MS)) / 1000L
            if (deltaSeconds <= 0L) return 0L
            val map = backing.readDayMap(dayKey)
            map[pkg] = (map[pkg] ?: 0L) + deltaSeconds
            val keepFrom = FocusStatsStore.dayKey(today.minusDays(MAX_RETENTION_DAYS))
            backing.writeDayMap(dayKey, map, keepFrom)
            return deltaSeconds
        }
    }

    object FallbackAccumulator {
        @Volatile
        private var engine: FallbackEngine? = null

        private fun engine(context: Context): FallbackEngine =
            engine ?: synchronized(this) {
                engine ?: FallbackEngine(
                    PrefsBackingStore(
                        context.applicationContext.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE),
                    ),
                ).also { engine = it }
            }

        fun onForegroundPackage(
            context: Context,
            packageName: String,
            nowElapsedMs: Long = SystemClock.elapsedRealtime(),
            today: LocalDate = LocalDate.now(),
        ) = engine(context).onForegroundPackage(packageName, nowElapsedMs, today)

        fun onScreenOff(
            context: Context,
            nowElapsedMs: Long = SystemClock.elapsedRealtime(),
            today: LocalDate = LocalDate.now(),
        ) = engine(context).onScreenOff(nowElapsedMs, today)

        fun flushIfDue(
            context: Context,
            nowElapsedMs: Long = SystemClock.elapsedRealtime(),
            today: LocalDate = LocalDate.now(),
        ) = engine(context).flushIfDue(nowElapsedMs, today)

        fun todaySeconds(
            context: Context,
            packages: Set<String>,
            nowElapsedMs: Long = SystemClock.elapsedRealtime(),
            today: LocalDate = LocalDate.now(),
        ): Long = engine(context).todaySeconds(packages, nowElapsedMs, today)
    }
}
