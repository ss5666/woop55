package com.noop.illness

import android.content.Context
import com.noop.analytics.lab.IllnessPattern
import com.noop.data.DailyMetric
import java.time.LocalDate

/** Everything the Today card, the Illness screen and the daily check need, built from one reading. */
data class IllnessState(
    val today: Long,
    val days: List<IllnessPattern.Day>,
    val episodes: List<IllnessStore.Stored>,
    val analyses: List<Pair<IllnessStore.Stored, IllnessPattern.Analysis>>,
    val summary: IllnessPattern.Summary,
    /** The illness still open, if any. */
    val open: IllnessStore.Stored?,
    /** While unwell: the last two mornings are back inside usual. */
    val backToNormal: Boolean,
    /** Today against the run-ups of logged illnesses; null when it cannot be judged. */
    val match: IllnessPattern.Match?,
    /** "I feel fine" was answered today or yesterday. */
    val dismissed: Boolean,
    val signsShown: Int,
    val signsRight: Int,
) {
    /** Whether the personal early sign should be on screen now. */
    val showPersonalSign: Boolean get() = open == null && !dismissed && match?.isEarlySign == true

    companion object {
        fun toDay(d: DailyMetric): IllnessPattern.Day? {
            val day = try { LocalDate.parse(d.day).toEpochDay() } catch (_: Throwable) { return null }
            return IllnessPattern.Day(
                day = day,
                restingHr = d.restingHr?.toDouble(),
                hrv = d.avgHrv,
                breathing = d.respRateBpm,
                skinTemp = d.skinTempDevC,
                sleepMin = d.totalSleepMin,
                strain = d.strain,
            )
        }

        /**
         * @param history every stored day, oldest first.
         * @param todayKey the day the Today screen is showing (yyyy-MM-dd), or null for the calendar day.
         */
        fun build(context: Context, history: List<DailyMetric>, todayKey: String?): IllnessState {
            val store = IllnessStore.get(context)
            val days = history.mapNotNull { toDay(it) }
            val today = todayKey?.let { try { LocalDate.parse(it).toEpochDay() } catch (_: Throwable) { null } }
                ?: LocalDate.now().toEpochDay()
            val stored = store.episodes()
            val episodes = stored.map { it.episode }
            val analyses = stored.map { it to IllnessPattern.analyse(days, it.episode, episodes) }
            val open = stored.lastOrNull { it.end == null }
            val signs = store.signs()
            return IllnessState(
                today = today,
                days = days,
                episodes = stored,
                analyses = analyses,
                summary = IllnessPattern.summary(analyses.map { it.second }),
                open = open,
                backToNormal = open != null && IllnessPattern.backToNormal(days, today, episodes, open.episode),
                match = IllnessPattern.matchToday(days, today, episodes, analyses.map { it.second }),
                dismissed = signs.any { it.response == "fine" && it.day >= today - 1 },
                signsShown = signs.size,
                // A sign was right when an illness began on that day or within the three after it.
                signsRight = signs.count { s -> stored.any { it.start in s.day..(s.day + 3) } },
            )
        }
    }
}
