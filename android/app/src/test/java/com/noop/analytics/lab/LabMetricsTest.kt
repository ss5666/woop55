package com.noop.analytics.lab

import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LabMetricsTest {

    @Test
    fun denseFillsShortGapsAndLeavesLongOnesEmpty() {
        val x = LabMetrics.dense(ts = listOf(100L, 103L, 120L), bpm = listOf(80, 82, 90), from = 100L, to = 121L)
        assertEquals(22, x.size)
        assertEquals(80, x[1]) // carried
        assertEquals(82, x[3])
        assertEquals(82, x[8]) // 5 s carried from index 3
        assertEquals(0, x[9]) // beyond the fill limit
        assertEquals(0, x[19])
        assertEquals(90, x[20])
    }

    @Test
    fun fitExpRecoversAKnownFallAndRise() {
        val fall = DoubleArray(150) { 110.0 + 60.0 * exp(-it / 40.0) }
        val f = LabMetrics.fitExp(fall)
        assertNotNull(f)
        assertEquals(40.0, f!!.tauS, 0.5)
        assertTrue(f.amplitude > 0)
        val rise = DoubleArray(150) { 170.0 - 60.0 * exp(-it / 30.0) }
        val r = LabMetrics.fitExp(rise)
        assertNotNull(r)
        assertEquals(30.0, r!!.tauS, 0.5)
        assertTrue(r.amplitude < 0)
    }

    @Test
    fun fitExpRefusesAShortOrFlatSegment() {
        assertNull(LabMetrics.fitExp(DoubleArray(30) { 100.0 - it }))
        assertNull(LabMetrics.fitExp(DoubleArray(100) { 120.0 }))
    }

    /** Eight efforts of 120 s work (rise tau 30) and 90 s rest (fall tau 45). */
    private fun intervalSession(): IntArray {
        val hr = ArrayList<Int>()
        var cur = 100.0
        repeat(8) {
            val start = cur
            for (t in 0 until 120) {
                cur = 170.0 - (170.0 - start) * exp(-t / 30.0)
                hr.add(cur.toInt())
            }
            val top = cur
            for (t in 0 until 90) {
                cur = 110.0 + (top - 110.0) * exp(-t / 45.0)
                hr.add(cur.toInt())
            }
        }
        return hr.toIntArray()
    }

    @Test
    fun anIntervalSessionYieldsItsEffortsRecoveriesAndKinetics() {
        val s = LabMetrics.smooth(intervalSession())
        val turns = LabMetrics.turns(s)
        assertEquals(8, turns.count { it.isPeak })
        val rec = LabMetrics.recoveries(s, turns, minPeakBpm = 150.0)
        assertTrue(rec.recoveries.size >= 7)
        assertNotNull(rec.meanDrop60)
        assertTrue(rec.meanDrop60!! in 30.0..50.0)
        val k = LabMetrics.kinetics(s, turns)
        assertNotNull(k.tauOnS)
        assertTrue("tau-on was ${k.tauOnS}", k.tauOnS!! in 24.0..40.0)
    }

    @Test
    fun driftComparesTheHalvesAfterTheWarmUp() {
        // 5 min warm-up, then 20 min at 140 and 20 min at 147.
        val x = IntArray(300 + 2400) { if (it < 300) 110 else if (it < 1500) 140 else 147 }
        val d = LabMetrics.drift(x)
        assertNotNull(d)
        assertEquals(5.0, d!!.pct, 0.01)
        assertNull(LabMetrics.drift(IntArray(600) { 140 })) // too short
    }

    @Test
    fun criticalSpeedIsRecoveredFromBestEffortsAndIgnoresEasyRuns() {
        val hard = listOf(240.0, 600.0, 900.0, 1800.0).map { LabMetrics.Effort(it, 4.0 * it + 200.0) }
        val easy = listOf(LabMetrics.Effort(700.0, 2000.0), LabMetrics.Effort(1500.0, 4500.0))
        val cs = LabMetrics.criticalSpeed(hard + easy)
        assertNotNull(cs)
        assertEquals(4.0, cs!!.speedMps, 1e-6)
        assertEquals(200.0, cs.dPrimeM, 1e-6)
        assertEquals(4, cs.bands)
        assertEquals(250.0, cs.paceSecPerKm, 1e-6)
        assertEquals(700.0, cs.timeForS(3000.0)!!, 1e-6)
        assertNull(LabMetrics.criticalSpeed(hard.take(1)))
    }

    @Test
    fun trendSeparatesARealChangeFromNoise() {
        val falling = (0 until 12).map { 900.0 - 4.0 * it + if (it % 2 == 0) 3.0 else -3.0 }
        val t = LabMetrics.trend(falling)
        assertNotNull(t)
        assertEquals(LabMetrics.Direction.DOWN, t!!.direction)
        val wobble = listOf(900.0, 905.0, 897.0, 903.0, 899.0, 904.0, 898.0, 902.0, 900.0, 901.0)
        assertEquals(LabMetrics.Direction.FLAT, LabMetrics.trend(wobble)!!.direction)
        assertNull(LabMetrics.trend(listOf(1.0, 2.0, 3.0)))
    }
}
