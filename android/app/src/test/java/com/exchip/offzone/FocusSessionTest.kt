package com.exchip.offzone

import org.junit.Assert.*
import org.junit.Test

class FocusSessionTest {
    @Test fun sessionExpiresAndProtectsRecoveryApps() {
        assertEquals(listOf(15, 25, 50, 90), FocusSession.durations)
        val selected = mutableSetOf("example.distraction", "example.dialer")
        val session = FocusSession.start(selected, 15, 1_000, FocusLockMode.DEEP_LOCK)
        selected.clear()
        assertEquals(FocusLockMode.DEEP_LOCK, session.lockMode)
        assertEquals(0.5f, session.progress(1_000 + 450_000L), 0.001f)
        assertTrue(session.blocks("example.distraction", 900_999, emptySet()))
        assertFalse(session.blocks("example.distraction", 901_000, emptySet()))
        assertFalse(session.blocks("example.dialer", 2_000, setOf("example.dialer")))
        assertFalse(session.blocks("example.other", 2_000, emptySet()))
        assertEquals(0L, session.remaining(999))
        assertEquals(0L, session.remaining(Long.MAX_VALUE))
        val ninety = FocusSession.start(setOf("a"), 90, 0, FocusLockMode.COOLDOWN)
        assertEquals(90 * 60_000L, ninety.remaining(0))
        assertEquals(FocusLockMode.COOLDOWN, ninety.lockMode)
        listOf(0, -1, 1, 2, Int.MAX_VALUE).forEach { duration ->
            assertThrows(IllegalArgumentException::class.java) { FocusSession.start(setOf("a"), duration, 0) }
        }
        assertThrows(IllegalArgumentException::class.java) { FocusSession.start(emptySet(), 15, 0) }
        assertThrows(IllegalArgumentException::class.java) { FocusSession.start(setOf(""), 15, 0) }
        assertThrows(IllegalArgumentException::class.java) { FocusSession.start(setOf("a"), 15, Long.MAX_VALUE) }
    }

    @Test fun intervalCycleTransitionsBreakSkippingAndRoundCompletion() {
        assertEquals(25, IntervalPreset.POMO_25.focusMinutes)
        assertEquals(5, IntervalPreset.POMO_25.breakMinutes)
        assertEquals(50, IntervalPreset.POMO_50.focusMinutes)
        assertEquals(10, IntervalPreset.POMO_50.breakMinutes)
        assertEquals(90, IntervalPreset.POMO_90.focusMinutes)
        assertEquals(15, IntervalPreset.POMO_90.breakMinutes)

        assertThrows(IllegalArgumentException::class.java) {
            IntervalCycleState.start(IntervalPreset.POMO_25, rounds = 7, packages = setOf("a"), nowElapsed = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IntervalCycleState.start(IntervalPreset.POMO_90, rounds = 4, packages = setOf("a"), nowElapsed = 0L)
        }

        val t0 = 10_000L
        val cycle = IntervalCycleState.start(
            preset = IntervalPreset.POMO_25,
            rounds = 2,
            packages = setOf("example.social"),
            nowElapsed = t0,
            lockMode = FocusLockMode.COOLDOWN,
            cycleId = "cycle-1",
        )
        assertTrue(cycle.isBlocking)
        assertNotNull(cycle.toFocusSession())

        // Still inside round 1 focus.
        val (midFocus, midCompleted) = cycle.advance(t0 + 10 * 60_000L)
        assertEquals(IntervalPhase.FOCUS, midFocus!!.phase)
        assertEquals(1, midFocus.currentRound)
        assertTrue(midCompleted.isEmpty())

        // At 25 min, round 1 completes once and transitions to REST (shields lifted).
        val (inBreak, round1Done) = cycle.advance(t0 + 25 * 60_000L)
        assertNotNull(inBreak)
        assertEquals(IntervalPhase.REST, inBreak!!.phase)
        assertEquals(1, inBreak.currentRound)
        assertFalse(inBreak.isBlocking)
        assertNull(inBreak.toFocusSession())
        assertEquals(listOf(1), round1Done)
        assertEquals(5 * 60_000L, inBreak.remaining(t0 + 25 * 60_000L))

        // Skipping break jumps immediately to round 2 FOCUS.
        val skipped = inBreak.skipBreak(t0 + 26 * 60_000L)
        assertEquals(IntervalPhase.FOCUS, skipped.phase)
        assertEquals(2, skipped.currentRound)
        assertTrue(skipped.isBlocking)

        // Completing round 2 finishes the entire cycle and returns round 2 once.
        val (afterCycle, round2Done) = skipped.advance(t0 + 51 * 60_000L)
        assertNull(afterCycle)
        assertEquals(listOf(2), round2Done)

        // Multi-phase catch-up across focus + break + focus finishes cleanly with unique round keys.
        val (caughtUp, bothDone) = cycle.advance(t0 + 60 * 60_000L)
        assertNull(caughtUp)
        assertEquals(listOf(1, 2), bothDone)

        val stats = FocusStatsStore.InMemoryStatsStorage()
        val today = java.time.LocalDate.of(2026, 11, 1)
        bothDone.forEach { round ->
            FocusStatsStore.recordCompletedSession(stats, "interval|${cycle.cycleId}|r$round", cycle.preset.focusMinutes, today)
        }
        // Re-recording the same round keys does not inflate stats.
        bothDone.forEach { round ->
            FocusStatsStore.recordCompletedSession(stats, "interval|${cycle.cycleId}|r$round", cycle.preset.focusMinutes, today)
        }
        val snapshot = FocusStatsStore.insightsSnapshot(stats, today)
        assertEquals(50, snapshot.todayMinutes)
        assertEquals(2, snapshot.completedSessions)
    }
}
