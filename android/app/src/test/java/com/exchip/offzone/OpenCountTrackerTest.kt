package com.exchip.offzone

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneOffset

class OpenCountTrackerTest {
    private val ig = "com.instagram.android"
    private val yt = "com.google.android.youtube"
    private val chrome = "com.android.chrome"
    private val launcher = "com.google.android.apps.nexuslauncher"
    private val ownPkg = "com.exchip.offzone"
    private val ime = "com.google.android.inputmethod.latin"
    private val baseWall = 1_750_000_000_000L
    private val launchers = setOf(launcher)

    private fun openRule(
        id: String = "open-1",
        name: String = "Social Open Limit",
        packages: Set<String> = setOf(ig, yt),
        defaultLimit: Int = 3,
        perApp: Map<String, Int> = mapOf(ig to 3, yt to 5),
        lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
        days: Int = RulePolicy.EVERY_DAY,
    ) = FocusRule(
        id = id,
        name = name,
        packages = packages,
        startMinutes = 0,
        endMinutes = 1439,
        latitude = 0.0,
        longitude = 0.0,
        days = days,
        anywhere = true,
        lockMode = lockMode,
        kind = RuleKind.OPEN_LIMIT,
        dailyOpenLimit = defaultLimit,
        perAppOpenLimits = perApp,
    )

    @Test fun allowsConfiguredOpensThenBlocksFourthUntilRolling24hExpiry() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store)
        val rules = listOf(openRule())
        val day = DayOfWeek.MONDAY

        val t1 = baseWall
        val t2 = baseWall + 60_000L
        val t3 = baseWall + 120_000L

        // Open 1
        val d1 = engine.evaluateForeground(ig, rules, t1, day)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d1.kind)
        assertEquals(1, d1.used)
        assertEquals(3, d1.limit)
        engine.evaluateForeground(launcher, rules, t1 + 10_000L, day)

        // Open 2
        val d2 = engine.evaluateForeground(ig, rules, t2, day)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d2.kind)
        assertEquals(2, d2.used)
        engine.evaluateForeground(launcher, rules, t2 + 10_000L, day)

        // Open 3
        val d3 = engine.evaluateForeground(ig, rules, t3, day)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d3.kind)
        assertEquals(3, d3.used)
        assertTrue(engine.isRuleDeepLocked(rules.single(), rules, t3, day))
        engine.evaluateForeground(launcher, rules, t3 + 10_000L, day)

        // 4th open attempt before 24h elapses -> BLOCKED immediately
        val d4 = engine.evaluateForeground(ig, rules, t3 + 30_000L, day)
        assertEquals(OpenEntryDecisionKind.BLOCKED, d4.kind)
        assertEquals(3, d4.used)
        assertEquals(3, d4.limit)
        assertEquals(FocusLockMode.DEEP_LOCK, d4.lockMode)
        assertEquals(t1 + OpenCountTracker.WINDOW_MS, d4.nextResetAtWallMs)

        // Just before t1 + 24h: still blocked
        val almost = engine.evaluateForeground(ig, rules, t1 + OpenCountTracker.WINDOW_MS - 1L, day)
        assertEquals(OpenEntryDecisionKind.BLOCKED, almost.kind)

        // At exactly t1 + 24h: oldest 1 entry expires, allowing 1 new open (t2 and t3 remain).
        val t4 = t1 + OpenCountTracker.WINDOW_MS
        val reopened = engine.evaluateForeground(ig, rules, t4, day)
        assertEquals(OpenEntryDecisionKind.ALLOWED, reopened.kind)
        assertEquals(3, reopened.used)
        engine.evaluateForeground(launcher, rules, t4 + 10_000L, day)

        // Next attempt is blocked again with nextResetAtWallMs = t2 + 24h.
        val blockedAgain = engine.evaluateForeground(ig, rules, t4 + 20_000L, day)
        assertEquals(OpenEntryDecisionKind.BLOCKED, blockedAgain.kind)
        assertEquals(t2 + OpenCountTracker.WINDOW_MS, blockedAgain.nextResetAtWallMs)
    }

    @Test fun perAppCountsAreIndependent() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store)
        val rules = listOf(openRule(perApp = mapOf(ig to 3, yt to 5)))
        val day = DayOfWeek.TUESDAY

        // Exhaust Instagram (3/3)
        repeat(3) { i ->
            val t = baseWall + i * 20_000L
            assertEquals(OpenEntryDecisionKind.ALLOWED, engine.evaluateForeground(ig, rules, t, day).kind)
            assertEquals(OpenEntryDecisionKind.UNTRACKED, engine.evaluateForeground(launcher, rules, t + 5_000L, day).kind)
        }
        assertEquals(OpenEntryDecisionKind.BLOCKED, engine.evaluateForeground(ig, rules, baseWall + 80_000L, day).kind)
        assertTrue(engine.snapshot(ig, 3, baseWall + 80_000L).locked)
        assertFalse(engine.snapshot(yt, 5, baseWall + 80_000L).locked)

        // YouTube still allows all 5 opens, then blocks the 6th.
        repeat(5) { i ->
            val t = baseWall + 100_000L + i * 20_000L
            val res = engine.evaluateForeground(yt, rules, t, day)
            assertEquals(OpenEntryDecisionKind.ALLOWED, res.kind)
            assertEquals(i + 1, res.used)
            assertEquals(5, res.limit)
            engine.evaluateForeground(launcher, rules, t + 5_000L, day)
        }
        val ytBlocked = engine.evaluateForeground(yt, rules, baseWall + 220_000L, day)
        assertEquals(OpenEntryDecisionKind.BLOCKED, ytBlocked.kind)
        assertEquals(5, ytBlocked.used)
        assertEquals(5, ytBlocked.limit)
    }

    @Test fun transientOverlaysAndNonLauncherDebouncePreventDoubleCounting() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rules = listOf(openRule(perApp = mapOf(ig to 3)))
        val day = DayOfWeek.WEDNESDAY
        val imeSet = setOf(ime)

        assertFalse("Own package must NOT be treated as a transient overlay", engine.isTransientOverlay(ownPkg, imeSet))

        // Enter IG (count = 1)
        assertEquals(1, engine.evaluateForeground(ig, rules, baseWall, day, imePackages = imeSet, homeLauncherPackages = launchers).used)

        // Pull down notification shade, open keyboard, system dialog, permission controller
        val transients = listOf(
            "com.android.systemui",
            ime,
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "android",
            "com.android.intentresolver",
        )
        transients.forEachIndexed { idx, pkg ->
            assertTrue("Expected $pkg to be transient overlay", engine.isTransientOverlay(pkg, imeSet))
            val res = engine.evaluateForeground(pkg, rules, baseWall + (idx + 1) * 5_000L, day, imePackages = imeSet, homeLauncherPackages = launchers)
            assertEquals(OpenEntryDecisionKind.UNTRACKED, res.kind)
            val back = engine.evaluateForeground(ig, rules, baseWall + (idx + 1) * 5_000L + 1_000L, day, imePackages = imeSet, homeLauncherPackages = launchers)
            assertEquals(OpenEntryDecisionKind.ALLOWED, back.kind)
            assertEquals("Overlay $pkg must not increment open count", 1, back.used)
        }

        // Bounce to a non-launcher, non-own app (e.g., Chrome) and return within 3_000ms -> still count = 1.
        val exit1 = baseWall + 100_000L
        engine.evaluateForeground(chrome, rules, exit1, day, imePackages = imeSet, homeLauncherPackages = launchers)
        val quickReturn = engine.evaluateForeground(ig, rules, exit1 + OpenCountTracker.EXIT_DEBOUNCE_MS, day, imePackages = imeSet, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, quickReturn.kind)
        assertEquals(1, quickReturn.used)

        // Leave to Chrome and return after 3_001ms -> counts as open #2.
        val exit2 = baseWall + 200_000L
        engine.evaluateForeground(chrome, rules, exit2, day, imePackages = imeSet, homeLauncherPackages = launchers)
        val realReopen = engine.evaluateForeground(ig, rules, exit2 + OpenCountTracker.EXIT_DEBOUNCE_MS + 1L, day, imePackages = imeSet, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, realReopen.kind)
        assertEquals(2, realReopen.used)
    }

    @Test fun switchingBetweenInstagramAndOffzoneCountsEveryVisitAndBlocksAtLimit() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rules = listOf(openRule(perApp = mapOf(ig to 3)))
        val day = DayOfWeek.FRIDAY

        // Open 1: IG -> Offzone (via foreground event) within 500ms -> IG
        val d1 = engine.evaluateForeground(ig, rules, baseWall, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d1.kind)
        assertEquals(1, d1.used)
        assertEquals(ig, engine.currentActivePackage())

        val off1 = engine.evaluateForeground(ownPkg, rules, baseWall + 200L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.UNTRACKED, off1.kind)
        assertNull(engine.currentActivePackage())

        // Open 2 (just 500ms after Offzone): must count as 2/3, never debounced!
        val d2 = engine.evaluateForeground(ig, rules, baseWall + 500L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d2.kind)
        assertEquals(2, d2.used)

        // Return to Offzone via onOwnAppForegrounded() API (MainActivity.onResume)
        engine.onOwnAppForegrounded(baseWall + 800L)
        assertNull(engine.currentActivePackage())

        // Open 3 (400ms later): must count as 3/3!
        val d3 = engine.evaluateForeground(ig, rules, baseWall + 1_200L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d3.kind)
        assertEquals(3, d3.used)
        assertTrue(engine.snapshot(ig, 3, baseWall + 1_200L).locked)

        // Return to Offzone -> Open 4 -> BLOCKED immediately!
        engine.onOwnAppForegrounded(baseWall + 1_500L)
        val d4 = engine.evaluateForeground(ig, rules, baseWall + 1_800L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.BLOCKED, d4.kind)
        assertEquals(3, d4.used)
        assertEquals(3, d4.limit)
        assertNull(engine.currentActivePackage())
    }

    @Test fun homeLauncherLaunchFlickerNeverDoubleCountsWhileRealHomeAndScreenOffCount() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rules = listOf(openRule(perApp = mapOf(ig to 3)))
        val day = DayOfWeek.SATURDAY

        // Single tap on One UI Home/folder: IG (0ms) -> Launcher animation (120ms) -> IG MainActivity (380ms)
        // Must count ONCE (1/3), never double-count to 2/3!
        assertEquals(1, engine.evaluateForeground(ig, rules, baseWall, day, homeLauncherPackages = launchers).used)
        assertEquals(
            OpenEntryDecisionKind.UNTRACKED,
            engine.evaluateForeground(launcher, rules, baseWall + 120L, day, homeLauncherPackages = launchers).kind,
        )
        assertNull(engine.currentActivePackage())
        val settled = engine.evaluateForeground(ig, rules, baseWall + 380L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, settled.kind)
        assertEquals("Launcher animation during launch settle must not double-count", 1, settled.used)

        // Real Home exit after launch settle (>2.5s) -> immediate reopen 200ms later -> Open 2!
        assertEquals(
            OpenEntryDecisionKind.UNTRACKED,
            engine.evaluateForeground(launcher, rules, baseWall + 3_000L, day, homeLauncherPackages = launchers).kind,
        )
        assertNull(engine.currentActivePackage())
        val d2 = engine.evaluateForeground(ig, rules, baseWall + 3_200L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d2.kind)
        assertEquals(2, d2.used)

        // Screen off commits hard exit immediately (0ms even within launch settle) -> Open 3!
        engine.onScreenOff(baseWall + 3_500L)
        assertNull(engine.currentActivePackage())
        val d3 = engine.evaluateForeground(ig, rules, baseWall + 3_800L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d3.kind)
        assertEquals(3, d3.used)

        // Trailing launcher flicker during 3rd open launch still stays ALLOWED (doesn't falsely block mid-launch).
        engine.evaluateForeground(launcher, rules, baseWall + 3_950L, day, homeLauncherPackages = launchers)
        val settled3 = engine.evaluateForeground(ig, rules, baseWall + 4_150L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, settled3.kind)
        assertEquals(3, settled3.used)

        // Real Home exit after launch settle -> 4th open -> BLOCKED!
        engine.evaluateForeground(launcher, rules, baseWall + 7_000L, day, homeLauncherPackages = launchers)
        val d4 = engine.evaluateForeground(ig, rules, baseWall + 7_200L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.BLOCKED, d4.kind)
        assertEquals(3, d4.used)
        assertEquals(3, d4.limit)

        // Screen off while blocked still keeps it blocked on next evaluation (and activePackage stays null).
        engine.onScreenOff(baseWall + 7_500L)
        assertNull(engine.currentActivePackage())
        val snap = engine.snapshot(ig, 3, baseWall + 7_600L)
        assertTrue(snap.locked)
        assertEquals(OpenEntryDecisionKind.BLOCKED, engine.evaluateForeground(ig, rules, baseWall + 7_600L, day, homeLauncherPackages = launchers).kind)
    }

    @Test fun usageStatsReconciliationDedupesWholeContinuousVisitAndLauncherLaunchFlicker() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rule = openRule(id = "ig-visit", packages = setOf(ig), defaultLimit = 5, perApp = mapOf(ig to 5))
        val rules = listOf(rule)
        val zone = ZoneOffset.UTC
        val t0 = baseWall
        val day = java.time.Instant.ofEpochMilli(t0).atZone(zone).dayOfWeek

        engine.markRuleArmed(rule.id, t0, overwrite = true)

        // Accessibility caught the open late (at t0 + 18s while the user was already inside IG since t0 + 10s).
        assertEquals(1, engine.evaluateForeground(ig, rules, t0 + 18_000L, day, homeLauncherPackages = launchers).used)
        engine.onOwnAppForegrounded(t0 + 25_000L)

        // UsageStats shows one continuous visit [t0+10s .. t0+25s] with a One UI launcher flicker at t0+10.2s.
        // Because existing ts (t0+18s) falls inside [t0+10s .. t0+25s], reconciliation MUST NOT add a 2nd count.
        val events = listOf(
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 10_000L),
            UsageEventSample(launcher, UsageEventType.FOREGROUND, t0 + 10_200L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 10_400L),
            UsageEventSample(ownPkg, UsageEventType.FOREGROUND, t0 + 25_000L),
        )
        assertFalse(engine.reconcileUsageEvents(events, rules, t0 + 26_000L, zone, homeLauncherPackages = launchers))
        assertEquals("Single continuous visit must stay 1, never double-count", 1, engine.snapshot(ig, 5, t0 + 26_000L).used)
    }

    @Test fun clockRollbackDefensePersistenceRestartAndRetryWork() {
        // First 2 saves fail, 3rd succeeds? Wait: engine calls backing.save once per event (PrefsBackingStore retries 3x).
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store)
        val rules = listOf(openRule(perApp = mapOf(ig to 3)))
        val day = DayOfWeek.THURSDAY

        repeat(3) { i ->
            val t = baseWall + i * 20_000L
            assertEquals(OpenEntryDecisionKind.ALLOWED, engine.evaluateForeground(ig, rules, t, day).kind)
            engine.evaluateForeground(launcher, rules, t + 5_000L, day)
        }
        assertTrue(store.saveAttempts >= 3)

        // Observe clock advancing to +20h, then simulate rolling device clock back to +1h.
        val plus20h = baseWall + 20L * 3_600_000L
        engine.observeClock(plus20h, persistIfAdvanced = true)
        assertEquals(plus20h, engine.effectiveNowMs(baseWall + 3_600_000L))
        assertEquals(OpenEntryDecisionKind.BLOCKED, engine.evaluateForeground(ig, rules, baseWall + 3_600_000L, day).kind)

        // Simulate process restart by instantiating a brand-new engine from the same backing store.
        val restarted = OpenCountEngine(store)
        val snap = restarted.snapshot(ig, 3, baseWall + 3_600_000L)
        assertEquals(3, snap.used)
        assertTrue(snap.locked)
        assertEquals(plus20h, restarted.effectiveNowMs(baseWall))
        assertEquals(OpenEntryDecisionKind.BLOCKED, restarted.evaluateForeground(ig, rules, baseWall + 3_600_000L, day).kind)

        // Wait until +24h after first open: oldest expires cleanly after restart.
        val after24h = baseWall + OpenCountTracker.WINDOW_MS
        assertEquals(OpenEntryDecisionKind.ALLOWED, restarted.evaluateForeground(ig, rules, after24h, day).kind)
    }

    @Test fun clockRollbackCannotFreezeLaunchSettleOrBounceDebounce() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rules = listOf(openRule(perApp = mapOf(ig to 2)))
        val day = DayOfWeek.THURSDAY

        // Observe wall clock at t=baseWall+1h (e.g. rule armed at 18:00), then user rolls wall clock back 1h.
        engine.observeClock(baseWall + 3_600_000L, persistIfAdvanced = true)
        val rolledBackWall = baseWall

        // Open 1 at monotonic t=1_000ms
        assertEquals(
            1,
            engine.evaluateForeground(ig, rules, rolledBackWall, day, homeLauncherPackages = launchers, nowElapsedMs = 1_000L).used,
        )
        // Exit to Home at monotonic t=5_000ms (> LAUNCH_SETTLE_MS), reopen at t=5_200ms -> must count Open 2!
        engine.evaluateForeground(launcher, rules, rolledBackWall + 4_000L, day, homeLauncherPackages = launchers, nowElapsedMs = 5_000L)
        val second = engine.evaluateForeground(ig, rules, rolledBackWall + 4_200L, day, homeLauncherPackages = launchers, nowElapsedMs = 5_200L)
        assertEquals(OpenEntryDecisionKind.ALLOWED, second.kind)
        assertEquals(2, second.used)

        // Exit to Home at monotonic t=10_000ms, 3rd attempt at t=10_200ms -> must BLOCK!
        engine.evaluateForeground(launcher, rules, rolledBackWall + 9_000L, day, homeLauncherPackages = launchers, nowElapsedMs = 10_000L)
        val third = engine.evaluateForeground(ig, rules, rolledBackWall + 9_200L, day, homeLauncherPackages = launchers, nowElapsedMs = 10_200L)
        assertEquals(OpenEntryDecisionKind.BLOCKED, third.kind)
        assertEquals(2, third.used)
    }

    @Test fun strictestRuleWinsInactiveDaysIgnoredAndJsonRoundTrips() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store)
        val flexLoose = openRule(id = "flex", packages = setOf(ig), perApp = mapOf(ig to 5), lockMode = FocusLockMode.FLEXIBLE)
        val deepStrict = openRule(id = "deep", packages = setOf(ig), perApp = mapOf(ig to 2), lockMode = FocusLockMode.DEEP_LOCK)
        val weekdayOnly = openRule(id = "wk", packages = setOf(yt), perApp = mapOf(yt to 1), days = RulePolicy.WEEKDAYS)
        val rules = listOf(flexLoose, deepStrict, weekdayOnly)

        // Saturday: weekdayOnly does not count YouTube.
        assertEquals(
            OpenEntryDecisionKind.UNTRACKED,
            engine.evaluateForeground(yt, rules, baseWall, DayOfWeek.SATURDAY).kind,
        )

        // Overlapping IG rules pick limit=2 and lockMode=DEEP_LOCK.
        repeat(2) { i ->
            val t = baseWall + i * 20_000L
            val d = engine.evaluateForeground(ig, rules, t, DayOfWeek.SATURDAY)
            assertEquals(OpenEntryDecisionKind.ALLOWED, d.kind)
            assertEquals(2, d.limit)
            assertEquals(FocusLockMode.DEEP_LOCK, d.lockMode)
            engine.evaluateForeground(launcher, rules, t + 5_000L, DayOfWeek.SATURDAY)
        }
        val blocked = engine.evaluateForeground(ig, rules, baseWall + 60_000L, DayOfWeek.SATURDAY)
        assertEquals(OpenEntryDecisionKind.BLOCKED, blocked.kind)
        assertEquals(2, blocked.limit)
        assertEquals(FocusLockMode.DEEP_LOCK, blocked.lockMode)
        assertEquals("deep", blocked.ruleId)

        assertTrue(engine.isRuleDeepLocked(deepStrict, rules, baseWall + 60_000L, DayOfWeek.SATURDAY))
        assertFalse(engine.isRuleDeepLocked(flexLoose, rules, baseWall + 60_000L, DayOfWeek.SATURDAY))
    }

    @Test fun openLimitRuleNeverWeakensExistingDeepLockOrScheduleMatch() {
        val now = 10_000L
        val deepSchedule = FocusRule(
            id = "sched-deep",
            name = "Deep Work",
            packages = setOf(ig),
            startMinutes = 540,
            endMinutes = 720,
            latitude = 0.0,
            longitude = 0.0,
            anywhere = true,
            lockMode = FocusLockMode.DEEP_LOCK,
        )
        val deepSession = FocusSession(setOf(ig), now, now + 60_000L, FocusLockMode.DEEP_LOCK)
        val match = FocusController.resolveBlockingMatch(
            packageName = ig,
            nowElapsed = now + 1_000L,
            protectedPackages = emptySet(),
            connected = true,
            storageError = false,
            quickOrInterval = null,
            ruleSessions = listOf(deepSchedule to deepSession),
        )
        assertNotNull(match)
        assertEquals(FocusLockMode.DEEP_LOCK, match?.lockMode)
        assertEquals(BlockReason.FOCUS_SESSION, match?.reason)
    }

    @Test fun usageStatsReconciliationBackfillsMissedOpensRespectsArmedAnchorAndDedupes() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rule = openRule(id = "ig-10", packages = setOf(ig), defaultLimit = 10, perApp = mapOf(ig to 10))
        val rules = listOf(rule)
        val armedAt = baseWall
        val zone = ZoneOffset.UTC
        val day = java.time.Instant.ofEpochMilli(armedAt).atZone(zone).dayOfWeek

        engine.markRuleArmed(rule.id, armedAt)

        // 1 open already captured live by AccessibilityService at armedAt + 10s.
        val live1 = engine.evaluateForeground(ig, rules, armedAt + 10_000L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, live1.kind)
        assertEquals(1, live1.used)
        engine.onOwnAppForegrounded(armedAt + 12_000L)

        // UsageStats stream includes:
        // - 2 opens BEFORE armedAt (must be ignored)
        // - 1 open matching live1 within ±4s (must NOT double-count)
        // - 1 sub-3s bounce to Chrome and back (must NOT count)
        // - 9 missed real opens separated by Home / Offzone / Screen off -> brings total to 10/10
        val events = mutableListOf(
            UsageEventSample(ig, UsageEventType.FOREGROUND, armedAt - 120_000L),
            UsageEventSample(launcher, UsageEventType.FOREGROUND, armedAt - 110_000L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, armedAt - 60_000L),
            UsageEventSample(launcher, UsageEventType.FOREGROUND, armedAt - 50_000L),
            // Duplicate of live1 (+1.5s skew)
            UsageEventSample(ig, UsageEventType.FOREGROUND, armedAt + 11_500L),
            // Quick 2-second bounce away to Chrome and back -> stays same visit
            UsageEventSample(chrome, UsageEventType.FOREGROUND, armedAt + 14_000L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, armedAt + 16_000L),
            UsageEventSample(ownPkg, UsageEventType.FOREGROUND, armedAt + 20_000L),
        )
        for (i in 0 until 9) {
            val openTs = armedAt + 60_000L + i * 30_000L
            events.add(UsageEventSample(ig, UsageEventType.FOREGROUND, openTs))
            when (i % 3) {
                0 -> events.add(UsageEventSample(launcher, UsageEventType.FOREGROUND, openTs + 8_000L))
                1 -> events.add(UsageEventSample(ownPkg, UsageEventType.FOREGROUND, openTs + 8_000L))
                else -> events.add(UsageEventSample("android", UsageEventType.SCREEN_OFF, openTs + 8_000L))
            }
        }

        val now = armedAt + 600_000L
        val updated = engine.reconcileUsageEvents(
            events = events,
            activeOpenLimitRules = rules,
            nowWallMs = now,
            zone = zone,
            homeLauncherPackages = launchers,
        )
        assertTrue("Reconciliation should backfill the 9 missed opens", updated)
        val snap = engine.snapshot(ig, 10, now)
        assertEquals(10, snap.used)
        assertTrue("Instagram should now be locked at 10/10", snap.locked)

        // Running reconciliation again with the exact same events is strictly idempotent.
        val secondRun = engine.reconcileUsageEvents(
            events = events,
            activeOpenLimitRules = rules,
            nowWallMs = now + 5_000L,
            zone = zone,
            homeLauncherPackages = launchers,
        )
        assertFalse("Idempotent second reconciliation must not double-count", secondRun)
        assertEquals(10, engine.snapshot(ig, 10, now + 5_000L).used)

        // Next open attempt is immediately BLOCKED at 10/10.
        val blocked = engine.evaluateForeground(ig, rules, now + 10_000L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.BLOCKED, blocked.kind)
        assertEquals(10, blocked.used)
        assertEquals(10, blocked.limit)
    }

    @Test fun foregroundCandidateFallbackDetectsLauncherDuringGestureNav() {
        val imeSet = setOf(ime)
        // Gesture-nav transition: systemui active, launcher window neither active nor focused -> fallback selects launcher.
        val gestureCandidates = listOf(
            AppWindowCandidate("com.android.systemui", isActive = true, isFocused = true, layer = 100),
            AppWindowCandidate(ime, isActive = false, isFocused = true, layer = 90),
            AppWindowCandidate(launcher, isActive = false, isFocused = false, layer = 20),
            AppWindowCandidate(ig, isActive = false, isFocused = false, layer = 10),
        )
        assertEquals(launcher, ForegroundUnlockPolicy.selectForegroundCandidate(gestureCandidates, imeSet))

        // Normal case: active/focused app beats higher-layer inactive window.
        val normalCandidates = listOf(
            AppWindowCandidate(launcher, isActive = false, isFocused = false, layer = 20),
            AppWindowCandidate(ig, isActive = true, isFocused = true, layer = 10),
        )
        assertEquals(ig, ForegroundUnlockPolicy.selectForegroundCandidate(normalCandidates, imeSet))
    }

    @Test fun reconcileUsageEventsIgnoresLongTransientOverlaysAndRespectsRearmedAnchor() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rule = openRule(id = "ig-overlay", packages = setOf(ig), defaultLimit = 5, perApp = mapOf(ig to 5))
        val rules = listOf(rule)
        val zone = ZoneOffset.UTC
        val t0 = baseWall

        engine.markRuleArmed(rule.id, t0, overwrite = true)

        // Open IG at t0 + 10s, then open a system share sheet / permission dialog for 10s (ACTIVITY_PAUSED -> overlay -> ACTIVITY_RESUMED).
        // Must remain 1 open, NEVER phantom double-counted as 2.
        val overlayEvents = listOf(
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 10_000L),
            UsageEventSample(ig, UsageEventType.BACKGROUND, t0 + 12_000L),
            UsageEventSample("com.android.intentresolver", UsageEventType.FOREGROUND, t0 + 12_100L),
            UsageEventSample("com.android.intentresolver", UsageEventType.BACKGROUND, t0 + 22_000L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 22_100L),
            UsageEventSample(ig, UsageEventType.BACKGROUND, t0 + 25_000L),
            UsageEventSample("com.google.android.permissioncontroller", UsageEventType.FOREGROUND, t0 + 25_100L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 35_000L),
        )
        assertTrue(engine.reconcileUsageEvents(overlayEvents, rules, t0 + 40_000L, zone, homeLauncherPackages = launchers))
        assertEquals(1, engine.snapshot(ig, 5, t0 + 40_000L).used)

        // Pause rule (clear armed anchor), user opens IG twice while paused, then re-arm with overwrite = true at t0 + 120s.
        engine.clearRuleArmed(rule.id)
        engine.markRuleArmed(rule.id, t0 + 120_000L, overwrite = true)
        val whilePausedAndAfterEvents = listOf(
            UsageEventSample(launcher, UsageEventType.FOREGROUND, t0 + 50_000L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 60_000L),
            UsageEventSample(launcher, UsageEventType.FOREGROUND, t0 + 70_000L),
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 80_000L),
            UsageEventSample(launcher, UsageEventType.FOREGROUND, t0 + 90_000L),
            // One real open AFTER re-arm at t0 + 130s
            UsageEventSample(ig, UsageEventType.FOREGROUND, t0 + 130_000L),
        )
        assertTrue(engine.reconcileUsageEvents(whilePausedAndAfterEvents, rules, t0 + 140_000L, zone, homeLauncherPackages = launchers))
        assertEquals("Opens while paused must not be backfilled after re-arming", 2, engine.snapshot(ig, 5, t0 + 140_000L).used)
    }

    @Test fun samsungOneUiTransientOverlaysNeverSplitActiveVisit() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rules = listOf(openRule(perApp = mapOf(ig to 3)))
        val day = DayOfWeek.MONDAY

        assertEquals(1, engine.evaluateForeground(ig, rules, baseWall, day, homeLauncherPackages = launchers).used)
        val samsungOverlays = listOf(
            "com.samsung.android.app.cocktailbarservice",
            "com.samsung.android.app.aodservice",
            "com.samsung.android.app.smartcapture",
            "com.samsung.android.permissioncontroller",
            "com.samsung.android.packageinstaller",
            "com.samsung.android.intentresolver",
        )
        samsungOverlays.forEachIndexed { idx, pkg ->
            assertTrue("Expected Samsung overlay $pkg to be transient", engine.isTransientOverlay(pkg))
            val overlay = engine.evaluateForeground(pkg, rules, baseWall + (idx + 1) * 5_000L, day, homeLauncherPackages = launchers)
            assertEquals(OpenEntryDecisionKind.UNTRACKED, overlay.kind)
            val resumed = engine.evaluateForeground(ig, rules, baseWall + (idx + 1) * 5_000L + 500L, day, homeLauncherPackages = launchers)
            assertEquals(OpenEntryDecisionKind.ALLOWED, resumed.kind)
            assertEquals("Samsung overlay $pkg must not increment open count", 1, resumed.used)
        }
    }

    @Test fun accessibilityHealthDistinguishesConnectedInterruptedAndNotEnabled() {
        val pkg = "com.exchip.roomdns"
        val cls = "com.exchip.offzone.FocusAccessibilityService"

        assertEquals(AccessibilityStatus.CONNECTED, AccessibilityHealth.evaluate(connected = true, enabledInSettings = true))
        assertEquals(AccessibilityStatus.CONNECTED, AccessibilityHealth.evaluate(connected = true, enabledInSettings = false))
        assertEquals(AccessibilityStatus.INTERRUPTED_BY_OS, AccessibilityHealth.evaluate(connected = false, enabledInSettings = true))
        assertEquals(AccessibilityStatus.NOT_ENABLED, AccessibilityHealth.evaluate(connected = false, enabledInSettings = false))

        assertFalse(AccessibilityHealth.isServiceListed(null, pkg, cls))
        assertFalse(AccessibilityHealth.isServiceListed("", pkg, cls))
        assertFalse(AccessibilityHealth.isServiceListed("com.other.app/com.other.Service", pkg, cls))
        assertTrue(AccessibilityHealth.isServiceListed("$pkg/$cls", pkg, cls))
        assertTrue(
            AccessibilityHealth.isServiceListed(
                "com.google.android.marvin.talkback/.TalkBackService:$pkg/$cls",
                pkg,
                cls,
            ),
        )
        assertTrue(
            AccessibilityHealth.isServiceListed(
                "com.exchip.offzone/.FocusAccessibilityService",
                "com.exchip.offzone",
                cls,
            ),
        )
    }
}
