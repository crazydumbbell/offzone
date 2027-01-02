package com.exchip.offzone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RoomHabitatStoreTest {

    @Test
    fun starterStateHasTwentyCreditsAndStarterItemsPlaced() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        val state = RoomHabitatStore.readState(storage)
        assertEquals(20, state.credits)
        assertEquals(setOf(RoomItemId.CUSHION, RoomItemId.YARN), state.unlockedIds)
        assertEquals(setOf(RoomItemId.CUSHION, RoomItemId.YARN), state.placedIds)
    }

    @Test
    fun awardIsIdempotentAndRejectsNonPositiveAmounts() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        assertFalse(RoomHabitatStore.award(storage, "zero", 0))
        assertFalse(RoomHabitatStore.award(storage, "neg", -5))
        assertFalse(RoomHabitatStore.award(storage, "   ", 10))
        assertEquals(20, RoomHabitatStore.readState(storage).credits)

        assertTrue(RoomHabitatStore.award(storage, "key-1", 10))
        assertEquals(30, RoomHabitatStore.readState(storage).credits)
        assertFalse(RoomHabitatStore.award(storage, "key-1", 10))
        assertEquals(30, RoomHabitatStore.readState(storage).credits)
    }

    @Test
    fun cooldownResistCapsAtThreePerDayAndResetsNextDay() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        assertTrue(RoomHabitatStore.awardCooldownResist(storage, "2027-01-02"))
        assertTrue(RoomHabitatStore.awardCooldownResist(storage, "2027-01-02"))
        assertTrue(RoomHabitatStore.awardCooldownResist(storage, "2027-01-02"))
        assertFalse(RoomHabitatStore.awardCooldownResist(storage, "2027-01-02"))
        assertEquals(20 + 15, RoomHabitatStore.readState(storage).credits)

        // Next day grants fresh 3 slots
        assertTrue(RoomHabitatStore.awardCooldownResist(storage, "2027-01-03"))
        assertEquals(20 + 20, RoomHabitatStore.readState(storage).credits)
    }

    @Test
    fun unlockDeductsCostAndToggleNeverRemovesUnlockStatus() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        // Starter credits = 20, LAMP costs 15
        assertEquals(UnlockResult.UNLOCKED_AND_PLACED, RoomHabitatStore.unlockOrTogglePlace(storage, RoomItemId.LAMP))
        var state = RoomHabitatStore.readState(storage)
        assertEquals(5, state.credits)
        assertTrue(RoomItemId.LAMP in state.unlockedIds)
        assertTrue(RoomItemId.LAMP in state.placedIds)

        // Toggle off removes from placed but keeps unlocked and does not refund or double charge
        assertEquals(UnlockResult.REMOVED, RoomHabitatStore.unlockOrTogglePlace(storage, RoomItemId.LAMP))
        state = RoomHabitatStore.readState(storage)
        assertEquals(5, state.credits)
        assertTrue(RoomItemId.LAMP in state.unlockedIds)
        assertFalse(RoomItemId.LAMP in state.placedIds)

        // Toggle back on places for free
        assertEquals(UnlockResult.PLACED, RoomHabitatStore.unlockOrTogglePlace(storage, RoomItemId.LAMP))
        state = RoomHabitatStore.readState(storage)
        assertEquals(5, state.credits)
        assertTrue(RoomItemId.LAMP in state.placedIds)
    }

    @Test
    fun insufficientCreditsRejectsUnlockWithoutMutation() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        // FISHBOWL costs 35, starter credits = 20
        assertEquals(UnlockResult.INSUFFICIENT_CREDITS, RoomHabitatStore.unlockOrTogglePlace(storage, RoomItemId.FISHBOWL))
        val state = RoomHabitatStore.readState(storage)
        assertEquals(20, state.credits)
        assertFalse(RoomItemId.FISHBOWL in state.unlockedIds)
        assertFalse(RoomItemId.FISHBOWL in state.placedIds)
    }

    @Test
    fun firstRuleAndCompletedSessionAreIdempotent() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        assertTrue(RoomHabitatStore.awardFirstRule(storage))
        assertFalse(RoomHabitatStore.awardFirstRule(storage))
        assertEquals(30, RoomHabitatStore.readState(storage).credits)

        assertTrue(RoomHabitatStore.awardCompletedSession(storage, "sess-1"))
        assertFalse(RoomHabitatStore.awardCompletedSession(storage, "sess-1"))
        assertEquals(40, RoomHabitatStore.readState(storage).credits)
    }

    @Test
    fun syncDailyAndStreakRewardsAwardsMilestonesOnce() {
        val storage = RoomHabitatStore.InMemoryHabitatStorage()
        val day = LocalDate.of(2027, 1, 2)
        val snap3 = FocusStatsSnapshot(todayMinutes = 25, streakDays = 3, completedSessions = 3)
        val gained1 = RoomHabitatStore.syncDailyAndStreakRewards(storage, hasEnabledRules = true, statsSnapshot = snap3, today = day)
        assertEquals(15 + 20, gained1)
        assertEquals(20 + 35, RoomHabitatStore.readState(storage).credits)

        // Calling again on same day awards 0
        val gained2 = RoomHabitatStore.syncDailyAndStreakRewards(storage, hasEnabledRules = true, statsSnapshot = snap3, today = day)
        assertEquals(0, gained2)

        // Advancing to 14-day streak on next day awards daily + streak_7 + streak_14
        val snap14 = FocusStatsSnapshot(todayMinutes = 30, streakDays = 14, completedSessions = 14)
        val gained3 = RoomHabitatStore.syncDailyAndStreakRewards(storage, hasEnabledRules = true, statsSnapshot = snap14, today = day.plusDays(1))
        assertEquals(15 + 50 + 100, gained3)
        assertEquals(20 + 35 + 165, RoomHabitatStore.readState(storage).credits)
    }

    @Test
    fun fishbowlSlotAdaptsWhenLampIsNotPlaced() {
        val spec = RoomHabitatStore.spec(RoomItemId.FISHBOWL)
        assertEquals(0.82f to 0.80f, spec.resolvedSlot(emptySet()))
        assertEquals(0.81f to 0.63f, spec.resolvedSlot(setOf(RoomItemId.LAMP)))
    }
}
