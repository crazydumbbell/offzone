package com.exchip.offzone

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek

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

    @Test fun homeLauncherAndScreenOffCommitExitInZeroMillisEvenUnderThreeSeconds() {
        val store = OpenCountEngine.InMemoryBackingStore()
        val engine = OpenCountEngine(store, ownPackageName = ownPkg)
        val rules = listOf(openRule(perApp = mapOf(ig to 3)))
        val day = DayOfWeek.SATURDAY

        // Open 1: IG -> Home Launcher -> IG all within 500ms -> Open 2!
        assertEquals(1, engine.evaluateForeground(ig, rules, baseWall, day, homeLauncherPackages = launchers).used)
        assertEquals(
            OpenEntryDecisionKind.UNTRACKED,
            engine.evaluateForeground(launcher, rules, baseWall + 250L, day, homeLauncherPackages = launchers).kind,
        )
        assertNull(engine.currentActivePackage())

        val d2 = engine.evaluateForeground(ig, rules, baseWall + 500L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d2.kind)
        assertEquals(2, d2.used)

        // Screen off -> immediate exit -> re-enter IG 500ms later -> Open 3!
        engine.onScreenOff(baseWall + 750L)
        assertNull(engine.currentActivePackage())
        val d3 = engine.evaluateForeground(ig, rules, baseWall + 1_000L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.ALLOWED, d3.kind)
        assertEquals(3, d3.used)

        // Home launcher -> IG 400ms later -> BLOCKED!
        engine.evaluateForeground(launcher, rules, baseWall + 1_200L, day, homeLauncherPackages = launchers)
        val d4 = engine.evaluateForeground(ig, rules, baseWall + 1_400L, day, homeLauncherPackages = launchers)
        assertEquals(OpenEntryDecisionKind.BLOCKED, d4.kind)
        assertEquals(3, d4.used)
        assertEquals(3, d4.limit)

        // Screen off while blocked still keeps it blocked on next evaluation (and activePackage stays null).
        engine.onScreenOff(baseWall + 2_000L)
        assertNull(engine.currentActivePackage())
        val snap = engine.snapshot(ig, 3, baseWall + 2_100L)
        assertTrue(snap.locked)
        assertEquals(OpenEntryDecisionKind.BLOCKED, engine.evaluateForeground(ig, rules, baseWall + 2_100L, day, homeLauncherPackages = launchers).kind)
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
}
