package com.noop.analytics.lab

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Learns what a person's nightly vitals did before the illnesses they logged, and checks whether the
 * last two mornings look like one of those run-ups.
 *
 * Everything is measured against the person's own "usual": the mean and spread of each signal over
 * the four weeks before the lead-up, with sick days left out. Deviations are expressed in spreads (z)
 * and ORIENTED so that positive always means "more illness-like": resting heart rate, breathing rate
 * and skin temperature up, heart-rate variability down.
 *
 * Days are epoch days (LocalDate.toEpochDay). A row for day D carries the night that ended on the
 * morning of D, so "the day you felt sick" (lag 0) already includes the night before it.
 *
 * WELLNESS ONLY. This compares a person with their own history. It does not diagnose anything, it
 * will raise false alarms (a hard session, alcohol or travel move the same signals), and with one or
 * two logged illnesses a "match" is a resemblance, not a statistic.
 */
object IllnessPattern {
    /** Nights before the day you felt sick that are examined for a run-up. */
    const val LOOKBACK_DAYS: Int = 7
    /** "Usual" is taken from day -35 to day -8 relative to onset (or to today). */
    const val BASE_FAR: Int = 35
    const val BASE_NEAR: Int = 8
    /** Fewest healthy nights a signal needs before it has a "usual". */
    const val MIN_BASE_DAYS: Int = 7
    /** Days after an illness ends that still do not count as healthy. */
    const val TAIL_DAYS: Int = 3
    /** A signal is "off" at this many spreads; a day is off with one signal here or two at [Z_SOFT]. */
    const val Z_ON: Double = 1.5
    const val Z_SOFT: Double = 1.0
    /** A relapse this soon after recovery is the same illness. */
    const val MERGE_GAP_DAYS: Int = 3

    enum class Signal(val up: Boolean, val floor: Double) {
        /** bpm. */
        RESTING_HR(true, 2.0),
        /** ms. Lower is the illness-ward direction. */
        HRV(false, 5.0),
        /** breaths/min. A wide floor: the on-device estimate is noisy night to night. */
        BREATHING(true, 0.8),
        /** °C deviation as stored. */
        SKIN_TEMP(true, 0.2),
    }

    data class Day(
        val day: Long,
        val restingHr: Double? = null,
        val hrv: Double? = null,
        val breathing: Double? = null,
        val skinTemp: Double? = null,
        val sleepMin: Double? = null,
        val strain: Double? = null,
    ) {
        fun value(s: Signal): Double? = when (s) {
            Signal.RESTING_HR -> restingHr
            Signal.HRV -> hrv
            // Sleeping breathing rates outside this range are estimator outliers, not physiology.
            Signal.BREATHING -> breathing?.takeIf { it in 8.0..25.0 }
            Signal.SKIN_TEMP -> skinTemp
        }
    }

    /** [end] is the last sick day, or null while the illness is still open. */
    data class Episode(val start: Long, val end: Long? = null)

    data class Usual(val mean: Double, val sd: Double)

    /** One signal on one day: the raw difference from usual and the same thing in spreads, oriented. */
    data class Reading(val delta: Double, val z: Double)

    /** One day relative to onset. */
    data class LagDay(val lag: Int, val readings: Map<Signal, Reading>, val sleepDeltaMin: Double?) {
        val off: Boolean
            get() = readings.values.any { it.z >= Z_ON } || readings.values.count { it.z >= Z_SOFT } >= 2
    }

    data class Analysis(
        val episode: Episode,
        val usual: Map<Signal, Usual>,
        /** Lags -LOOKBACK_DAYS .. +after that have a row. */
        val days: List<LagDay>,
        /** Days of warning before the day you felt sick; 0 = only on the day; null = no early sign. */
        val leadDays: Int?,
        val firstMover: Signal?,
        /** Mean oriented z over the two nights before onset, per signal. */
        val preVector: Map<Signal, Double>,
    ) {
        /** Whether there is a run-up to compare a future morning against. */
        val hasSignature: Boolean get() = preVector.values.any { it >= Z_SOFT }
    }

    data class Match(
        /** Episodes whose run-up today resembles, most alike first. */
        val matched: List<Analysis>,
        /** Episodes that have a run-up to compare against. */
        val comparable: Int,
        /** Today's readings (mean of the last two mornings), for the signals that are off. */
        val readings: Map<Signal, Reading>,
        /** Yesterday's strain was unusually high, which moves the same signals. */
        val hardDayBefore: Boolean,
    ) {
        val isEarlySign: Boolean get() = matched.isNotEmpty() && matched.size * 2 >= comparable
    }

    data class Summary(val leadDays: Int?, val firstMover: Signal?, val lastsDays: Int?, val analysed: Int)

    // ── Episodes ──

    /** Whether [day] is inside an illness or its tail. An open illness covers every day from its start. */
    fun isSickDay(day: Long, episodes: List<Episode>, lead: Int = 0): Boolean =
        episodes.any { e -> day >= e.start - lead && (e.end == null || day <= e.end + TAIL_DAYS) }

    /**
     * Add [new] to [existing], joining it to an illness that ended within [MERGE_GAP_DAYS] before it
     * started (or that it overlaps). Returns the list sorted by start.
     */
    fun merge(existing: List<Episode>, new: Episode): List<Episode> {
        val newEnd = new.end ?: Long.MAX_VALUE
        val touching = existing.filter { e ->
            val eEnd = e.end ?: Long.MAX_VALUE
            new.start <= saturatingAdd(eEnd, MERGE_GAP_DAYS) && e.start <= saturatingAdd(newEnd, MERGE_GAP_DAYS)
        }
        if (touching.isEmpty()) return (existing + new).sortedBy { it.start }
        val all = touching + new
        val joined = Episode(
            start = all.minOf { it.start },
            end = if (all.any { it.end == null }) null else all.maxOf { it.end ?: Long.MIN_VALUE },
        )
        return (existing - touching.toSet() + joined).sortedBy { it.start }
    }

    private fun saturatingAdd(a: Long, b: Int): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    // ── Usual ──

    private fun usualFrom(values: List<Double>, floor: Double): Usual? {
        if (values.size < MIN_BASE_DAYS) return null
        val mean = values.average()
        val sd = sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
        return Usual(mean, max(sd, floor))
    }

    /**
     * Each signal's usual for a reference day [anchor]: healthy nights in anchor-35 .. anchor-8. When
     * that window is too thin and [fallbackFrom] is given (the first healthy day after an illness), the
     * four weeks from there are added, so an illness logged in the first weeks of wearing the strap
     * still gets a usual once enough healthy nights exist.
     */
    fun usual(days: List<Day>, anchor: Long, episodes: List<Episode>, fallbackFrom: Long? = null): Map<Signal, Usual> {
        val healthy = days.filter { !isSickDay(it.day, episodes, lead = LOOKBACK_DAYS) }
        val before = healthy.filter { it.day in (anchor - BASE_FAR)..(anchor - BASE_NEAR) }
        val after = if (fallbackFrom == null) emptyList()
        else healthy.filter { it.day in fallbackFrom..(fallbackFrom + (BASE_FAR - BASE_NEAR)) }
        val out = LinkedHashMap<Signal, Usual>()
        for (s in Signal.values()) {
            val a = before.mapNotNull { it.value(s) }
            val u = usualFrom(a, s.floor) ?: usualFrom(a + after.mapNotNull { it.value(s) }, s.floor)
            if (u != null) out[s] = u
        }
        return out
    }

    private fun readings(day: Day, usual: Map<Signal, Usual>): Map<Signal, Reading> {
        val out = LinkedHashMap<Signal, Reading>()
        for ((s, u) in usual) {
            val v = day.value(s) ?: continue
            val delta = v - u.mean
            out[s] = Reading(delta, (if (s.up) delta else -delta) / u.sd)
        }
        return out
    }

    // ── One illness ──

    fun analyse(days: List<Day>, episode: Episode, episodes: List<Episode>, after: Int = 3): Analysis {
        val byDay = days.associateBy { it.day }
        val fallback = episode.end?.let { it + TAIL_DAYS + 1 }
        val usual = usual(days, episode.start, episodes, fallback)
        val sleepUsual = days
            .filter { !isSickDay(it.day, episodes, lead = LOOKBACK_DAYS) }
            .filter { it.day in (episode.start - BASE_FAR)..(episode.start - BASE_NEAR) }
            .mapNotNull { it.sleepMin }
            .takeIf { it.size >= MIN_BASE_DAYS }?.average()

        val lagDays = (-LOOKBACK_DAYS..after).mapNotNull { lag ->
            val d = byDay[episode.start + lag] ?: return@mapNotNull null
            val r = readings(d, usual)
            val sleep = if (sleepUsual != null && d.sleepMin != null) d.sleepMin - sleepUsual else null
            if (r.isEmpty() && sleep == null) null else LagDay(lag, r, sleep)
        }
        val byLag = lagDays.associateBy { it.lag }

        // The first sign is the start of the unbroken run of off-days that leads into the day you felt
        // sick. One missing night inside the run is bridged; a normal night ends it. A blip several
        // days earlier with normal nights after it is not a first sign.
        var first: Int? = null
        var lag = 0
        var gap = false
        while (lag >= -LOOKBACK_DAYS) {
            val d = byLag[lag]
            if (d == null || d.readings.isEmpty()) {
                if (gap) break
                gap = true
            } else if (d.off) {
                first = lag
                gap = false
            } else {
                // A normal onset morning alone does not rule out a run-up the night before.
                if (lag != 0) break
            }
            lag--
        }
        val mover = first?.let { f ->
            byLag[f]?.readings?.filter { it.value.z >= Z_SOFT }?.maxByOrNull { it.value.z }?.key
        }
        val pre = LinkedHashMap<Signal, Double>()
        for (s in Signal.values()) {
            val zs = listOf(-2, -1).mapNotNull { byLag[it]?.readings?.get(s)?.z }
            if (zs.isNotEmpty()) pre[s] = zs.average()
        }
        return Analysis(episode, usual, lagDays, first?.let { -it }, mover, pre)
    }

    // ── Today ──

    /**
     * Does [today] look like the run-up to a logged illness? Null when there is nothing to judge with:
     * no usual yet, no reading for today or yesterday, or the person is sick or just recovered.
     */
    fun matchToday(days: List<Day>, today: Long, episodes: List<Episode>, analyses: List<Analysis>): Match? {
        if (isSickDay(today, episodes)) return null
        val byDay = days.associateBy { it.day }
        val usual = usual(days, today, episodes)
        if (usual.isEmpty()) return null
        val recent = listOf(today, today - 1).mapNotNull { byDay[it] }.map { readings(it, usual) }.filter { it.isNotEmpty() }
        // Today's own night is required: yesterday alone is yesterday's news.
        if (byDay[today]?.let { readings(it, usual).isNotEmpty() } != true) return null
        val now = LinkedHashMap<Signal, Reading>()
        for (s in Signal.values()) {
            val rs = recent.mapNotNull { it[s] }
            if (rs.isNotEmpty()) now[s] = Reading(rs.map { it.delta }.average(), rs.map { it.z }.average())
        }
        val comparable = analyses.filter { it.hasSignature }
        val scored = comparable.mapNotNull { a ->
            val elevated = a.preVector.filter { it.value >= Z_SOFT }.keys
            val shared = elevated.filter { (now[it]?.z ?: 0.0) >= Z_SOFT }
            val alike = when {
                shared.size >= 2 -> true
                // A run-up that only ever showed in one signal can only be matched on that signal, so
                // ask for more of it.
                shared.size == 1 && elevated.size == 1 -> (now[shared[0]]?.z ?: 0.0) >= 2.0
                else -> false
            }
            if (alike) a to shared.sumOf { now[it]?.z ?: 0.0 } else null
        }
        // A hard day moves the same signals overnight.
        val strains = days.filter { it.day in (today - BASE_FAR)..(today - 2) }.mapNotNull { it.strain }
        val yesterdayStrain = byDay[today - 1]?.strain
        val hard = if (yesterdayStrain != null && strains.size >= MIN_BASE_DAYS) {
            val mean = strains.average()
            val sd = sqrt(strains.sumOf { (it - mean) * (it - mean) } / strains.size)
            yesterdayStrain >= mean + 1.5 * max(sd, 1.0)
        } else {
            false
        }
        return Match(
            matched = scored.sortedByDescending { it.second }.map { it.first },
            comparable = comparable.size,
            readings = now.filter { it.value.z >= Z_SOFT },
            hardDayBefore = hard,
        )
    }

    /** Whether the last two mornings are both back inside usual (every signal under [Z_SOFT]). */
    fun backToNormal(days: List<Day>, today: Long, episodes: List<Episode>, open: Episode): Boolean {
        val byDay = days.associateBy { it.day }
        // Usual from before this illness began.
        val usual = usual(days, open.start, episodes)
        if (usual.isEmpty()) return false
        return listOf(today, today - 1).all { d ->
            val r = byDay[d]?.let { readings(it, usual) }
            r != null && r.isNotEmpty() && r.values.all { it.z < Z_SOFT }
        }
    }

    // ── Across illnesses ──

    private fun median(values: List<Int>): Int? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        return s[(s.size - 1) / 2]
    }

    fun summary(analyses: List<Analysis>): Summary {
        val usable = analyses.filter { it.usual.isNotEmpty() }
        val movers = usable.mapNotNull { it.firstMover }
        return Summary(
            leadDays = median(usable.mapNotNull { it.leadDays }),
            firstMover = movers.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
            lastsDays = median(analyses.mapNotNull { a -> a.episode.end?.let { (it - a.episode.start + 1).toInt() } }),
            analysed = usable.size,
        )
    }

    /** Median oriented z per lag across illnesses, for the "before you get sick" lines. */
    fun typicalCourse(analyses: List<Analysis>, signal: Signal, after: Int = 3): List<Pair<Int, Double>> =
        (-LOOKBACK_DAYS..after).mapNotNull { lag ->
            val zs = analyses.mapNotNull { a -> a.days.firstOrNull { it.lag == lag }?.readings?.get(signal)?.z }.sorted()
            if (zs.isEmpty()) null else lag to zs[(zs.size - 1) / 2]
        }

    /** Median sleep difference (minutes) per lag across illnesses. */
    fun typicalSleep(analyses: List<Analysis>, after: Int = 3): List<Pair<Int, Double>> =
        (-LOOKBACK_DAYS..after).mapNotNull { lag ->
            val vs = analyses.mapNotNull { a -> a.days.firstOrNull { it.lag == lag }?.sleepDeltaMin }.sorted()
            if (vs.isEmpty()) null else lag to vs[(vs.size - 1) / 2]
        }
}
