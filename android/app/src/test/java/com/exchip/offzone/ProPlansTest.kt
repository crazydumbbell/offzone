package com.exchip.offzone

import com.revenuecat.purchases.models.Period
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ProPlansTest {
    private fun plan(micros: Long, annual: Boolean = false, currency: String = "USD") = ProPlan("p", annual, "x", micros, currency, null)

    @Test fun trialLengthAndSavingsComeFromStoreAmounts() {
        assertEquals(3, ProPlans.days(Period(3, Period.Unit.DAY, "P3D")))
        assertEquals(7, ProPlans.days(Period(1, Period.Unit.WEEK, "P1W")))
        assertEquals(50, ProPlans.savingsPercent(plan(29_990_000, true), plan(4_990_000)))   // 29.99 against 12 x 4.99 (49.92% -> 50%)
        assertEquals(50, ProPlans.savingsPercent(plan(30_000_000, true), plan(5_000_000)))   // exact 50%
        assertEquals(17, ProPlans.savingsPercent(plan(49_990_000, true), plan(5_000_000)))   // 16.68% -> 17%
        assertNull(ProPlans.savingsPercent(plan(60_000_000, true), plan(4_990_000)))          // yearly is not cheaper
        assertNull(ProPlans.savingsPercent(plan(29_990_000, true, "EUR"), plan(4_990_000)))   // never compare two currencies
        assertEquals("\$2.50", ProPlans.perMonth(plan(29_990_000, true), Locale.US))
        assertTrue(ProPlans.perMonth(plan(29_990_000, true), Locale.KOREA)!!.endsWith("2.50"))     // a Korean locale must still show cents for USD
        assertTrue(ProPlans.money(0, "USD", Locale.KOREA)!!.endsWith("0.00"))
        assertEquals("49,000", ProPlans.money(49_000_000_000L, "KRW", Locale.KOREA)!!.filter { it.isDigit() || it == ',' })
        assertEquals(listOf(0, 2, 3), ProPlans.timelineDays(3))
        assertEquals(listOf(0, 1), ProPlans.timelineDays(1))
    }

    @Test fun annualAlwaysLeadsRegardlessOfTrials() {
        val monthly = ProPlan("m", false, "x", 4_990_000, "USD", 14)
        val yearly = ProPlan("a", true, "x", 29_990_000, "USD", null)
        // Explicit annual default even when monthly advertises a store trial.
        assertEquals("a", ProPlans.defaultPlan(listOf(monthly, yearly))?.id)
        assertEquals(listOf("a", "m"), ProPlans.ordered(listOf(monthly, yearly)).map { it.id })
        val plain = ProPlan("m", false, "x", 4_990_000, "USD", null)
        assertEquals("a", ProPlans.defaultPlan(listOf(plain, yearly))?.id)
        assertEquals(setOf("m", "a"), ProPlans.ordered(listOf(plain, yearly)).map { it.id }.toSet())
        assertNull(ProPlans.defaultPlan(emptyList()))
    }

    @Test fun lifetimePlanOrderingAndSavingsExclusion() {
        val monthly = ProPlan("m", false, "$4.99", 4_990_000, "USD", null)
        val yearly = ProPlan("a", true, "$29.99", 29_990_000, "USD", null)
        val lifetime = ProPlan("l", false, "$89.99", 89_990_000, "USD", null, lifetime = true)
        assertNull(ProPlans.savingsPercent(yearly, lifetime))
        assertEquals(listOf("a", "l", "m"), ProPlans.ordered(listOf(monthly, lifetime, yearly)).map { it.id })
        val trialMonthly = ProPlan("m", false, "$4.99", 4_990_000, "USD", 14)
        assertEquals(listOf("a", "l", "m"), ProPlans.ordered(listOf(lifetime, yearly, trialMonthly)).map { it.id })
        assertEquals(3, (lifetime.micros / yearly.micros).toInt())
    }

    @Test fun reminderIsOneDayBeforeTheTrialEndsAndSkippedForShortTrials() {
        assertEquals(2 * 86_400_000L + 1_000L, TrialReminder.reminderAt(1_000L, 3))
        assertNull(TrialReminder.reminderAt(1_000L, 1))
    }
}
