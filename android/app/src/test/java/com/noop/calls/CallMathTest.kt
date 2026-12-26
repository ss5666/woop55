package com.noop.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallMathTest {

    @Test
    fun medianIgnoresImplausibleSamples() {
        assertEquals(70, CallMath.median(listOf(0, 68, 70, 72, 400)))
        assertNull(CallMath.median(listOf(0, 0)))
    }

    @Test
    fun recoveryIsTheStartOfTheFirstSettledRun() {
        // 30 s elevated, then settled at baseline.
        val post = List(30) { 95 } + List(40) { 72 }
        assertEquals(30, CallMath.recoverySeconds(post, baseline = 70))
    }

    @Test
    fun recoveryIsNullWhenTheHeartNeverSettles() {
        assertNull(CallMath.recoverySeconds(List(120) { 95 }, baseline = 70))
    }

    @Test
    fun aMissingReadingBreaksASettledRun() {
        val post = List(10) { 72 } + listOf(0) + List(10) { 72 }
        assertNull(CallMath.recoverySeconds(post, baseline = 70))
    }

    @Test
    fun nudgeWaitsForTheStillThresholdThenRepeatsOnItsInterval() {
        assertFalse(CallMath.shouldNudge(119, 120, nowMs = 1_000_000, lastNudgeAtMs = 0, repeatSec = 180))
        assertTrue(CallMath.shouldNudge(120, 120, nowMs = 1_000_000, lastNudgeAtMs = 0, repeatSec = 180))
        assertFalse(CallMath.shouldNudge(200, 120, nowMs = 1_100_000, lastNudgeAtMs = 1_000_000, repeatSec = 180))
        assertTrue(CallMath.shouldNudge(400, 120, nowMs = 1_180_000, lastNudgeAtMs = 1_000_000, repeatSec = 180))
    }

    @Test
    fun rmssdNeedsEnoughCleanBeats() {
        assertNull(CallMath.rmssd(listOf(800, 810, 790)))
        val steady = List(60) { if (it % 2 == 0) 800 else 820 }
        assertEquals(20.0, CallMath.rmssd(steady)!!, 0.001)
    }

    @Test
    fun settledLevelComesFromTheTailAndNeedsEnoughReadings() {
        val post = List(120) { 95 } + List(60) { 71 }
        assertEquals(71, CallMath.settledAfter(post))
        assertNull(CallMath.settledAfter(List(90) { 71 })) // window too short
        assertNull(CallMath.settledAfter(List(120) { 95 } + List(60) { 0 })) // no readings in the tail
    }

    @Test
    fun csvRoundTrips() {
        val v = listOf(0, 72, 95)
        assertEquals(v, CallMath.fromCsv(CallMath.toCsv(v)))
        assertEquals(emptyList<Int>(), CallMath.fromCsv(null))
    }

    @Test
    fun stepsAreCountedFromFootfallsAndWalkingNeedsSeveral() {
        val d = PhoneStepDetector()
        var ns = 0L
        var ms = 0L
        // Two footfalls a second for 10 s: a sharp peak then quiet, sampled at 50 Hz.
        repeat(500) { i ->
            val peak = i % 25 == 0
            d.onAccel(0f, 0f, if (peak) 14f else 9.81f, ns, ms)
            ns += 20_000_000L
            ms += 20L
        }
        assertTrue("expected roughly 20 steps, got ${d.totalSteps}", d.totalSteps in 15..22)
        assertTrue(d.isWalking(ms))
        // A phone lying still counts nothing more.
        val before = d.totalSteps
        repeat(500) {
            d.onAccel(0f, 0f, 9.81f, ns, ms)
            ns += 20_000_000L
            ms += 20L
        }
        assertEquals(before, d.totalSteps)
        assertFalse(d.isWalking(ms + 20_000L))
    }
}
