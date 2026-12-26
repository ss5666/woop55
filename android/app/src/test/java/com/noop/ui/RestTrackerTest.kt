package com.noop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestTrackerTest {

    @Test
    fun heartRateFallingMidEffortNeverStartsARest() {
        val t = RestTracker(startMs = 0L)
        // Hard, then a long dip well under the "ready" line, then hard again. No button pressed.
        val series = List(120) { 170 } + List(180) { 95 } + List(120) { 168 }
        series.forEachIndexed { i, bpm ->
            assertFalse(t.onSample(bpm, nowMs = i * 1000L, readyAt = 120))
            assertFalse(t.resting)
        }
        assertTrue(t.efforts.isEmpty())
        assertNull(t.open(100))
    }

    @Test
    fun restMeasuresTheDropAtOneMinute() {
        val t = RestTracker(startMs = 0L)
        for (s in 0 until 240) t.onSample(150 + s / 10, s * 1000L, 120)   // peaks at 173
        t.toggle(bpm = 172, nowMs = 240_000L)
        assertTrue(t.resting)
        assertEquals(173, t.restPeak)

        // Still being measured: the drop follows the live reading.
        t.onSample(160, 250_000L, 120)
        assertEquals(EffortMark(durationS = 240, peak = 173, drop = 13), t.open(160))

        // At one minute the drop is fixed, whatever happens after.
        t.onSample(140, 300_000L, 120)
        t.onSample(110, 330_000L, 120)
        assertEquals(33, t.open(110)?.drop)

        t.toggle(bpm = 110, nowMs = 340_000L)
        assertFalse(t.resting)
        assertEquals(listOf(EffortMark(240, 173, 33)), t.efforts)
    }

    @Test
    fun readyCueFiresOncePerRest() {
        val t = RestTracker(startMs = 0L)
        t.onSample(175, 1_000L, 120)
        t.toggle(175, 2_000L)
        assertFalse(t.onSample(150, 10_000L, 120))
        assertTrue(t.onSample(120, 40_000L, 120))
        assertFalse(t.onSample(115, 41_000L, 120))
        // Next round gets its own cue.
        t.toggle(115, 50_000L)
        t.onSample(170, 60_000L, 120)
        t.toggle(170, 70_000L)
        assertTrue(t.onSample(118, 100_000L, 120))
    }

    @Test
    fun easyEffortGivesNoReadyCue() {
        val t = RestTracker(startMs = 0L)
        t.onSample(125, 1_000L, 120)
        t.toggle(125, 2_000L)
        assertFalse(t.onSample(118, 10_000L, 120))
    }

    @Test
    fun finishListsEveryEffort() {
        val never = RestTracker(0L)
        never.onSample(160, 1_000L, 120)
        assertTrue(never.finish(150, 600_000L).isEmpty())

        val t = RestTracker(0L)
        t.onSample(170, 100_000L, 120)
        t.toggle(170, 120_000L)
        t.onSample(130, 180_000L, 120)
        t.toggle(125, 200_000L)
        t.onSample(165, 260_000L, 120)
        // Ended mid-effort: the open effort is listed without a drop.
        assertEquals(
            listOf(EffortMark(120, 170, 40), EffortMark(100, 165, null)),
            t.finish(165, 300_000L),
        )
        // Ended while resting: the effort being measured is listed with its drop so far.
        t.toggle(165, 300_000L)
        assertEquals(2, t.finish(140, 320_000L).size)
        assertEquals(25, t.finish(140, 320_000L).last().drop)
    }

    @Test
    fun fadeComparesFirstAndLastDrop() {
        assertNull(RestTracker.fade(listOf(EffortMark(60, 170, 30))))
        assertEquals(
            9,
            RestTracker.fade(listOf(EffortMark(60, 170, 36), EffortMark(60, 172, 31), EffortMark(60, 174, 27), EffortMark(60, 170, null))),
        )
    }
}
