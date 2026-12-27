package com.noop.analytics.lab

import kotlin.math.max
import kotlin.math.sqrt

/**
 * "Is today's reading inside this person's own usual range?" for the nightly vitals.
 *
 * The range is the mean of the preceding days plus or minus two standard deviations, never narrower
 * than a per-metric floor (a very steady fortnight would otherwise flag ordinary noise). It is a
 * comparison with the wearer's own recent history, not a clinical reference range.
 */
object HealthRange {
    /** Days of history a metric needs before it is checked at all. */
    const val MIN_DAYS = 7

    data class Check(val key: String, val value: Double, val low: Double, val high: Double) {
        val inRange: Boolean get() = value >= low && value <= high
    }

    data class Result(val checks: List<Check>) {
        val total: Int get() = checks.size
        val inRange: Int get() = checks.count { it.inRange }
    }

    /** Usual range from [history], or null with fewer than [MIN_DAYS] readings. */
    fun band(history: List<Double>, floor: Double): Pair<Double, Double>? {
        if (history.size < MIN_DAYS) return null
        val mean = history.average()
        val sd = sqrt(history.sumOf { (it - mean) * (it - mean) } / history.size)
        val half = max(2.0 * sd, floor)
        return (mean - half) to (mean + half)
    }

    /** One metric: null when today has no reading or the history is too short. */
    fun check(key: String, today: Double?, history: List<Double?>, floor: Double): Check? {
        val value = today ?: return null
        val (low, high) = band(history.filterNotNull(), floor) ?: return null
        return Check(key, value, low, high)
    }
}
