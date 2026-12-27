package com.noop.analytics.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortStressTest {
    private fun flat(from: Long, to: Long, bpm: Int) = (from until to).map { it to bpm }

    @Test
    fun curveAnchors() {
        assertEquals(1.5, ShortStress.level(65.0, 65.0), 1e-9)      // at the reference: baseline
        assertEquals(2.0, ShortStress.level(80.0, 65.0), 1e-9)      // +15 bpm: exactly High
        assertTrue(ShortStress.level(55.0, 65.0) < 1.5)
        assertTrue(ShortStress.level(110.0, 65.0) > 2.5)
    }

    @Test
    fun onePointEveryThreeMinutesFromFiveMinuteWindows() {
        val pts = ShortStress.series(flat(0, 1200, 65), emptyList(), 65.0, 0, 1200)
        assertEquals(listOf(300L, 480L, 660L, 840L, 1020L, 1200L), pts.map { it.ts })
        pts.forEach { assertEquals(1.5, it.level!!, 1e-9) }
    }

    @Test
    fun tracksAStepInHeartRate() {
        val hr = flat(0, 900, 65) + flat(900, 1800, 85)
        val pts = ShortStress.series(hr, emptyList(), 65.0, 0, 1800)
        assertEquals(1.5, pts.first { it.ts == 840L }.level!!, 1e-9)
        val after = pts.first { it.ts == 1380L }
        assertEquals(85.0, after.meanHr!!, 1e-9)
        assertTrue(after.level!! > 2.0)
    }

    @Test
    fun thinWindowIsNotScored() {
        val hr = flat(0, 100, 70)   // 100 readings in a 300 s window
        val p = ShortStress.series(hr, emptyList(), 65.0, 0, 300).single()
        assertNull(p.level)
        assertFalse(p.moving)
    }

    @Test
    fun movingAndSettlingWindowsAreLeftBlankThenScoringResumes() {
        // Calm, a 5-minute walk at 110, then heart rate back at 66.
        val hr = flat(0, 600, 66) + flat(600, 900, 110) + flat(900, 2400, 66)
        val motion = (0L until 2400L).map { it to (it in 600 until 900) }
        val pts = ShortStress.series(hr, motion, 65.0, 0, 2400)
        assertNotNull(pts.first { it.ts == 480L }.level)
        val walk = pts.first { it.ts == 840L }
        assertTrue(walk.moving); assertNull(walk.level)
        // 1020 still holds 120 s of walking (40%): moving. 1200 holds none and HR is back: scored.
        assertTrue(pts.first { it.ts == 1020L }.moving)
        val back = pts.first { it.ts == 1200L }
        assertFalse(back.moving); assertNotNull(back.level)
    }

    @Test
    fun settlingStopsAfterThreeWindowsSoATenseSpellIsNotHidden() {
        // Walk, then heart rate stays at 90 while still.
        val hr = flat(0, 300, 110) + flat(300, 3000, 90)
        val motion = (0L until 3000L).map { it to (it < 300) }
        val pts = ShortStress.series(hr, motion, 65.0, 0, 3000)
        val still = pts.filter { it.ts >= 660L }          // windows with no walking in them
        assertTrue(still.take(3).all { it.level == null && it.moving })
        assertTrue(still.drop(3).all { it.level != null && it.level!! > 2.0 })
    }

    @Test
    fun dayFloorIsTheTenthPercentile() {
        assertNull(ShortStress.dayFloor(List(50) { 60 }))
        assertEquals(60.0, ShortStress.dayFloor((60 until 260).toList().shuffled(java.util.Random(1)))!! - 19.0, 1e-9)
    }
}
