package com.exchip.offzone

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class MultiRuleEngineTest {
    private class FakeUsageBackingStore : UsageLimitTracker.BackingStore {
        val days = mutableMapOf<String, MutableMap<String, Long>>()

        override fun readDayMap(dayKey: String): MutableMap<String, Long> =
            days[dayKey]?.toMutableMap() ?: mutableMapOf()

        override fun writeDayMap(dayKey: String, map: Map<String, Long>, keepFromDayKey: String) {
            days[dayKey] = map.filterValues { it > 0L }.toMutableMap()
            days.keys.filter { it < keepFromDayKey }.toList().forEach { days.remove(it) }
        }
    }

    @Test fun ruleStoreMigratesLegacyAppliedEnforcesTenRuleLimitAndTracksUnappliedEdits() {
        // Legacy v2.3.0 payload missing days/kind/dailyLimitMinutes/autoStart/templateId decodes cleanly.
        val legacyMap = mapOf<String, Any?>(
            "id" to "legacy-1",
            "name" to "Legacy Desk",
            "packages" to listOf("example.social"),
            "start" to 540,
            "end" to 1020,
            "latitude" to 37.5,
            "longitude" to 127.0,
            "placeLabel" to "Desk",
            "anywhere" to false,
            "lockMode" to "deepLock",
        )
        val decodedLegacy = RuleStore.decodeMap(legacyMap)
        assertEquals(RulePolicy.EVERY_DAY, decodedLegacy.days)
        assertEquals(RuleKind.SCHEDULE, decodedLegacy.kind)
        assertEquals(30, decodedLegacy.dailyLimitMinutes)
        assertFalse(decodedLegacy.autoStart)
        assertNull(decodedLegacy.templateId)

        // When "applied_list" is absent, legacy single "applied" migrates into a 1-element list.
        val migrated = RuleStore.resolveAppliedListFromMaps(appliedList = null, legacyApplied = legacyMap)
        assertEquals(listOf(decodedLegacy), migrated)

        // v3.0 DAILY_LIMIT rule round-trips all fields cleanly.
        val budgetRule = SmartRuleTemplate.socialLimit.toRule(
            name = "Social 45m",
            packages = setOf("example.social", "example.video"),
            id = "rule-budget",
        ).copy(dailyLimitMinutes = 45)
        val roundTripped = RuleStore.decodeMap(RuleStore.encodeMap(budgetRule))
        assertEquals(budgetRule, roundTripped)

        // Explicit "applied_list" overrides legacy entry (including empty list).
        assertTrue(RuleStore.resolveAppliedListFromMaps(emptyList(), legacyMap).isEmpty())
        val multi = RuleStore.resolveAppliedListFromMaps(
            listOf(legacyMap, RuleStore.encodeMap(budgetRule)),
            legacyMap,
        )
        assertEquals(2, multi.size)

        // 10-rule limit enforced on concurrent armed list.
        val tenRules = (1..RulePolicy.MAX_ENABLED_RULES).map { idx ->
            budgetRule.copy(id = "r-$idx", name = "Rule $idx")
        }
        assertTrue(RuleStore.validateAppliedList(tenRules))
        val elevenRules = tenRules + budgetRule.copy(id = "r-11", name = "Rule 11")
        assertFalse(RuleStore.validateAppliedList(elevenRules))

        // Unapplied edit detection works per rule.
        val edited = budgetRule.copy(dailyLimitMinutes = 60)
        assertTrue(RuleStore.hasUnappliedChangesInMaps(listOf(edited), multi, budgetRule.id))
        assertFalse(RuleStore.hasUnappliedChangesInMaps(listOf(edited), listOf(decodedLegacy, edited), budgetRule.id))
    }

    @Test fun blockingMatchUnionEnforcesStrictestLockPrecedenceAndReasons() {
        val now = 10_000L
        val flexRule = FocusRule(
            id = "r-flex",
            name = "Flex Rule",
            packages = setOf("example.social", "example.news"),
            startMinutes = 540,
            endMinutes = 1020,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.FLEXIBLE,
        )
        val cooldownLimitRule = FocusRule(
            id = "r-limit",
            name = "Daily Limit",
            packages = setOf("example.social", "example.video"),
            startMinutes = 0,
            endMinutes = 1439,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.COOLDOWN,
            kind = RuleKind.DAILY_LIMIT,
            dailyLimitMinutes = 30,
        )
        val deepRule = FocusRule(
            id = "r-deep",
            name = "Deep Rule",
            packages = setOf("example.social"),
            startMinutes = 540,
            endMinutes = 1020,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.DEEP_LOCK,
        )
        val flexSession = FocusSession(flexRule.packages, now, now + 60_000L, FocusLockMode.FLEXIBLE)
        val limitSession = FocusSession(cooldownLimitRule.packages, now, now + 120_000L, FocusLockMode.COOLDOWN)
        val deepSession = FocusSession(deepRule.packages, now, now + 90_000L, FocusLockMode.DEEP_LOCK)

        // Fails open when disconnected or storage corrupt.
        assertNull(
            FocusController.resolveBlockingMatch(
                packageName = "example.social",
                nowElapsed = now + 1_000L,
                protectedPackages = emptySet(),
                connected = false,
                storageError = false,
                quickOrInterval = null,
                ruleSessions = listOf(deepRule to deepSession),
            ),
        )
        assertNull(
            FocusController.resolveBlockingMatch(
                packageName = "example.social",
                nowElapsed = now + 1_000L,
                protectedPackages = emptySet(),
                connected = true,
                storageError = true,
                quickOrInterval = null,
                ruleSessions = listOf(deepRule to deepSession),
            ),
        )

        // Protected packages never blocked.
        assertNull(
            FocusController.resolveBlockingMatch(
                packageName = "example.social",
                nowElapsed = now + 1_000L,
                protectedPackages = setOf("example.social"),
                connected = true,
                storageError = false,
                quickOrInterval = null,
                ruleSessions = listOf(deepRule to deepSession),
            ),
        )

        // FLEXIBLE + COOLDOWN daily limit on shared package picks COOLDOWN + DAILY_LIMIT.
        val cooldownWin = FocusController.resolveBlockingMatch(
            packageName = "example.social",
            nowElapsed = now + 1_000L,
            protectedPackages = emptySet(),
            connected = true,
            storageError = false,
            quickOrInterval = null,
            ruleSessions = listOf(flexRule to flexSession, cooldownLimitRule to limitSession),
        )
        assertNotNull(cooldownWin)
        assertEquals(FocusLockMode.COOLDOWN, cooldownWin!!.lockMode)
        assertEquals(BlockReason.DAILY_LIMIT, cooldownWin.reason)

        // Adding DEEP_LOCK rule elevates strictest mode to DEEP_LOCK.
        val deepWin = FocusController.resolveBlockingMatch(
            packageName = "example.social",
            nowElapsed = now + 1_000L,
            protectedPackages = emptySet(),
            connected = true,
            storageError = false,
            quickOrInterval = null,
            ruleSessions = listOf(flexRule to flexSession, cooldownLimitRule to limitSession, deepRule to deepSession),
        )
        assertNotNull(deepWin)
        assertEquals(FocusLockMode.DEEP_LOCK, deepWin!!.lockMode)
        assertEquals(BlockReason.FOCUS_SESSION, deepWin.reason)

        // Non-overlapping package blocked by its matching rule's lock mode.
        val newsMatch = FocusController.resolveBlockingMatch(
            packageName = "example.news",
            nowElapsed = now + 1_000L,
            protectedPackages = emptySet(),
            connected = true,
            storageError = false,
            quickOrInterval = null,
            ruleSessions = listOf(flexRule to flexSession, cooldownLimitRule to limitSession, deepRule to deepSession),
        )
        assertEquals(FocusLockMode.FLEXIBLE, newsMatch?.lockMode)

        val videoMatch = FocusController.resolveBlockingMatch(
            packageName = "example.video",
            nowElapsed = now + 1_000L,
            protectedPackages = emptySet(),
            connected = true,
            storageError = false,
            quickOrInterval = null,
            ruleSessions = listOf(flexRule to flexSession, cooldownLimitRule to limitSession),
        )
        assertEquals(BlockReason.DAILY_LIMIT, videoMatch?.reason)
        assertEquals(FocusLockMode.COOLDOWN, videoMatch?.lockMode)
    }

    @Test fun usageLimitTrackerPairsEventsMergesOverlapsAndAccumulatesFallback() {
        val dayStart = 1_000_000L
        val now = dayStart + 600_000L // +10m
        val targets = setOf("example.social", "example.video")
        val events = listOf(
            // Stray background event without prior foreground must be ignored.
            UsageEventSample("example.social", UsageEventType.BACKGROUND, dayStart + 1_000L),
            // Activity A opens then opens Activity B before Activity A pauses (same package overlap).
            UsageEventSample("example.social", UsageEventType.FOREGROUND, dayStart + 10_000L, "Main"),
            UsageEventSample("example.social", UsageEventType.FOREGROUND, dayStart + 35_000L, "Detail"),
            UsageEventSample("example.social", UsageEventType.BACKGROUND, dayStart + 40_000L, "Main"),
            UsageEventSample("example.social", UsageEventType.BACKGROUND, dayStart + 70_000L, "Detail"), // +60s
            // Non-target package ignored.
            UsageEventSample("example.other", UsageEventType.FOREGROUND, dayStart + 80_000L),
            UsageEventSample("example.other", UsageEventType.BACKGROUND, dayStart + 200_000L),
            // Split-screen overlapping target packages merged (100_000..160_000 + 130_000..190_000 = 90s, not 120s).
            UsageEventSample("example.social", UsageEventType.FOREGROUND, dayStart + 100_000L),
            UsageEventSample("example.video", UsageEventType.FOREGROUND, dayStart + 130_000L),
            UsageEventSample("example.social", UsageEventType.BACKGROUND, dayStart + 160_000L),
            UsageEventSample("example.video", UsageEventType.BACKGROUND, dayStart + 190_000L), // +90s
            // Screen-off closes active session.
            UsageEventSample("example.social", UsageEventType.FOREGROUND, dayStart + 300_000L),
            UsageEventSample("android", UsageEventType.SCREEN_OFF, dayStart + 330_000L), // +30s
            // Still-open session at now counts up to now.
            UsageEventSample("example.video", UsageEventType.FOREGROUND, dayStart + 580_000L), // +20s
        )
        val totalSec = UsageLimitTracker.computeForegroundSecondsFromEvents(events, targets, dayStart, now)
        assertEquals(60L + 90L + 30L + 20L, totalSec)

        // Fallback accumulator tracks active foreground time, periodic 15s flushes, screen-off, and retention pruning.
        val store = FakeUsageBackingStore()
        val fallback = UsageLimitTracker.FallbackEngine(store)
        val oldDay = LocalDate.of(2026, 10, 1)
        val today = LocalDate.of(2026, 10, 15)
        store.days[FocusStatsStore.dayKey(oldDay)] = mutableMapOf("example.social" to 500L)

        fallback.onForegroundPackage("example.social", nowElapsedMs = 0L, today = today)
        // Before 15s flush, live elapsed still counts in todaySeconds.
        assertEquals(10L, fallback.todaySeconds(targets, nowElapsedMs = 10_000L, today = today))
        assertNull(store.days[FocusStatsStore.dayKey(today)])

        // Periodic flush commits at >= 15s.
        fallback.flushIfDue(nowElapsedMs = 16_000L, today = today)
        assertEquals(16L, store.days[FocusStatsStore.dayKey(today)]?.get("example.social"))
        // Old day (> 7 days ago) pruned on write.
        assertFalse(FocusStatsStore.dayKey(oldDay) in store.days)

        // Switching to another app commits previous slice; screen-off commits new slice.
        fallback.onForegroundPackage("example.video", nowElapsedMs = 26_000L, today = today)
        assertEquals(26L, store.days[FocusStatsStore.dayKey(today)]?.get("example.social"))
        fallback.onScreenOff(nowElapsedMs = 46_000L, today = today)
        assertEquals(20L, store.days[FocusStatsStore.dayKey(today)]?.get("example.video"))
        assertEquals(46L, fallback.todaySeconds(targets, nowElapsedMs = 100_000L, today = today))

        // Sub-second remainder is preserved across periodic flushes on the same day.
        fallback.onForegroundPackage("example.social", nowElapsedMs = 200_000L, today = today)
        fallback.flushIfDue(nowElapsedMs = 215_900L, today = today) // commits 15s, keeps 900ms remainder
        fallback.flushIfDue(nowElapsedMs = 231_200L, today = today) // elapsed since 215_000 = 16_200ms -> commits 16s (31s total)
        assertEquals(26L + 31L, store.days[FocusStatsStore.dayKey(today)]?.get("example.social"))
    }

    @Test fun resolveBlockingMatchIncludesRuleIdAndPrimaryTieBreaking() {
        val now = 10_000L
        val flex = FocusRule(
            id = "rule-flex",
            name = "Flex",
            packages = setOf("example.social"),
            startMinutes = 540,
            endMinutes = 1020,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.FLEXIBLE,
        )
        val cooldown = FocusRule(
            id = "rule-cooldown",
            name = "Cooldown",
            packages = setOf("example.other"),
            startMinutes = 540,
            endMinutes = 1020,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.COOLDOWN,
        )
        val flexSession = FocusSession(flex.packages, now, now + 60_000L, FocusLockMode.FLEXIBLE)
        val cooldownSession = FocusSession(cooldown.packages, now, now + 60_000L, FocusLockMode.COOLDOWN)
        val flexMatch = FocusController.resolveBlockingMatch(
            packageName = "example.social",
            nowElapsed = now + 1_000L,
            protectedPackages = emptySet(),
            connected = true,
            storageError = false,
            quickOrInterval = null,
            ruleSessions = listOf(flex to flexSession, cooldown to cooldownSession),
        )
        assertEquals("rule-flex", flexMatch?.ruleId)
        assertEquals(FocusLockMode.FLEXIBLE, flexMatch?.lockMode)
    }
}
