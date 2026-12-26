package com.noop.analytics.lab

import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sqrt

/*
 * LabMetrics.kt — sport-science measures a lab would take, computed from the strap's per-second heart
 * rate. Pure Kotlin: no Android, no I/O, no clock reads, so every function is JVM-testable.
 *
 * Methods (all standard, all approximations from an optical wrist sensor — not medical advice):
 *  - Cardiac drift: first-half vs second-half mean HR of a steady session (aerobic decoupling's
 *    heart-rate half; assumes the effort itself was steady).
 *  - Intra-session recovery: the drop in the 30 s / 60 s after each heart-rate peak inside a session,
 *    and how that drop FADES from the early efforts to the late ones.
 *  - Heart-rate kinetics: mono-exponential time constants for the rise at the start of an effort
 *    (tau-on) and the fall after it (tau-off). Smaller is fitter.
 *  - Critical speed: the two-parameter distance-time model d = CS * t + D', fitted to the best runs
 *    in several duration bands.
 *  - Trend verdicts: Mann-Kendall test + Theil-Sen slope, so a line that merely wobbles is reported
 *    as "no real change" instead of as progress.
 */
object LabMetrics {

    // ── Series preparation ────────────────────────────────────────────────────────────────────────

    /**
     * A dense one-sample-per-second series over [from, to] (unix seconds, inclusive). 0 means "no
     * reading". Gaps of up to [maxFill] seconds are carried forward; longer gaps stay empty, so a
     * disconnect is never papered over.
     */
    fun dense(ts: List<Long>, bpm: List<Int>, from: Long, to: Long, maxFill: Int = 5): IntArray {
        if (to < from) return IntArray(0)
        val n = (to - from + 1).coerceAtMost(6L * 3600L).toInt()
        val out = IntArray(n)
        val count = minOf(ts.size, bpm.size)
        for (i in 0 until count) {
            val t = ts[i]
            if (t < from || t > to) continue
            val k = (t - from).toInt()
            val b = bpm[i]
            if (k < n && b in 30..250) out[k] = b
        }
        var last = 0
        var gap = 0
        for (i in 0 until n) {
            if (out[i] > 0) {
                last = out[i]
                gap = 0
            } else if (last > 0 && gap < maxFill) {
                out[i] = last
                gap++
            } else {
                last = 0
            }
        }
        return out
    }

    /** Centred moving average over [window] seconds, ignoring empty samples. 0.0 = no reading. */
    fun smooth(x: IntArray, window: Int = 5): DoubleArray {
        val half = window / 2
        val out = DoubleArray(x.size)
        for (i in x.indices) {
            if (x[i] <= 0) continue
            var sum = 0
            var n = 0
            val lo = maxOf(0, i - half)
            val hi = minOf(x.size - 1, i + half)
            for (j in lo..hi) {
                if (x[j] > 0) {
                    sum += x[j]
                    n++
                }
            }
            out[i] = if (n > 0) sum.toDouble() / n else 0.0
        }
        return out
    }

    // ── Cardiac drift ─────────────────────────────────────────────────────────────────────────────

    data class Drift(val firstHalfBpm: Double, val secondHalfBpm: Double, val pct: Double)

    /**
     * Heart-rate drift across a session: after dropping [warmupS], the mean HR of the second half
     * against the first. Needs at least [minWorkS] of work after the warm-up and 80% sensor coverage
     * in each half; otherwise null (no guess).
     */
    fun drift(x: IntArray, warmupS: Int = 300, minWorkS: Int = 1200): Drift? {
        val start = warmupS
        val len = x.size - start
        if (start < 0 || len < minWorkS) return null
        val mid = start + len / 2
        val a = meanOfValid(x, start, mid) ?: return null
        val b = meanOfValid(x, mid, x.size) ?: return null
        if (a <= 0.0) return null
        return Drift(a, b, (b - a) / a * 100.0)
    }

    private fun meanOfValid(x: IntArray, from: Int, to: Int): Double? {
        var sum = 0L
        var n = 0
        for (i in from until to) {
            if (x[i] > 0) {
                sum += x[i]
                n++
            }
        }
        val span = to - from
        if (span <= 0 || n < span * 0.8) return null
        return sum.toDouble() / n
    }

    // ── Peaks and valleys ─────────────────────────────────────────────────────────────────────────

    data class Turn(val index: Int, val bpm: Double, val isPeak: Boolean)

    /**
     * Turning points of a smoothed series: a peak is confirmed once the signal has fallen
     * [prominence] bpm below it, a valley once it has risen [prominence] above it. Small wiggles
     * therefore never count as efforts. Empty samples are skipped.
     */
    fun turns(s: DoubleArray, prominence: Double = 10.0): List<Turn> {
        val out = ArrayList<Turn>()
        var dir = 0 // 0 = undecided, 1 = rising (tracking a max), -1 = falling (tracking a min)
        var ext = 0.0
        var extIdx = -1
        var maxV = -Double.MAX_VALUE
        var maxIdx = -1
        var minV = Double.MAX_VALUE
        var minIdx = -1
        for (i in s.indices) {
            val v = s[i]
            if (v <= 0.0) continue
            if (dir == 0) {
                if (v > maxV) {
                    maxV = v
                    maxIdx = i
                }
                if (v < minV) {
                    minV = v
                    minIdx = i
                }
                if (v <= maxV - prominence) {
                    out.add(Turn(maxIdx, maxV, true))
                    dir = -1
                    ext = v
                    extIdx = i
                } else if (v >= minV + prominence) {
                    out.add(Turn(minIdx, minV, false))
                    dir = 1
                    ext = v
                    extIdx = i
                }
            } else if (dir == 1) {
                if (v > ext) {
                    ext = v
                    extIdx = i
                } else if (v <= ext - prominence) {
                    out.add(Turn(extIdx, ext, true))
                    dir = -1
                    ext = v
                    extIdx = i
                }
            } else {
                if (v < ext) {
                    ext = v
                    extIdx = i
                } else if (v >= ext + prominence) {
                    out.add(Turn(extIdx, ext, false))
                    dir = 1
                    ext = v
                    extIdx = i
                }
            }
        }
        return out
    }

    // ── Intra-session recovery ────────────────────────────────────────────────────────────────────

    data class Recovery(val peakIndex: Int, val peakBpm: Double, val drop30: Double?, val drop60: Double?)

    data class RecoverySummary(
        val recoveries: List<Recovery>,
        /** Mean 60 s drop across the session (bpm), or null with none measured. */
        val meanDrop60: Double?,
        /** Mean 30 s drop across the session (bpm). */
        val meanDrop30: Double?,
        /** Late-session mean drop minus early-session mean drop (bpm). Negative = recovery got worse
         *  as the session went on. Uses the 60 s drop when enough exist, else the 30 s drop. Needs at
         *  least six recoveries. */
        val fade: Double?,
    )

    /**
     * How far heart rate falls after each hard effort inside a session. Only peaks at or above
     * [minPeakBpm] count (an easy bump is not an effort). The 60 s figure is reported only when the
     * heart was still coming down through that window, i.e. the next effort had not started.
     */
    fun recoveries(s: DoubleArray, turns: List<Turn>, minPeakBpm: Double): RecoverySummary {
        val list = ArrayList<Recovery>()
        for (k in turns.indices) {
            val t = turns[k]
            if (!t.isPeak || t.bpm < minPeakBpm) continue
            val nextValley = turns.drop(k + 1).firstOrNull { !it.isPeak }?.index ?: (s.size - 1)
            val d30 = dropAt(s, t.index, 30, nextValley, t.bpm)
            val d60 = dropAt(s, t.index, 60, nextValley, t.bpm)
            if (d30 != null || d60 != null) list.add(Recovery(t.index, t.bpm, d30, d60))
        }
        val d60s = list.mapNotNull { it.drop60 }
        val d30s = list.mapNotNull { it.drop30 }
        val fadeSource = if (d60s.size >= 6) d60s else d30s
        val fade = if (fadeSource.size >= 6) {
            val third = fadeSource.size / 3
            fadeSource.takeLast(third).average() - fadeSource.take(third).average()
        } else {
            null
        }
        return RecoverySummary(
            recoveries = list,
            meanDrop60 = if (d60s.isEmpty()) null else d60s.average(),
            meanDrop30 = if (d30s.isEmpty()) null else d30s.average(),
            fade = fade,
        )
    }

    private fun dropAt(s: DoubleArray, peak: Int, after: Int, nextValley: Int, peakBpm: Double): Double? {
        val i = peak + after
        // Allow a small tolerance: the valley may land a few seconds before the mark.
        if (i >= s.size || i > nextValley + 5) return null
        val v = s[i]
        if (v <= 0.0) return null
        return peakBpm - v
    }

    // ── Heart-rate kinetics ───────────────────────────────────────────────────────────────────────

    data class ExpFit(val tauS: Double, val amplitude: Double, val asymptote: Double, val r2: Double)

    /**
     * Fit y(t) = C + A * exp(-t / tau) to a one-per-second segment (t = 0 at the first sample). Works
     * for a fall (A > 0) and a rise (A < 0). tau is searched from 5 to 240 s; for each candidate the
     * best A and C follow from ordinary least squares. Returns null when the segment is too short,
     * the fit is poor (R² < 0.85) or tau sits on a search boundary (meaning the segment did not
     * contain enough of the curve to identify it).
     */
    fun fitExp(y: DoubleArray): ExpFit? {
        val n = y.size
        if (n < 45) return null
        val meanY = y.average()
        var sst = 0.0
        for (v in y) sst += (v - meanY) * (v - meanY)
        if (sst <= 0.0) return null
        var best: ExpFit? = null
        var bestSse = Double.MAX_VALUE
        var tau = 5
        while (tau <= 240) {
            var sumE = 0.0
            val e = DoubleArray(n)
            for (t in 0 until n) {
                e[t] = exp(-t.toDouble() / tau)
                sumE += e[t]
            }
            val meanE = sumE / n
            var cov = 0.0
            var varE = 0.0
            for (t in 0 until n) {
                cov += (e[t] - meanE) * (y[t] - meanY)
                varE += (e[t] - meanE) * (e[t] - meanE)
            }
            if (varE > 0.0) {
                val a = cov / varE
                val c = meanY - a * meanE
                var sse = 0.0
                for (t in 0 until n) {
                    val r = y[t] - (c + a * e[t])
                    sse += r * r
                }
                if (sse < bestSse) {
                    bestSse = sse
                    best = ExpFit(tau.toDouble(), a, c, 1.0 - sse / sst)
                }
            }
            tau++
        }
        val fit = best ?: return null
        if (fit.r2 < 0.85 || fit.tauS <= 5.0 || fit.tauS >= 240.0) return null
        return fit
    }

    data class Kinetics(val tauOnS: Double?, val tauOffS: Double?, val onFits: Int, val offFits: Int)

    /**
     * Median rise and fall time constants across a session's efforts. A rise is fitted from a valley
     * to the following peak (at least 45 s and 20 bpm); a fall from a peak to the following valley,
     * capped at 180 s (at least 60 s and 15 bpm). Segments with any missing second are skipped.
     */
    fun kinetics(s: DoubleArray, turns: List<Turn>): Kinetics {
        val on = ArrayList<Double>()
        val off = ArrayList<Double>()
        for (k in 0 until turns.size - 1) {
            val a = turns[k]
            val b = turns[k + 1]
            if (a.isPeak == b.isPeak) continue
            if (!a.isPeak) {
                // valley → peak: the rise
                if (b.index - a.index >= 45 && b.bpm - a.bpm >= 20.0) {
                    val seg = segment(s, a.index, minOf(b.index, a.index + 240)) ?: continue
                    val fit = fitExp(seg) ?: continue
                    if (fit.amplitude < 0.0) on.add(fit.tauS)
                }
            } else {
                // peak → valley: the fall
                if (b.index - a.index >= 60 && a.bpm - b.bpm >= 15.0) {
                    val seg = segment(s, a.index, minOf(b.index, a.index + 180)) ?: continue
                    val fit = fitExp(seg) ?: continue
                    if (fit.amplitude > 0.0) off.add(fit.tauS)
                }
            }
        }
        return Kinetics(median(on), median(off), on.size, off.size)
    }

    private fun segment(s: DoubleArray, from: Int, to: Int): DoubleArray? {
        if (from < 0 || to >= s.size || to <= from) return null
        val out = DoubleArray(to - from + 1)
        for (i in out.indices) {
            val v = s[from + i]
            if (v <= 0.0) return null
            out[i] = v
        }
        return out
    }

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val v = values.sorted()
        val mid = v.size / 2
        return if (v.size % 2 == 1) v[mid] else (v[mid - 1] + v[mid]) / 2.0
    }

    // ── Critical speed ────────────────────────────────────────────────────────────────────────────

    data class Effort(val durationS: Double, val distanceM: Double)

    data class CriticalSpeed(
        /** The speed sustainable "indefinitely" in the model, metres per second. */
        val speedMps: Double,
        /** The finite reserve above it, metres. */
        val dPrimeM: Double,
        /** How many duration bands contributed a best effort (2-4). More is firmer. */
        val bands: Int,
    ) {
        val paceSecPerKm: Double get() = 1000.0 / speedMps

        /** Model time for a distance, or null when it falls outside the 2-40 min range fitted. */
        fun timeForS(distanceM: Double): Double? {
            val t = (distanceM - dPrimeM) / speedMps
            return if (t in 120.0..2400.0) t else null
        }
    }

    private val bandEdges = doubleArrayOf(120.0, 360.0, 720.0, 1200.0, 2400.0)

    /**
     * Fit d = CS * t + D' to the FASTEST run in each of four duration bands (2-6, 6-12, 12-20 and
     * 20-40 minutes). Using only the best in each band matters: the model describes maximal efforts,
     * and easy runs would drag it down. If the runs were not hard efforts the result is a lower
     * bound, which the screen says. Null with fewer than two bands or an implausible fit.
     */
    fun criticalSpeed(runs: List<Effort>): CriticalSpeed? {
        val best = arrayOfNulls<Effort>(bandEdges.size - 1)
        for (r in runs) {
            if (r.durationS <= 0.0 || r.distanceM < 300.0) continue
            val speed = r.distanceM / r.durationS
            if (speed < 1.5 || speed > 7.5) continue
            for (b in 0 until bandEdges.size - 1) {
                val last = b == bandEdges.size - 2
                val inBand = r.durationS >= bandEdges[b] &&
                    (r.durationS < bandEdges[b + 1] || (last && r.durationS <= bandEdges[b + 1]))
                if (!inBand) continue
                val cur = best[b]
                if (cur == null || speed > cur.distanceM / cur.durationS) best[b] = r
            }
        }
        val pts = best.filterNotNull()
        if (pts.size < 2) return null
        val meanT = pts.map { it.durationS }.average()
        val meanD = pts.map { it.distanceM }.average()
        var cov = 0.0
        var varT = 0.0
        for (p in pts) {
            cov += (p.durationS - meanT) * (p.distanceM - meanD)
            varT += (p.durationS - meanT) * (p.durationS - meanT)
        }
        if (varT <= 0.0) return null
        val cs = cov / varT
        val dPrime = meanD - cs * meanT
        if (cs < 1.5 || cs > 7.0 || dPrime < 0.0 || dPrime > 800.0) return null
        return CriticalSpeed(cs, dPrime, pts.size)
    }

    /** Heartbeats spent per kilometre: average HR × minutes ÷ km. Lower over time = fitter. */
    fun beatsPerKm(avgHr: Double, durationS: Double, distanceM: Double): Double? {
        if (avgHr <= 0.0 || durationS <= 0.0 || distanceM < 500.0) return null
        return avgHr * (durationS / 60.0) / (distanceM / 1000.0)
    }

    // ── Is it really changing? ────────────────────────────────────────────────────────────────────

    enum class Direction { UP, DOWN, FLAT }

    data class Trend(
        val direction: Direction,
        /** Theil-Sen slope: the typical change per session, in the metric's own units. */
        val slopePerStep: Double,
        /** Mann-Kendall z. |z| ≥ 1.96 is a real trend at the usual 95% level. */
        val z: Double,
        val n: Int,
    )

    /**
     * Mann-Kendall trend test with a Theil-Sen slope over values in time order (oldest first). Both
     * are rank-based, so one odd session cannot fake or hide a trend. Needs at least 8 values.
     */
    fun trend(values: List<Double>): Trend? {
        val n = values.size
        if (n < 8) return null
        var s = 0.0
        val slopes = ArrayList<Double>()
        for (i in 0 until n - 1) {
            for (j in i + 1 until n) {
                s += sign(values[j] - values[i])
                slopes.add((values[j] - values[i]) / (j - i))
            }
        }
        val variance = n * (n - 1) * (2.0 * n + 5.0) / 18.0
        val z = when {
            s > 0 -> (s - 1.0) / sqrt(variance)
            s < 0 -> (s + 1.0) / sqrt(variance)
            else -> 0.0
        }
        val dir = when {
            z >= 1.96 -> Direction.UP
            z <= -1.96 -> Direction.DOWN
            else -> Direction.FLAT
        }
        return Trend(dir, median(slopes) ?: 0.0, z, n)
    }

    // ── One session, all measures ─────────────────────────────────────────────────────────────────

    data class SessionReport(
        val startTs: Long,
        val endTs: Long,
        val sport: String,
        val avgHr: Double?,
        val distanceM: Double?,
        val drift: Drift?,
        val recovery: RecoverySummary,
        val kinetics: Kinetics,
        val beatsPerKm: Double?,
    ) {
        val durationS: Double get() = (endTs - startTs).toDouble()
    }

    /**
     * Run every per-session measure on one workout. [ts]/[bpm] should cover the workout plus up to
     * five minutes after it, so the final recovery is visible. [restingHr] and [maxHr] set the bar
     * for what counts as a hard peak (60% of heart-rate reserve).
     */
    fun analyze(
        ts: List<Long>,
        bpm: List<Int>,
        startTs: Long,
        endTs: Long,
        sport: String,
        distanceM: Double?,
        restingHr: Double,
        maxHr: Double,
    ): SessionReport {
        val work = dense(ts, bpm, startTs, endTs)
        val withTail = dense(ts, bpm, startTs, endTs + 300)
        val smoothed = smooth(withTail)
        val tp = turns(smoothed)
        val minPeak = restingHr + 0.6 * (maxHr - restingHr)
        var sum = 0L
        var n = 0
        for (v in work) {
            if (v > 0) {
                sum += v
                n++
            }
        }
        val avg = if (n > 0) sum.toDouble() / n else null
        val dur = (endTs - startTs).toDouble()
        return SessionReport(
            startTs = startTs,
            endTs = endTs,
            sport = sport,
            avgHr = avg,
            distanceM = distanceM,
            drift = drift(work),
            recovery = recoveries(smoothed, tp, minPeak),
            kinetics = kinetics(smoothed, tp),
            beatsPerKm = if (avg != null && distanceM != null) beatsPerKm(avg, dur, distanceM) else null,
        )
    }
}
