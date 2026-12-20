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
        assertEquals(3, decodedLegacy.dailyOpenLimit)
        assertTrue(decodedLegacy.perAppOpenLimits.isEmpty())

        // OPEN_LIMIT rule round-trips dailyOpenLimit and perAppOpenLimits cleanly.
        val openRule = FocusRule(
            id = "rule-open",
            name = "Social Opens",
            packages = setOf("com.instagram.android", "com.google.android.youtube"),
            startMinutes = 0,
            endMinutes = 1439,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.DEEP_LOCK,
            kind = RuleKind.OPEN_LIMIT,
            dailyOpenLimit = 3,
            perAppOpenLimits = mapOf("com.instagram.android" to 3, "com.google.android.youtube" to 5),
        )
        assertEquals(openRule, RuleStore.decodeMap(RuleStore.encodeMap(openRule)))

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

    @Test fun heroLockedUsesAnyPartialRestoreDetectsDeepLockAndLocationHysteresis() {
        val now = 10_000L
        val flexSession = FocusSession(setOf("example.social"), now, now + 60_000L, FocusLockMode.FLEXIBLE)
        val cooldownSession = FocusSession(setOf("example.news"), now, now + 60_000L, FocusLockMode.COOLDOWN)
        val deepSession = FocusSession(setOf("example.video"), now, now + 60_000L, FocusLockMode.DEEP_LOCK)

        // BPR-03 + P0-4: Mixed FLEXIBLE + DEEP_LOCK stays locked even when Accessibility disconnects; only storageError fails open.
        val mixedState = FocusState(
            connected = true,
            session = flexSession,
            activeRuleSessions = mapOf("flex" to flexSession, "deep" to deepSession),
        )
        assertTrue(FocusController.isHeroLocked(mixedState, storageError = false))
        assertFalse(FocusController.isHeroLocked(mixedState, storageError = true))
        assertTrue(FocusController.isHeroLocked(mixedState.copy(connected = false), storageError = false))

        val nonDeepState = FocusState(
            connected = true,
            session = flexSession,
            activeRuleSessions = mapOf("flex" to flexSession, "cd" to cooldownSession),
        )
        assertFalse(FocusController.isHeroLocked(nonDeepState, storageError = false))

        // Partial restore check detects remaining Deep Lock session.
        assertTrue(
            FocusController.hasActiveDeepLockRemaining(
                quick = null,
                interval = null,
                ruleSessions = mapOf("deep" to deepSession),
                strictEnforcement = true,
                nowElapsed = now + 5_000L,
            ),
        )
        assertFalse(
            FocusController.hasActiveDeepLockRemaining(
                quick = null,
                interval = null,
                ruleSessions = mapOf("flex" to flexSession),
                strictEnforcement = true,
                nowElapsed = now + 5_000L,
            ),
        )
        assertFalse(
            FocusController.hasActiveDeepLockRemaining(
                quick = null,
                interval = null,
                ruleSessions = mapOf("deep" to deepSession),
                strictEnforcement = true,
                nowElapsed = now + 65_000L,
            ),
        )

        // PlaceMonitor 3-strike hysteresis prevents 1-shot indoor GPS accuracy >100m from killing a session.
        val tracker = LocationFailureTracker(threshold = 3)
        assertFalse(tracker.recordFailure())
        assertFalse(tracker.recordFailure())
        tracker.reset()
        assertFalse(tracker.recordFailure())
        assertFalse(tracker.recordFailure())
        assertTrue(tracker.recordFailure())
    }

    @Test fun focusPersistenceRoundTripsAndRestoresAcrossProcessDeathAndReboot() {
        val nowWall = 1_750_000_000_000L
        val nowElapsed = 50_000L
        val snapshot = PersistedFocusSnapshot(
            quick = PersistedFocusSession(
                packages = setOf("example.social"),
                wallStartMs = nowWall - 5 * 60_000L,
                wallEndMs = nowWall + 20 * 60_000L,
                lockMode = FocusLockMode.DEEP_LOCK,
            ),
            interval = PersistedIntervalState(
                cycleId = "cyc-1",
                preset = IntervalPreset.POMO_25,
                currentRound = 1,
                totalRounds = 2,
                phase = IntervalPhase.FOCUS,
                wallPhaseStartMs = nowWall - 26 * 60_000L,
                wallPhaseEndMs = nowWall - 1 * 60_000L,
                packages = setOf("example.video"),
                lockMode = FocusLockMode.DEEP_LOCK,
            ),
            ruleSessions = listOf(
                PersistedRuleSession(
                    ruleId = "r-deep",
                    packages = setOf("example.news"),
                    wallStartMs = nowWall - 10 * 60_000L,
                    wallEndMs = nowWall + 50 * 60_000L,
                    lockMode = FocusLockMode.DEEP_LOCK,
                    dayKey = "2026-12-18",
                    isPlace = false,
                ),
            ),
            suppressedAutoStart = mapOf("r-auto" to 123_456L),
            suppressedDailyLimit = mapOf("r-limit" to "2026-12-18"),
        )
        val roundTripped = FocusPersistence.decodeMap(FocusPersistence.encodeMap(snapshot))
        assertEquals(snapshot, roundTripped)

        // Quick Focus restores unexpired Deep Lock with exact remaining wall-clock duration.
        val restoredQuick = FocusPersistence.restoreQuickSession(roundTripped.quick, nowElapsed, nowWall)
        assertNotNull(restoredQuick)
        assertEquals(FocusLockMode.DEEP_LOCK, restoredQuick!!.lockMode)
        assertEquals(20 * 60_000L, restoredQuick.remaining(nowElapsed))

        // Expired Quick Focus drops cleanly.
        assertNull(FocusPersistence.restoreQuickSession(roundTripped.quick, nowElapsed, nowWall + 25 * 60_000L))

        // Interval caught up after reboot during round 1 transitions into round 1 REST and emits completed round 1.
        val (restoredInterval, completedRounds) = FocusPersistence.restoreIntervalState(roundTripped.interval, nowElapsed, nowWall)
        assertNotNull(restoredInterval)
        assertEquals(IntervalPhase.REST, restoredInterval!!.phase)
        assertEquals(listOf(1), completedRounds)
        assertEquals(4 * 60_000L, restoredInterval.remaining(nowElapsed))

        // Rule session restores unexpired lock mode and drops once past wallEndMs.
        val restoredRule = FocusPersistence.restoreRuleSession(roundTripped.ruleSessions.first(), nowElapsed, nowWall)
        assertNotNull(restoredRule)
        assertEquals(FocusLockMode.DEEP_LOCK, restoredRule!!.lockMode)
        assertEquals(50 * 60_000L, restoredRule.remaining(nowElapsed))
        assertNull(FocusPersistence.restoreRuleSession(roundTripped.ruleSessions.first(), nowElapsed, nowWall + 60 * 60_000L))
    }

    @Test fun monotonicPersistenceBlocksClockForwardBypassAndPreservesPlaceMetadata() {
        val nowWall = 1_750_000_000_000L
        val savedElapsed = 100_000L
        val boot = 7
        val snapshot = PersistedFocusSnapshot(
            quick = PersistedFocusSession(
                packages = setOf("example.social"),
                wallStartMs = nowWall - 5 * 60_000L,
                wallEndMs = nowWall + 20 * 60_000L,
                lockMode = FocusLockMode.DEEP_LOCK,
                remainingMs = 20 * 60_000L,
                elapsedSinceStartMs = 5 * 60_000L,
            ),
            ruleSessions = listOf(
                PersistedRuleSession(
                    ruleId = "place-1",
                    packages = setOf("example.video"),
                    wallStartMs = nowWall - 10 * 60_000L,
                    wallEndMs = nowWall + 50 * 60_000L,
                    lockMode = FocusLockMode.DEEP_LOCK,
                    dayKey = "2026-12-18",
                    isPlace = true,
                    remainingMs = 50 * 60_000L,
                    elapsedSinceStartMs = 10 * 60_000L,
                    placeLatitude = 37.5665,
                    placeLongitude = 126.9780,
                    placeLabel = "Library",
                ),
            ),
            savedBootCount = boot,
            savedElapsedMs = savedElapsed,
            activePlaceRuleId = "place-1",
        )
        val decoded = FocusPersistence.decodeMap(FocusPersistence.encodeMap(snapshot))
        assertEquals(snapshot, decoded)
        assertTrue(decoded.hasDeepLock())
        assertEquals("place-1", decoded.activePlaceRuleId)
        assertEquals(37.5665, decoded.ruleSessions.single().placeLatitude, 0.0001)
        assertEquals("Library", decoded.ruleSessions.single().placeLabel)

        // Same boot + wall clock pushed forward by 10 hours: monotonic timer keeps Deep Lock alive!
        val jumpedWall = nowWall + 10 * 3_600_000L
        val sameBootElapsed = savedElapsed + 60_000L
        val qStillAlive = FocusPersistence.restoreQuickSession(
            decoded.quick, sameBootElapsed, jumpedWall, boot, boot, savedElapsed,
        )
        assertNotNull(qStillAlive)
        assertEquals(19 * 60_000L, qStillAlive!!.remaining(sameBootElapsed))

        val rStillAlive = FocusPersistence.restoreRuleSession(
            decoded.ruleSessions.single(), sameBootElapsed, jumpedWall, boot, boot, savedElapsed,
        )
        assertNotNull(rStillAlive)
        assertEquals(49 * 60_000L, rStillAlive!!.remaining(sameBootElapsed))

        // Different boot (reboot): falls back to wall-clock expiration.
        assertNull(
            FocusPersistence.restoreQuickSession(
                decoded.quick, 5_000L, jumpedWall, boot, boot + 1, savedElapsed,
            ),
        )
    }

    @Test fun planDowngradeKeepsOneFlexibleRuleAndTamperDetectorTargetsOffzoneOnly() {
        val flex1 = FocusRule(
            id = "f1", name = "Flex 1", packages = setOf("a"),
            startMinutes = 540, endMinutes = 1020, latitude = 0.0, longitude = 0.0,
            anywhere = true, lockMode = FocusLockMode.FLEXIBLE,
        )
        val flex2 = flex1.copy(id = "f2", name = "Flex 2")
        val deep = flex1.copy(id = "d1", name = "Deep", lockMode = FocusLockMode.DEEP_LOCK)
        val place = flex1.copy(id = "p1", name = "Place", anywhere = false, latitude = 37.5, longitude = 127.0)
        val cooldown = flex1.copy(id = "c1", name = "Cooldown", lockMode = FocusLockMode.COOLDOWN)

        val (keep, pause) = FocusController.computePlanDowngrade(listOf(deep, place, flex1, flex2, cooldown))
        assertEquals(listOf("f1"), keep.map { it.id })
        assertEquals(setOf("d1", "p1", "f2", "c1"), pause.map { it.id }.toSet())

        // Settings tamper shield targets Offzone Accessibility/App Info only during active Deep Lock.
        assertTrue(SettingsTamperDetector.shouldShield("com.android.settings", "com.android.settings.SubSettings", listOf("Accessibility", "Offzone"), true))
        assertTrue(SettingsTamperDetector.shouldShield("com.android.settings", "InstalledAppDetails", listOf("Offzone", "Force stop", "Uninstall"), true))
        assertTrue(SettingsTamperDetector.shouldShield("com.android.settings", "com.android.settings.SubSettings", listOf("접근성", "Offzone"), true))
        assertFalse(SettingsTamperDetector.shouldShield("com.android.settings", "com.android.settings.SubSettings", listOf("Wi-Fi", "Sound", "Display"), true))
        assertFalse(SettingsTamperDetector.shouldShield("com.android.settings", "com.android.settings.SubSettings", listOf("Offzone", "Notifications"), true))
        assertFalse(SettingsTamperDetector.shouldShield("com.android.settings", "InstalledAppDetails", listOf("Offzone", "Force stop"), false))
        assertFalse(SettingsTamperDetector.shouldShield("com.example.other", "com.android.settings.SubSettings", listOf("Offzone", "Uninstall"), true))

        // R7-a: AppDashboard must NOT false-positive when Offzone merely appears in recently opened apps;
        // it shields only when an actual danger keyword is also visible.
        assertFalse(
            SettingsTamperDetector.shouldShield(
                "com.android.settings",
                "com.android.settings.applications.AppDashboard",
                listOf("Apps", "Recently opened apps", "Offzone", "Default apps"),
                true,
            ),
        )
        assertTrue(
            SettingsTamperDetector.shouldShield(
                "com.android.settings",
                "com.android.settings.applications.AppDashboard",
                listOf("Offzone", "Force stop"),
                true,
            ),
        )

        // R7-a: OEM security packages + 6-language disable / force-stop keywords.
        for (oemPkg in listOf(
            "com.oplus.securitycenter",
            "com.coloros.safecenter",
            "com.iqoo.secure",
            "com.huawei.systemmanager",
        )) {
            assertTrue("Expected OEM package $oemPkg to be monitored", SettingsTamperDetector.isSettingsPackage(oemPkg))
            assertTrue(
                "Expected shield for $oemPkg during Deep Lock",
                SettingsTamperDetector.shouldShield(oemPkg, "SubSettings", listOf("Offzone", "Disable"), true),
            )
            assertFalse(
                "No shield for $oemPkg without Deep Lock",
                SettingsTamperDetector.shouldShield(oemPkg, "SubSettings", listOf("Offzone", "Disable"), false),
            )
        }
        for (keyword in listOf(
            "無効", "停用", "désactiver", "desactivar", "disattiva", "deaktivieren", "desativar", "사용 중지", "강제 중지",
        )) {
            assertTrue(
                "Expected SubSettings shield for keyword '$keyword'",
                SettingsTamperDetector.shouldShield("com.android.settings", "com.android.settings.SubSettings", listOf("Offzone", keyword), true),
            )
        }
    }

    @Test fun deepLockPlaceSessionSurvivesStaleGpsAndMissingPermissionWhileFlexibleReleases() {
        val now = 200_000L
        val staleObservedAt = now - 60_000L // > 45s staleFix threshold
        val freshObservedAt = now - 10_000L

        val deepPlace = FocusSession(setOf("example.social"), now - 60_000L, now + 600_000L, FocusLockMode.DEEP_LOCK)
        val flexPlace = FocusSession(setOf("example.social"), now - 60_000L, now + 600_000L, FocusLockMode.FLEXIBLE)
        val cooldownPlace = FocusSession(setOf("example.social"), now - 60_000L, now + 600_000L, FocusLockMode.COOLDOWN)
        val expiredDeepPlace = FocusSession(setOf("example.social"), now - 600_000L, now - 1_000L, FocusLockMode.DEEP_LOCK)

        // R1: Deep Lock place session is NEVER stopped by 45s staleFix or revoked location permission.
        val deepState = FocusState(
            connected = true,
            placeSession = true,
            monitoringPlace = true,
            checkingPlace = false,
            observedAt = staleObservedAt,
            activeRuleSessions = mapOf("place-deep" to deepPlace),
        )
        assertFalse(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = deepState,
                activePlaceRuleId = "place-deep",
                storageError = false,
                nowElapsed = now,
                missingPermission = false,
            ),
        )
        assertFalse(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = deepState,
                activePlaceRuleId = "place-deep",
                storageError = false,
                nowElapsed = now,
                missingPermission = true,
            ),
        )

        // Once scheduled end arrives (remaining == 0) or storage fails, Deep Lock releases normally.
        assertTrue(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = deepState.copy(activeRuleSessions = mapOf("place-deep" to expiredDeepPlace)),
                activePlaceRuleId = "place-deep",
                storageError = false,
                nowElapsed = now,
                missingPermission = false,
            ),
        )
        assertTrue(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = deepState,
                activePlaceRuleId = "place-deep",
                storageError = true,
                nowElapsed = now,
                missingPermission = false,
            ),
        )

        // Flexible and Cooldown place sessions release cleanly on 45s staleFix or missing permission.
        val flexState = deepState.copy(activeRuleSessions = mapOf("place-flex" to flexPlace))
        assertTrue(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = flexState,
                activePlaceRuleId = "place-flex",
                storageError = false,
                nowElapsed = now,
                missingPermission = false,
            ),
        )
        assertTrue(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = flexState.copy(observedAt = freshObservedAt),
                activePlaceRuleId = "place-flex",
                storageError = false,
                nowElapsed = now,
                missingPermission = true,
            ),
        )
        assertFalse(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = flexState.copy(observedAt = freshObservedAt),
                activePlaceRuleId = "place-flex",
                storageError = false,
                nowElapsed = now,
                missingPermission = false,
            ),
        )

        val cooldownState = deepState.copy(activeRuleSessions = mapOf("place-cd" to cooldownPlace))
        assertTrue(
            FocusController.shouldStopPlaceOnLocationLoss(
                state = cooldownState,
                activePlaceRuleId = "place-cd",
                storageError = false,
                nowElapsed = now,
                missingPermission = false,
            ),
        )

        // Boot/process recovery drops Flexible/Cooldown place sessions when permission/coords are missing,
        // but retains Deep Lock place sessions fail-closed until their scheduled end.
        assertFalse(FocusController.shouldDropPersistedPlaceSession(FocusLockMode.DEEP_LOCK, permissionReady = false, validCoords = true))
        assertFalse(FocusController.shouldDropPersistedPlaceSession(FocusLockMode.DEEP_LOCK, permissionReady = true, validCoords = false))
        assertTrue(FocusController.shouldDropPersistedPlaceSession(FocusLockMode.FLEXIBLE, permissionReady = false, validCoords = true))
        assertTrue(FocusController.shouldDropPersistedPlaceSession(FocusLockMode.COOLDOWN, permissionReady = false, validCoords = true))
        assertTrue(FocusController.shouldDropPersistedPlaceSession(FocusLockMode.FLEXIBLE, permissionReady = true, validCoords = false))
        assertFalse(FocusController.shouldDropPersistedPlaceSession(FocusLockMode.FLEXIBLE, permissionReady = true, validCoords = true))
    }

    @Test fun openCountLockMatchFallbackBlocksAfterCacheLossUnlessActiveAllowedVisit() {
        val ig = "com.instagram.android"
        val nowWall = 1_750_000_000_000L
        val resetAt = nowWall + 3_600_000L
        val openRule = FocusRule(
            id = "open-fallback",
            name = "Social Opens",
            packages = setOf(ig),
            startMinutes = 0,
            endMinutes = 1439,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.DEEP_LOCK,
            kind = RuleKind.OPEN_LIMIT,
            dailyOpenLimit = 3,
        )
        val lockedSnap = OpenCountSnapshot(used = 3, limit = 3, nextResetAtWallMs = resetAt, locked = true)
        val openSnap = OpenCountSnapshot(used = 2, limit = 3, nextResetAtWallMs = resetAt, locked = false)

        // When locked and not inside an active allowed visit (e.g. after screen off / reconnect cleared cache), blocks immediately.
        val blocked = FocusController.resolveOpenCountLockMatch(
            packageName = ig,
            snapshot = lockedSnap,
            winningRule = openRule,
            effectiveNowWallMs = nowWall,
            activePackage = null,
            connected = true,
            storageError = false,
            protectedPackages = emptySet(),
        )
        assertNotNull(blocked)
        assertEquals(BlockReason.OPEN_LIMIT, blocked!!.reason)
        assertEquals(FocusLockMode.DEEP_LOCK, blocked.lockMode)
        assertEquals(3, blocked.openUsed)
        assertEquals(3, blocked.openLimit)
        assertEquals(3_600_000L, blocked.remainingMillis)

        // While inside the 3rd allowed visit itself (activePackage == ig), does NOT kick the user out mid-visit.
        assertNull(
            FocusController.resolveOpenCountLockMatch(
                packageName = ig,
                snapshot = lockedSnap,
                winningRule = openRule,
                effectiveNowWallMs = nowWall,
                activePackage = ig,
                connected = true,
                storageError = false,
                protectedPackages = emptySet(),
            ),
        )

        // Under limit, disconnected, storage error, or protected package -> never blocks.
        assertNull(FocusController.resolveOpenCountLockMatch(ig, openSnap, openRule, nowWall, null, true, false, emptySet()))
        assertNull(FocusController.resolveOpenCountLockMatch(ig, lockedSnap, openRule, nowWall, null, false, false, emptySet()))
        assertNull(FocusController.resolveOpenCountLockMatch(ig, lockedSnap, openRule, nowWall, null, true, true, emptySet()))
        assertNull(FocusController.resolveOpenCountLockMatch(ig, lockedSnap, openRule, nowWall, null, true, false, setOf(ig)))
    }

    @Test fun heroLockedIncludesLockedOpenLimitDeepLockOnly() {
        val ig = "com.instagram.android"
        val deepOpenRule = FocusRule(
            id = "open-deep",
            name = "Deep Open",
            packages = setOf(ig),
            startMinutes = 0,
            endMinutes = 1439,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.DEEP_LOCK,
            kind = RuleKind.OPEN_LIMIT,
            dailyOpenLimit = 3,
        )
        val cooldownOpenRule = deepOpenRule.copy(id = "open-cd", lockMode = FocusLockMode.COOLDOWN)
        val lockedSnap = mapOf(ig to OpenCountSnapshot(used = 3, limit = 3, nextResetAtWallMs = 2_000_000L, locked = true))
        val unlockedSnap = mapOf(ig to OpenCountSnapshot(used = 2, limit = 3, nextResetAtWallMs = 2_000_000L, locked = false))

        assertTrue(
            FocusController.isHeroLocked(
                FocusState(
                    connected = true,
                    enabledRules = listOf(deepOpenRule),
                    openCountSnapshots = mapOf(deepOpenRule.id to lockedSnap),
                ),
                storageError = false,
            ),
        )
        assertFalse(
            FocusController.isHeroLocked(
                FocusState(
                    connected = true,
                    enabledRules = listOf(deepOpenRule),
                    openCountSnapshots = mapOf(deepOpenRule.id to lockedSnap),
                ),
                storageError = true,
            ),
        )
        assertFalse(
            FocusController.isHeroLocked(
                FocusState(
                    connected = true,
                    enabledRules = listOf(deepOpenRule),
                    openCountSnapshots = mapOf(deepOpenRule.id to unlockedSnap),
                ),
                storageError = false,
            ),
        )
        assertFalse(
            FocusController.isHeroLocked(
                FocusState(
                    connected = true,
                    enabledRules = listOf(cooldownOpenRule),
                    openCountSnapshots = mapOf(cooldownOpenRule.id to lockedSnap),
                ),
                storageError = false,
            ),
        )
    }

    @Test fun foregroundUnlockPolicyAndOwnAppForegroundCallbackWorkDeterministically() {
        val ig = "com.instagram.android"
        val own = "com.exchip.offzone"
        val userPresent = android.content.Intent.ACTION_USER_PRESENT
        val screenOn = android.content.Intent.ACTION_SCREEN_ON
        val screenOff = android.content.Intent.ACTION_SCREEN_OFF

        // ACTION_USER_PRESENT evaluates immediately when unlocked and always schedules a 1-shot recheck.
        assertTrue(ForegroundUnlockPolicy.shouldEvaluateImmediately(userPresent, unlockedAndInteractive = true))
        assertTrue(ForegroundUnlockPolicy.shouldScheduleDelayedUnlockCheck(userPresent, unlockedAndInteractive = true))
        assertFalse(ForegroundUnlockPolicy.shouldEvaluateImmediately(userPresent, unlockedAndInteractive = false))
        assertTrue(ForegroundUnlockPolicy.shouldScheduleDelayedUnlockCheck(userPresent, unlockedAndInteractive = false))

        // ACTION_SCREEN_ON never evaluates on keyguard; evaluates only if already unlocked (no lock screen).
        assertFalse(ForegroundUnlockPolicy.shouldEvaluateImmediately(screenOn, unlockedAndInteractive = false))
        assertFalse(ForegroundUnlockPolicy.shouldScheduleDelayedUnlockCheck(screenOn, unlockedAndInteractive = false))
        assertTrue(ForegroundUnlockPolicy.shouldEvaluateImmediately(screenOn, unlockedAndInteractive = true))
        assertTrue(ForegroundUnlockPolicy.shouldScheduleDelayedUnlockCheck(screenOn, unlockedAndInteractive = true))

        // ACTION_SCREEN_OFF never evaluates foreground.
        assertFalse(ForegroundUnlockPolicy.shouldEvaluateImmediately(screenOff, unlockedAndInteractive = false))
        assertFalse(ForegroundUnlockPolicy.shouldScheduleDelayedUnlockCheck(screenOff, unlockedAndInteractive = false))

        // Static foreground package on unlock dispatches when foreground was cleared or points to own/other app.
        assertTrue(ForegroundUnlockPolicy.shouldDispatchResolvedForeground(true, ig, null))
        assertTrue(ForegroundUnlockPolicy.shouldDispatchResolvedForeground(true, ig, own))
        assertFalse(ForegroundUnlockPolicy.shouldDispatchResolvedForeground(true, ig, ig))
        assertFalse(ForegroundUnlockPolicy.shouldDispatchResolvedForeground(false, ig, null))
        assertFalse(ForegroundUnlockPolicy.shouldDispatchResolvedForeground(true, null, null))

        // FocusController.onOwnAppForegrounded notifies registered callback so service foreground stays synced.
        val originalCallback = FocusController.onOwnAppForeground
        var callbackCount = 0
        try {
            FocusController.onOwnAppForeground = { callbackCount++ }
            FocusController.onOwnAppForegrounded(nowElapsed = 100L)
            assertEquals(1, callbackCount)
        } finally {
            FocusController.onOwnAppForeground = originalCallback
        }
    }
}
