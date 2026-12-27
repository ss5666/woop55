package com.noop.analytics.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthRangeTest {
    private val steady = listOf(58.0, 59.0, 57.0, 58.0, 60.0, 58.0, 59.0, 57.0, 58.0, 58.0)

    @Test
    fun needsAWeekOfHistory() {
        assertNull(HealthRange.check("rhr", 58.0, steady.take(6), 3.0))
        assertNotNull(HealthRange.check("rhr", 58.0, steady.take(7), 3.0))
        assertNull(HealthRange.check("rhr", null, steady, 3.0))
    }

    @Test
    fun floorKeepsASteadyBaselineFromFlaggingNoise() {
        // SD is under 1 bpm, so two SDs would flag 61; the 3 bpm floor does not.
        assertTrue(HealthRange.check("rhr", 61.0, steady, 3.0)!!.inRange)
        assertFalse(HealthRange.check("rhr", 66.0, steady, 3.0)!!.inRange)
        assertFalse(HealthRange.check("rhr", 50.0, steady, 3.0)!!.inRange)
    }

    @Test
    fun wideHistoryUsesTwoStandardDeviations() {
        val hrv = listOf(40.0, 80.0, 40.0, 80.0, 40.0, 80.0, 40.0, 80.0)   // mean 60, sd 20
        val band = HealthRange.band(hrv, 8.0)!!
        assertEquals(20.0, band.first, 1e-9)
        assertEquals(100.0, band.second, 1e-9)
    }

    @Test
    fun missingDaysAreSkippedAndCountsAddUp() {
        val gaps: List<Double?> = steady.flatMap { listOf(it, null) }
        val r = HealthRange.Result(
            listOfNotNull(
                HealthRange.check("rhr", 58.0, gaps, 3.0),
                HealthRange.check("resp", 21.0, List(10) { 17.0 }, 1.0),
            ),
        )
        assertEquals(2, r.total)
        assertEquals(1, r.inRange)
    }
}
