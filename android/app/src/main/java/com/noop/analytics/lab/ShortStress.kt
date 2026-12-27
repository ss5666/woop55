package com.noop.analytics.lab

import com.noop.analytics.DaytimeStress

/**
 * A fine-grained read of the daytime stress proxy: one point every [STEP_S] seconds, each the mean
 * heart rate of the preceding [WINDOW_S] seconds, placed on the same 0–3 curve the hourly timeline
 * uses ([DaytimeStress.squash], with [DaytimeStress.baselineRelativeHighMarginBPM] over the reference
 * heart rate landing exactly on the High band).
 *
 * Heart rate only. Daytime R-R off the wrist is artifact-dominated (see
 * [DaytimeStress.daytimeRMSSDScoringEnabled]) and a five-minute window would make that worse.
 *
 * The bpm margin was validated on HOURLY means. Applying it to five-minute means is a display grain
 * that has not had its own validation, so short windows read more jumpily than the hourly score:
 * standing up, a hot drink or a flight of stairs can lift a point. Windows with movement in them,
 * and the windows straight after while heart rate is still coming down, are left unscored.
 */
object ShortStress {
    const val WINDOW_S: Long = 300L
    const val STEP_S: Long = 180L
    /** Heart-rate readings a window needs (about two of its five minutes). */
    const val MIN_SAMPLES: Int = 120
    /** A window is "moving" when at least this share of its motion records are above the walk floor. */
    const val MOVING_FRACTION: Double = 0.30
    /** After movement, stay unscored while heart rate is still this far above the reference (bpm). */
    const val SETTLE_BPM: Double = 8.0
    /** ...but for no more than this many windows, so a tense hour after a walk is not hidden. */
    const val SETTLE_MAX_POINTS: Int = 3

    data class Point(
        /** Unix seconds at the END of the window. */
        val ts: Long,
        /** 0–3, or null when the window was moving, settling, or too thin. */
        val level: Double?,
        val meanHr: Double?,
        val moving: Boolean,
    )

    /** The level for a mean heart rate against a reference heart rate. */
    fun level(meanHr: Double, refHr: Double): Double {
        val sigma = DaytimeStress.marginToSigma(
            DaytimeStress.baselineRelativeHighMarginBPM, DaytimeStress.highBandFloor,
        )
        return DaytimeStress.squash((meanHr - refHr) / sigma)
    }

    /** Fallback reference when there is no cross-day baseline yet: today's 10th-percentile heart rate. */
    fun dayFloor(bpm: List<Int>): Double? {
        if (bpm.size < MIN_SAMPLES) return null
        val sorted = bpm.sorted()
        return sorted[((sorted.size - 1) * 0.10).toInt()].toDouble()
    }

    /**
     * @param hr (unix second, bpm), any order.
     * @param motion (unix second, moving?), any order; empty means motion is unknown and nothing is masked.
     * @param from first window END is `from + WINDOW_S`; points then step by [STEP_S] up to [to].
     */
    fun series(
        hr: List<Pair<Long, Int>>,
        motion: List<Pair<Long, Boolean>>,
        refHr: Double,
        from: Long,
        to: Long,
    ): List<Point> {
        val h = hr.sortedBy { it.first }
        val hTs = LongArray(h.size) { h[it].first }
        val hSum = LongArray(h.size + 1)
        for (i in h.indices) hSum[i + 1] = hSum[i] + h[i].second
        val m = motion.sortedBy { it.first }
        val mTs = LongArray(m.size) { m[it].first }
        val mSum = IntArray(m.size + 1)
        for (i in m.indices) mSum[i + 1] = mSum[i] + if (m[i].second) 1 else 0

        val out = ArrayList<Point>()
        var settling = 0
        var t = from + WINDOW_S
        while (t <= to) {
            val lo = upper(hTs, t - WINDOW_S)
            val hi = upper(hTs, t)
            val n = hi - lo
            val mean = if (n >= MIN_SAMPLES) (hSum[hi] - hSum[lo]).toDouble() / n else null
            val mLo = upper(mTs, t - WINDOW_S)
            val mHi = upper(mTs, t)
            val moving = mHi > mLo && (mSum[mHi] - mSum[mLo]).toDouble() / (mHi - mLo) >= MOVING_FRACTION
            if (moving) {
                settling = SETTLE_MAX_POINTS
                out.add(Point(t, null, mean, true))
            } else if (mean == null) {
                out.add(Point(t, null, null, false))
            } else if (settling > 0 && mean > refHr + SETTLE_BPM) {
                settling--
                out.add(Point(t, null, mean, true))
            } else {
                settling = 0
                out.add(Point(t, level(mean, refHr), mean, false))
            }
            t += STEP_S
        }
        return out
    }

    /** Index of the first element greater than [key]. */
    private fun upper(a: LongArray, key: Long): Int {
        var lo = 0
        var hi = a.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (a[mid] <= key) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
