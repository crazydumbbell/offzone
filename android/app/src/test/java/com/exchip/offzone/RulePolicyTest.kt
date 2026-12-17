package com.exchip.offzone

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class RulePolicyTest {
    @Test fun schedulesPresenceAndValidationFailOpenAtBoundaries() {
        assertTrue(RulePolicy.scheduleActive(23 * 60, 22 * 60, 6 * 60))
        assertTrue(RulePolicy.scheduleActive(0, 22 * 60, 6 * 60))
        assertFalse(RulePolicy.scheduleActive(6 * 60, 22 * 60, 6 * 60))
        assertFalse(RulePolicy.scheduleActive(600, 600, 600))
        assertFalse(RulePolicy.scheduleActive(600, -1, 800))
        assertFalse(RulePolicy.scheduleActive(600, 500, 1440))
        assertEquals(480, RulePolicy.intervalMinutes(1320, 360))
        assertEquals(true, RulePolicy.presence(130.0, 20.0, 30_000, false))
        assertEquals(false, RulePolicy.presence(131.0, 20.0, 0, false))
        assertEquals(true, RulePolicy.presence(180.0, 20.0, 0, true))
        assertEquals(false, RulePolicy.presence(221.0, 20.0, 0, true))
        assertNull(RulePolicy.presence(0.0, 20.0, 30_001, true))
        assertNull(RulePolicy.presence(0.0, 20.0, -1, true))
        assertNull(RulePolicy.presence(0.0, 101.0, 0, true))
        assertNull(RulePolicy.presence(Double.NaN, 20.0, 0, true))
        val rule = FocusRule(name = "Night", packages = setOf("example.video"), startMinutes = 1320, endMinutes = 360, latitude = 37.0, longitude = 127.0)
        assertTrue(rule.valid())
        assertFalse(rule.copy(endMinutes = 1325).valid())
        assertFalse(rule.copy(latitude = Double.NaN).valid())
        assertFalse(rule.copy(packages = emptySet()).valid())
        val now = ZonedDateTime.of(2026, 9, 24, 23, 0, 0, 0, ZoneId.of("Asia/Seoul"))
        assertEquals(now.toLocalDate().plusDays(1), RulePolicy.scheduleEnd(rule, now).toLocalDate())
        assertEquals(6, RulePolicy.scheduleEnd(rule, now).hour)
        val spring = ZonedDateTime.of(2026, 3, 8, 1, 30, 0, 0, ZoneId.of("America/New_York"))
        assertTrue(RulePolicy.scheduleEnd(rule.copy(endMinutes = 150), spring).isAfter(spring))
    }

    @Test fun weekdaysBelongToTheStartDayAndOldRulesRunDaily() {
        val zone = ZoneId.of("Asia/Seoul")
        val friday = ZonedDateTime.of(2026, 9, 25, 23, 0, 0, 0, zone)
        assertEquals(DayOfWeek.FRIDAY, friday.dayOfWeek)
        val night = FocusRule(name = "Night", packages = setOf("example.video"), startMinutes = 22 * 60, endMinutes = 2 * 60,
            latitude = 37.0, longitude = 127.0, days = 1 shl (DayOfWeek.FRIDAY.value - 1))
        assertTrue(RulePolicy.scheduleActive(night, friday))
        assertTrue(RulePolicy.scheduleActive(night, friday.plusHours(2))) // Saturday 01:00 continues Friday.
        assertFalse(RulePolicy.scheduleActive(night, friday.plusHours(3)))
        assertFalse(RulePolicy.scheduleActive(night, friday.plusDays(1))) // Saturday 23:00 is not selected.
        assertFalse(RulePolicy.scheduleActive(night, friday.minusDays(1).minusHours(21))) // Thursday 02:00 continues Wednesday.
        assertEquals(friday.plusDays(7).withHour(22), RulePolicy.nextStart(night, friday))
        assertEquals(friday.withHour(22), RulePolicy.nextStart(night, friday.withHour(9)))
        assertFalse(night.copy(days = 0).valid())
        assertFalse(night.copy(days = 128).valid())
        val daily = night.copy(days = RulePolicy.EVERY_DAY)
        assertEquals(RulePolicy.EVERY_DAY, FocusRule(name = "Old", packages = setOf("a"), startMinutes = 0, endMinutes = 60, latitude = 0.0, longitude = 0.0).days)
        assertTrue((0L..6L).all { RulePolicy.scheduleActive(daily, friday.plusDays(it)) })
        val weekdays = daily.copy(startMinutes = 9 * 60, endMinutes = 17 * 60, days = RulePolicy.WEEKDAYS)
        assertTrue(RulePolicy.scheduleActive(weekdays, friday.withHour(10)))
        assertFalse(RulePolicy.scheduleActive(weekdays, friday.plusDays(1).withHour(10)))
        assertEquals(DayOfWeek.MONDAY, RulePolicy.nextStart(weekdays, friday)!!.dayOfWeek)
    }

    @Test fun timeOnlyRulesNeedNoPlaceAndOldRulesStayPlaceRules() {
        val rule = FocusRule(name = "Desk hours", packages = setOf("example.video"), startMinutes = 9 * 60, endMinutes = 17 * 60,
            latitude = 0.0, longitude = 0.0)
        assertFalse(rule.anywhere)
        val timeOnly = rule.copy(anywhere = true)
        assertTrue(timeOnly.valid())
        assertFalse(timeOnly.copy(packages = emptySet()).valid())
        assertFalse(timeOnly.copy(endMinutes = 9 * 60 + 10).valid())
        val friday = ZonedDateTime.of(2026, 9, 25, 10, 0, 0, 0, ZoneId.of("Asia/Seoul"))
        assertTrue(RulePolicy.scheduleActive(timeOnly, friday))
        assertFalse(RulePolicy.scheduleActive(timeOnly, friday.withHour(18)))
    }

    @Test fun lockModeDefaultsAndFocusStatsStreaksWorkCleanly() {
        assertEquals(FocusLockMode.DEEP_LOCK, FocusLockMode.fromWire("deepLock"))
        assertEquals(FocusLockMode.COOLDOWN, FocusLockMode.fromWire("cooldown"))
        assertEquals(FocusLockMode.FLEXIBLE, FocusLockMode.fromWire("flexible"))
        // Missing wire key from pre-2.3 rules falls back cleanly to COOLDOWN.
        assertEquals(FocusLockMode.COOLDOWN, FocusLockMode.fromWire(null))
        assertEquals(FocusLockMode.COOLDOWN, FocusLockMode.fromWire(""))

        val day1 = java.time.LocalDate.of(2026, 10, 1)
        val day2 = day1.plusDays(1)
        val day3 = day1.plusDays(2)
        val day5 = day1.plusDays(4)

        val daily = mapOf(
            FocusStatsStore.dayKey(day1) to 25,
            FocusStatsStore.dayKey(day2) to 50,
        )
        // Morning of day 3 before today's session: 2-day streak survives.
        val morning = FocusStatsStore.computeSnapshot(daily, 2, day3)
        assertEquals(0, morning.todayMinutes)
        assertEquals(75, morning.totalMinutes)
        assertEquals(2, morning.completedSessions)
        assertEquals(2, morning.streakDays)

        // Completing a session on day 3 advances streak to 3.
        val after = FocusStatsStore.computeSnapshot(daily + (FocusStatsStore.dayKey(day3) to 15), 3, day3)
        assertEquals(15, after.todayMinutes)
        assertEquals(3, after.streakDays)

        // Skipping day 4 breaks streak on day 5.
        val broken = FocusStatsStore.computeSnapshot(daily + (FocusStatsStore.dayKey(day3) to 15), 3, day5)
        assertEquals(0, broken.streakDays)
        assertEquals(90, broken.totalMinutes)
    }

    @Test fun smartTemplatesDailyLimitsAndInsightsSnapshotAreConsistent() {
        assertEquals(10, RulePolicy.MAX_ENABLED_RULES)
        assertEquals(RuleKind.SCHEDULE, RuleKind.fromWire("schedule"))
        assertEquals(RuleKind.DAILY_LIMIT, RuleKind.fromWire("dailyLimit"))
        assertEquals(RuleKind.SCHEDULE, RuleKind.fromWire(null))

        // SmartRuleTemplate defaults match v3.0 parity spec.
        val deepWork = SmartRuleTemplate.deepWork
        assertEquals(RuleKind.SCHEDULE, deepWork.kind)
        assertEquals(9 * 60, deepWork.startMinutes)
        assertEquals(12 * 60, deepWork.endMinutes)
        assertEquals(RulePolicy.WEEKDAYS, deepWork.days)
        assertTrue(deepWork.anywhereDefault)
        assertEquals(FocusLockMode.DEEP_LOCK, deepWork.lockMode)
        assertFalse(deepWork.autoStart)

        val sleepShield = SmartRuleTemplate.sleepShield
        assertEquals(RuleKind.SCHEDULE, sleepShield.kind)
        assertEquals(23 * 60, sleepShield.startMinutes)
        assertEquals(7 * 60, sleepShield.endMinutes)
        assertEquals(RulePolicy.EVERY_DAY, sleepShield.days)
        assertTrue(sleepShield.anywhereDefault)
        assertEquals(FocusLockMode.COOLDOWN, sleepShield.lockMode)
        assertTrue(sleepShield.autoStart)

        val socialLimit = SmartRuleTemplate.socialLimit
        assertEquals(RuleKind.DAILY_LIMIT, socialLimit.kind)
        assertEquals(30, socialLimit.dailyLimitMinutes)
        assertTrue(socialLimit.anywhereDefault)
        assertEquals(FocusLockMode.COOLDOWN, socialLimit.lockMode)
        assertFalse(socialLimit.autoStart)

        val studyZone = SmartRuleTemplate.studyZone
        assertEquals(RuleKind.SCHEDULE, studyZone.kind)
        assertEquals(9 * 60, studyZone.startMinutes)
        assertEquals(21 * 60, studyZone.endMinutes)
        assertTrue(studyZone.requiresPlaceByDefault)
        assertFalse(studyZone.anywhereDefault)
        assertEquals(FocusLockMode.DEEP_LOCK, studyZone.lockMode)
        val studyDraft = studyZone.toRule(name = "Study Zone", packages = setOf("example.social"))
        assertFalse(studyDraft.anywhere)
        assertTrue(studyDraft.copy(anywhere = true).valid())

        // Daily limit validation allows full-day boundaries without requiring 15m schedule window.
        val dailyLimitRule = socialLimit.toRule(name = "Social 30m", packages = setOf("example.social"))
        assertTrue(dailyLimitRule.valid())
        assertFalse(dailyLimitRule.copy(dailyLimitMinutes = 4).valid())
        assertFalse(dailyLimitRule.copy(dailyLimitMinutes = 721).valid())
        assertTrue(dailyLimitRule.copy(dailyLimitMinutes = 5).valid())
        assertTrue(dailyLimitRule.copy(dailyLimitMinutes = 720).valid())
        assertFalse(dailyLimitRule.copy(days = 0).valid())

        val sleepRule = sleepShield.toRule(name = "Sleep", packages = setOf("example.video"))
        assertTrue(sleepRule.isAutoStartSchedule)
        assertFalse(sleepRule.copy(anywhere = false).isAutoStartSchedule)
        assertFalse(dailyLimitRule.copy(autoStart = true).isAutoStartSchedule)

        // Overnight occurrence start maps Saturday 01:00 back to Friday 23:00.
        val zone = ZoneId.of("Asia/Seoul")
        val satEarly = ZonedDateTime.of(2026, 9, 26, 1, 30, 0, 0, zone)
        val occStart = RulePolicy.scheduleOccurrenceStart(sleepRule, satEarly)
        assertNotNull(occStart)
        assertEquals(DayOfWeek.FRIDAY, occStart!!.dayOfWeek)
        assertEquals(23, occStart.hour)

        // FocusStatsStore insightsSnapshot, deduplication, and recordEarlyExit.
        val store = FocusStatsStore.InMemoryStatsStorage()
        val today = java.time.LocalDate.of(2026, 10, 10)
        val emptyInsights = FocusStatsStore.insightsSnapshot(store, today)
        assertNull(emptyInsights.completionRatePercent)
        assertEquals(7, emptyInsights.last7Days.size)
        assertEquals(0, emptyInsights.weekMinutes)

        FocusStatsStore.recordCompletedSession(store, "k1", 25, today.minusDays(2))
        FocusStatsStore.recordCompletedSession(store, "k1", 25, today.minusDays(2)) // duplicate ignored
        FocusStatsStore.recordCompletedSession(store, "k2", 50, today.minusDays(1))
        FocusStatsStore.recordCompletedSession(store, "k3", 25, today)
        FocusStatsStore.recordEarlyExit(store)

        val filled = FocusStatsStore.insightsSnapshot(store, today)
        assertEquals(25, filled.todayMinutes)
        assertEquals(100, filled.weekMinutes)
        assertEquals(3, filled.completedSessions)
        assertEquals(1, filled.earlyExitCount)
        assertEquals(3, filled.streakDays)
        assertEquals(75, filled.completionRatePercent)
        assertEquals(1, filled.last7Days.last().sessions)
        assertEquals(25, filled.last7Days.last().minutes)
    }

    @Test fun openLimitRuleKindValidationAndPerAppHelpersWork() {
        assertEquals(RuleKind.OPEN_LIMIT, RuleKind.fromWire("openLimit"))
        val base = FocusRule(
            id = "open-1",
            name = "Open Limit",
            packages = setOf("com.instagram.android", "com.google.android.youtube"),
            startMinutes = 0,
            endMinutes = 1439,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            kind = RuleKind.OPEN_LIMIT,
        )
        assertEquals(3, base.dailyOpenLimit)
        assertTrue(base.perAppOpenLimits.isEmpty())
        assertEquals(3, base.openLimitFor("com.instagram.android"))
        assertTrue(base.valid())

        val custom = base.copy(dailyOpenLimit = 5, perAppOpenLimits = mapOf("com.instagram.android" to 2))
        assertEquals(2, custom.openLimitFor("com.instagram.android"))
        assertEquals(5, custom.openLimitFor("com.google.android.youtube"))
        assertTrue(custom.valid())

        assertFalse(base.copy(dailyOpenLimit = 0).valid())
        assertFalse(base.copy(dailyOpenLimit = 51).valid())
        assertFalse(base.copy(perAppOpenLimits = mapOf("com.instagram.android" to 0)).valid())
        assertFalse(base.copy(perAppOpenLimits = mapOf("com.instagram.android" to 51)).valid())
        assertFalse(base.copy(perAppOpenLimits = mapOf("" to 3)).valid())
        assertFalse(base.copy(days = 0).valid())
        assertTrue(base.copy(dailyOpenLimit = 1).valid())
        assertTrue(base.copy(dailyOpenLimit = 50).valid())
    }
}
