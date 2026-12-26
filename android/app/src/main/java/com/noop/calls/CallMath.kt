package com.noop.calls

import kotlin.math.abs
import kotlin.math.sqrt

/*
 * CallMath.kt — the pure, Android-free arithmetic behind call tracking. No I/O, no clock reads, so
 * every function here is unit-testable on the JVM.
 *
 * Everything is APPROXIMATE and not medical advice: the numbers describe how the wearer's own heart
 * rate moved around a phone call, relative to the few minutes before it.
 */
internal object CallMath {

    /** Median of plausible heart-rate samples; null when there is nothing usable. */
    fun median(values: List<Int>): Int? {
        val v = values.filter { it in 30..230 }.sorted()
        if (v.isEmpty()) return null
        val mid = v.size / 2
        return if (v.size % 2 == 1) v[mid] else (v[mid - 1] + v[mid]) / 2
    }

    /** Mean of plausible heart-rate samples; null when there is nothing usable. */
    fun mean(values: List<Int>): Int? {
        val v = values.filter { it in 30..230 }
        if (v.isEmpty()) return null
        return (v.sum().toDouble() / v.size).toInt()
    }

    /**
     * RMSSD (ms) over a run of R-R intervals. Out-of-range beats and successive jumps over 20% are
     * dropped as artifacts. Returns null when too few clean pairs remain to mean anything.
     */
    fun rmssd(rrMs: List<Int>): Double? {
        val clean = rrMs.filter { it in 300..2000 }
        if (clean.size < 20) return null
        var sum = 0.0
        var n = 0
        for (i in 1 until clean.size) {
            val a = clean[i - 1]
            val d = clean[i] - a
            if (abs(d) > 0.2 * a) continue
            sum += d.toDouble() * d.toDouble()
            n++
        }
        if (n < 15) return null
        return sqrt(sum / n)
    }

    /**
     * Seconds after the call ended until heart rate settled: the first moment it stayed at or under
     * `baseline + margin` for `hold` consecutive one-second samples. Null when it never settled inside
     * the samples given. Zeros (no reading) break a run rather than counting as settled.
     */
    fun recoverySeconds(post: List<Int>, baseline: Int, margin: Int = 4, hold: Int = 20): Int? {
        var run = 0
        for (i in post.indices) {
            val bpm = post[i]
            if (bpm in 1..(baseline + margin)) {
                run++
                if (run >= hold) return i - hold + 1
            } else {
                run = 0
            }
        }
        return null
    }

    /**
     * The settled heart rate after a call: the median of the last [tailSec] one-second samples, given
     * at least [minSamples] real readings in that tail. Used as the reference when nothing was
     * streaming before the call. Null when the tail is too thin to trust.
     */
    fun settledAfter(post: List<Int>, tailSec: Int = 60, minSamples: Int = 40): Int? {
        if (post.size < tailSec * 2) return null
        val tail = post.takeLast(tailSec).filter { it in 30..230 }
        if (tail.size < minSamples) return null
        return median(tail)
    }

    /** Whether the wearer should be nudged to walk now. Pure so the cadence is testable. */
    fun shouldNudge(
        stillRunSec: Int,
        stillThresholdSec: Int,
        nowMs: Long,
        lastNudgeAtMs: Long,
        repeatSec: Int,
    ): Boolean {
        if (stillRunSec < stillThresholdSec) return false
        return lastNudgeAtMs == 0L || nowMs - lastNudgeAtMs >= repeatSec * 1000L
    }

    fun toCsv(values: List<Int>): String = values.joinToString(",")

    fun fromCsv(csv: String?): List<Int> =
        if (csv.isNullOrBlank()) emptyList() else csv.split(',').mapNotNull { it.trim().toIntOrNull() }
}

/**
 * Walking detector over the PHONE's accelerometer. During a call the phone is at the ear or in the
 * hand, so its motion is the one real-time movement signal available (the strap's motion only
 * reaches the app in periodic offloads). A slow average tracks gravity; a step is an upward crossing
 * of the remaining dynamic acceleration, with a refractory gap so one footfall counts once.
 *
 * Limit, stated plainly: with the phone lying on a desk and the call on earbuds, this sees no steps.
 */
internal class PhoneStepDetector {
    private var gravity = 9.81f
    private var above = false
    private var lastStepNs = 0L
    private val recentStepMs = ArrayDeque<Long>()

    var totalSteps: Int = 0
        private set

    @Synchronized
    fun onAccel(x: Float, y: Float, z: Float, eventNs: Long, wallMs: Long) {
        val mag = sqrt(x * x + y * y + z * z)
        gravity = gravity * 0.97f + mag * 0.03f
        val dyn = mag - gravity
        if (!above && dyn > STEP_ON && eventNs - lastStepNs > REFRACTORY_NS) {
            above = true
            lastStepNs = eventNs
            totalSteps++
            recentStepMs.addLast(wallMs)
            while (recentStepMs.isNotEmpty() && wallMs - recentStepMs.first() > 60_000L) {
                recentStepMs.removeFirst()
            }
        } else if (above && dyn < STEP_OFF) {
            above = false
        }
    }

    @Synchronized
    fun stepsInLast(windowMs: Long, nowMs: Long): Int = recentStepMs.count { nowMs - it <= windowMs }

    /** Sustained walking, not a single shuffle: at least 8 steps in the last 15 seconds. */
    fun isWalking(nowMs: Long): Boolean = stepsInLast(15_000L, nowMs) >= 8

    private companion object {
        const val STEP_ON = 1.1f
        const val STEP_OFF = 0.3f
        const val REFRACTORY_NS = 280_000_000L
    }
}
