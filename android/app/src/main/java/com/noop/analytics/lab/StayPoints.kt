package com.noop.analytics.lab

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a trail of coarse phone locations into "places I was at".
 *
 * A stay is a run of fixes that keep within [RADIUS_M] of their own centre for at least [MIN_STAY_S].
 * Driving never qualifies: the position keeps moving. A traffic jam can, so a stay only counts when
 * one of these is true:
 *
 *  - the phone counted at least [MIN_STEPS] steps from just before arriving to the end of the stay
 *    (you got out and walked; nobody walks in a jam), or
 *  - it lasted [LONG_STAY_S] or more (longer than a jam holds a car inside a few hundred metres), or
 *  - the phone has no step counter data at all and it lasted [NO_STEPS_MIN_STAY_S] or more.
 *
 * So a 20-minute crawl with no steps is dropped, and so is 20 minutes parked without leaving the car.
 */
object StayPoints {
    const val RADIUS_M: Double = 400.0
    const val MIN_STAY_S: Long = 600L
    const val LONG_STAY_S: Long = 2_700L
    const val MIN_STEPS: Long = 40L
    const val NO_STEPS_MIN_STAY_S: Long = 1_500L
    /** Fixes vaguer than this are ignored; a cell-tower guess can sit kilometres off. */
    const val MAX_ACCURACY_M: Double = 1_500.0
    /** Two stays this close in time and inside one radius are one stay split by a stray fix. */
    const val MERGE_GAP_S: Long = 900L
    /** Stays whose centres are this close are the same place across days. */
    const val PLACE_RADIUS_M: Double = 500.0
    /** A fix this soon before a stay is the "just before arriving" step reading. */
    private const val ARRIVAL_LOOKBACK_S: Long = 600L

    data class Fix(val ts: Long, val lat: Double, val lon: Double, val accuracyM: Double, val steps: Long?)

    data class Stay(val startTs: Long, val endTs: Long, val lat: Double, val lon: Double, val steps: Long?) {
        val durationS: Long get() = endTs - startTs
    }

    data class Place(val id: Int, val lat: Double, val lon: Double, val stays: List<Stay>) {
        val totalS: Long get() = stays.sumOf { it.durationS }
    }

    /** Great-circle distance in metres. */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2.0 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Whether a stay of this length and step count is a place rather than a stop on the road. */
    fun counts(durationS: Long, steps: Long?): Boolean = when {
        durationS < MIN_STAY_S -> false
        durationS >= LONG_STAY_S -> true
        steps != null -> steps >= MIN_STEPS
        else -> durationS >= NO_STEPS_MIN_STAY_S
    }

    fun stays(fixes: List<Fix>): List<Stay> {
        val f = fixes.filter { it.accuracyM <= MAX_ACCURACY_M }.sortedBy { it.ts }
        // 1) Every run that holds within the radius for the minimum time.
        val raw = ArrayList<Stay>()
        var i = 0
        while (i < f.size) {
            var sumLat = f[i].lat
            var sumLon = f[i].lon
            var n = 1
            var j = i
            while (j + 1 < f.size) {
                val next = f[j + 1]
                if (distanceM(sumLat / n, sumLon / n, next.lat, next.lon) > RADIUS_M) break
                j++
                sumLat += next.lat
                sumLon += next.lon
                n++
            }
            if (f[j].ts - f[i].ts >= MIN_STAY_S) {
                val before =
                    if (i > 0 && f[i].ts - f[i - 1].ts <= ARRIVAL_LOOKBACK_S) f[i - 1].steps else f[i].steps
                val after = f[j].steps
                // The phone's counter restarts from zero on reboot; a drop means "unknown", not negative.
                val steps = if (before != null && after != null && after >= before) after - before else null
                raw.add(Stay(f[i].ts, f[j].ts, sumLat / n, sumLon / n, steps))
                i = j + 1
            } else {
                i++
            }
        }
        // 2) Rejoin a stay that one stray fix split in two.
        val merged = ArrayList<Stay>()
        for (s in raw) {
            val last = merged.lastOrNull()
            if (last != null && s.startTs - last.endTs <= MERGE_GAP_S &&
                distanceM(last.lat, last.lon, s.lat, s.lon) <= RADIUS_M
            ) {
                val wa = last.durationS.toDouble().coerceAtLeast(1.0)
                val wb = s.durationS.toDouble().coerceAtLeast(1.0)
                merged[merged.size - 1] = Stay(
                    startTs = last.startTs,
                    endTs = s.endTs,
                    lat = (last.lat * wa + s.lat * wb) / (wa + wb),
                    lon = (last.lon * wa + s.lon * wb) / (wa + wb),
                    steps = if (last.steps != null && s.steps != null) last.steps + s.steps else null,
                )
            } else {
                merged.add(s)
            }
        }
        // 3) Keep places, drop stops on the road.
        return merged.filter { counts(it.durationS, it.steps) }
    }

    /** Group stays into places, longest total time first. */
    fun places(stays: List<Stay>): List<Place> {
        class Acc(var lat: Double, var lon: Double, var weight: Double, val stays: ArrayList<Stay>)
        val accs = ArrayList<Acc>()
        for (s in stays.sortedBy { it.startTs }) {
            val w = s.durationS.toDouble().coerceAtLeast(1.0)
            val near = accs
                .map { it to distanceM(it.lat, it.lon, s.lat, s.lon) }
                .filter { it.second <= PLACE_RADIUS_M }
                .minByOrNull { it.second }?.first
            if (near == null) {
                accs.add(Acc(s.lat, s.lon, w, arrayListOf(s)))
            } else {
                near.lat = (near.lat * near.weight + s.lat * w) / (near.weight + w)
                near.lon = (near.lon * near.weight + s.lon * w) / (near.weight + w)
                near.weight += w
                near.stays.add(s)
            }
        }
        return accs
            .mapIndexed { index, a -> Place(index, a.lat, a.lon, a.stays.toList()) }
            .sortedByDescending { it.totalS }
    }
}
