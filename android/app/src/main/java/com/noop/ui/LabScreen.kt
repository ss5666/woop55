package com.noop.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.noop.analytics.lab.LabMetrics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// MARK: - Lab — sport-science measures from per-second heart rate
//
// Everything here is computed by LabMetrics (pure, tested maths). This file only loads the sessions
// and draws them. Values are approximations from a wrist sensor and say so on the screen.

@Composable
internal fun LabScreen(viewModel: AppViewModel) {
    val state by produceState<List<LabMetrics.SessionReport>?>(initialValue = null) {
        value = try {
            viewModel.labReports()
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            emptyList()
        }
    }
    val reports = state

    ScreenScaffold(
        title = "Lab",
        subtitle = "Sport-science measures from your second-by-second heart rate.",
    ) {
        if (reports == null) {
            NoopCard { Text("Analysing your sessions…", style = NoopType.body, color = Palette.textSecondary) }
        } else if (reports.isEmpty()) {
            NoopCard {
                Text(
                    "No sessions to analyse yet. The Lab needs workouts of 10 minutes or more with " +
                        "heart rate recorded by the strap.",
                    style = NoopType.body,
                    color = Palette.textSecondary,
                )
            }
        } else {
            VerdictsCard(reports)
            CriticalSpeedCard(reports)
        }
        HyroxPlannerCard(reports ?: emptyList())
        reports?.forEach { SessionLabCard(it) }
        Text(
            "Estimates from an optical wrist sensor. Drift assumes a steady effort; critical speed " +
                "assumes your fastest runs were hard efforts. Not medical advice.",
            style = NoopType.footnote,
            color = Palette.textTertiary,
        )
    }
}

// ── Is it really changing? ────────────────────────────────────────────────────────────────────────

@Composable
private fun VerdictsCard(reports: List<LabMetrics.SessionReport>) {
    val oldestFirst = reports.sortedBy { it.startTs }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Overline("Is it really changing?")
            VerdictRow(
                "Heartbeats per km (runs)",
                oldestFirst.filter { isRun(it.sport) }.mapNotNull { it.beatsPerKm },
                lowerIsBetter = true,
                unit = "",
            )
            VerdictRow(
                "Recovery between efforts (60 s drop)",
                oldestFirst.mapNotNull { it.recovery.meanDrop60 },
                lowerIsBetter = false,
                unit = " bpm",
            )
            VerdictRow(
                "Settling speed after efforts",
                oldestFirst.mapNotNull { it.kinetics.tauOffS },
                lowerIsBetter = true,
                unit = " s",
            )
            VerdictRow(
                "Heart-rate drift in steady sessions",
                oldestFirst.mapNotNull { it.drift?.pct },
                lowerIsBetter = true,
                unit = "%",
            )
            Text(
                "A verdict needs 8 sessions. It uses a rank test, so one odd day cannot fake progress.",
                style = NoopType.footnote,
                color = Palette.textTertiary,
            )
        }
    }
}

@Composable
private fun VerdictRow(label: String, values: List<Double>, lowerIsBetter: Boolean, unit: String) {
    val trend = LabMetrics.trend(values)
    val latest = values.lastOrNull()
    val verdict = when {
        trend == null -> "${values.size} of 8 sessions"
        trend.direction == LabMetrics.Direction.FLAT -> "No real change"
        (trend.direction == LabMetrics.Direction.DOWN) == lowerIsBetter -> "Improving"
        else -> "Getting worse"
    }
    val tone = when (verdict) {
        "Improving" -> Palette.accent
        "Getting worse" -> Palette.textPrimary
        else -> Palette.textSecondary
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = NoopType.body, color = Palette.textPrimary)
            Text(
                if (latest == null) "No data yet" else "Latest ${one(latest)}$unit",
                style = NoopType.footnote,
                color = Palette.textTertiary,
            )
        }
        Text(verdict, style = NoopType.subhead, color = tone)
    }
}

// ── Critical speed ────────────────────────────────────────────────────────────────────────────────

private fun runEfforts(reports: List<LabMetrics.SessionReport>): List<LabMetrics.Effort> =
    reports.filter { isRun(it.sport) && (it.distanceM ?: 0.0) > 0.0 }
        .map { LabMetrics.Effort(it.durationS, it.distanceM ?: 0.0) }

@Composable
private fun CriticalSpeedCard(reports: List<LabMetrics.SessionReport>) {
    val cs = LabMetrics.criticalSpeed(runEfforts(reports))
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Overline("Critical speed")
            if (cs == null) {
                Text(
                    "Needs GPS runs in at least two length bands (2-6, 6-12, 12-20 or 20-40 minutes), " +
                        "run hard. Record a short hard run and a longer one to unlock this.",
                    style = NoopType.body,
                    color = Palette.textSecondary,
                )
            } else {
                Text(pace(cs.paceSecPerKm) + " /km", style = NoopType.title2, color = Palette.textPrimary)
                Text(
                    "The pace you can hold without digging into your reserve. " +
                        "Reserve above it: ${cs.dPrimeM.toInt()} m.",
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                val preds = listOf(1000.0 to "1 km", 3000.0 to "3 km", 5000.0 to "5 km")
                    .mapNotNull { (d, name) -> cs.timeForS(d)?.let { "$name ${clock(it.toInt())}" } }
                if (preds.isNotEmpty()) {
                    Text("Predicted: " + preds.joinToString(" · "), style = NoopType.subhead, color = Palette.textSecondary)
                }
                Text(
                    "Built from your best run in ${cs.bands} of 4 length bands. If those were not " +
                        "all-out, your true figure is faster.",
                    style = NoopType.footnote,
                    color = Palette.textTertiary,
                )
            }
        }
    }
}

// ── Hyrox planner ─────────────────────────────────────────────────────────────────────────────────

private val hyroxStations = listOf(
    "SkiErg", "Sled push", "Sled pull", "Burpee broad jumps",
    "Rowing", "Farmers carry", "Sandbag lunges", "Wall balls",
)

private object HyroxPlanPrefs {
    private const val FILE = "noop.lab.hyrox"
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 0 = not set by the user yet. */
    fun runPace(ctx: Context): Int = prefs(ctx).getInt("runPace", 0)
    fun setRunPace(ctx: Context, sec: Int) = prefs(ctx).edit().putInt("runPace", sec).apply()
    fun station(ctx: Context, i: Int): Int = prefs(ctx).getInt("station$i", 0)
    fun setStation(ctx: Context, i: Int, sec: Int) = prefs(ctx).edit().putInt("station$i", sec).apply()
    fun transitions(ctx: Context): Int = prefs(ctx).getInt("transitions", 0)
    fun setTransitions(ctx: Context, sec: Int) = prefs(ctx).edit().putInt("transitions", sec).apply()
}

/**
 * A race-time planner: eight 1 km runs + eight stations + transitions. The run pace is suggested from
 * critical speed (slowed by 10% for running on tired legs — an adjustable starting point, not a
 * measured value); station times are the wearer's own, entered from training.
 */
@Composable
private fun HyroxPlannerCard(reports: List<LabMetrics.SessionReport>) {
    val context = LocalContext.current
    val cs = remember(reports) { LabMetrics.criticalSpeed(runEfforts(reports)) }
    val suggestedPace = cs?.let { (it.paceSecPerKm * 1.10).toInt() }
    var runPace by remember { mutableStateOf(HyroxPlanPrefs.runPace(context)) }
    var stations by remember { mutableStateOf(List(hyroxStations.size) { HyroxPlanPrefs.station(context, it) }) }
    var transitions by remember { mutableStateOf(HyroxPlanPrefs.transitions(context)) }
    val pace = if (runPace > 0) runPace else (suggestedPace ?: 0)
    val complete = pace > 0 && stations.all { it > 0 }
    val total = 8 * pace + stations.sum() + transitions

    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Overline("Hyrox race planner")
            Text(
                if (complete) clock(total) else "Enter your times",
                style = NoopType.title2,
                color = Palette.textPrimary,
            )
            Text(
                if (complete) {
                    "Runs ${clock(8 * pace)} · stations ${clock(stations.sum())} · transitions ${clock(transitions)}"
                } else {
                    "Set a time for each station from your own training to get a finish time."
                },
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
            StepLine(
                label = "Run pace per km" + if (runPace == 0 && suggestedPace != null) " (suggested)" else "",
                seconds = pace,
                step = 5,
            ) {
                runPace = it
                HyroxPlanPrefs.setRunPace(context, it)
            }
            hyroxStations.forEachIndexed { i, name ->
                StepLine(label = name, seconds = stations[i], step = 10) { v ->
                    stations = stations.toMutableList().also { it[i] = v }
                    HyroxPlanPrefs.setStation(context, i, v)
                }
            }
            StepLine(label = "All transitions together", seconds = transitions, step = 15) {
                transitions = it
                HyroxPlanPrefs.setTransitions(context, it)
            }
            if (suggestedPace != null) {
                Text(
                    "Suggested run pace is your critical-speed pace slowed 10% for tired legs. " +
                        "That 10% is a starting assumption; adjust it to what your sessions show.",
                    style = NoopType.footnote,
                    color = Palette.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun StepLine(label: String, seconds: Int, step: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
        Text(
            "−",
            style = NoopType.title2,
            color = Palette.accent,
            modifier = Modifier.clickable { onChange((seconds - step).coerceAtLeast(0)) }.padding(horizontal = 12.dp),
        )
        Text(if (seconds > 0) clock(seconds) else "–", style = NoopType.bodyNumber, color = Palette.textPrimary)
        Text(
            "+",
            style = NoopType.title2,
            color = Palette.accent,
            modifier = Modifier.clickable { onChange(seconds + step) }.padding(horizontal = 12.dp),
        )
    }
}

// ── One session ───────────────────────────────────────────────────────────────────────────────────

@Composable
private fun SessionLabCard(r: LabMetrics.SessionReport) {
    val whenText = remember(r.startTs) {
        SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(r.startTs * 1000L))
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(r.sport.ifBlank { "Workout" }, style = NoopType.headline, color = Palette.textPrimary)
                Text(clock(r.durationS.toInt()), style = NoopType.bodyNumber, color = Palette.textSecondary)
            }
            Text(whenText, style = NoopType.caption, color = Palette.textTertiary)
            LabLine(
                "Heart-rate drift",
                r.drift?.let { "${signedOne(it.pct)}% (${it.firstHalfBpm.toInt()} → ${it.secondHalfBpm.toInt()} bpm)" },
                "needs 25+ steady minutes",
            )
            val rec = r.recovery
            LabLine(
                "Recovery between efforts",
                when {
                    rec.meanDrop60 != null -> "${one(rec.meanDrop60)} bpm in 60 s · ${rec.recoveries.size} efforts"
                    rec.meanDrop30 != null -> "${one(rec.meanDrop30)} bpm in 30 s · ${rec.recoveries.size} efforts"
                    else -> null
                },
                "no hard efforts with a rest found",
            )
            LabLine(
                "Recovery fade",
                rec.fade?.let {
                    "${signedOne(it)} bpm late vs early" + if (it <= -5.0) " — recovering worse as you tire" else ""
                },
                "needs 6+ efforts",
            )
            LabLine(
                "Ramp-up speed",
                r.kinetics.tauOnS?.let { "${it.toInt()} s (${r.kinetics.onFits} efforts)" },
                "no clean effort starts",
            )
            LabLine(
                "Settling speed",
                r.kinetics.tauOffS?.let { "${it.toInt()} s (${r.kinetics.offFits} rests)" },
                "needs rests of a minute or more",
            )
            if (r.beatsPerKm != null) {
                LabLine("Heartbeats per km", r.beatsPerKm.toInt().toString(), "")
            }
        }
    }
}

@Composable
private fun LabLine(label: String, value: String?, missing: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.weight(1f))
        Text(
            value ?: missing,
            style = NoopType.subhead,
            color = if (value != null) Palette.textPrimary else Palette.textTertiary,
        )
    }
}

private fun isRun(sport: String): Boolean = sport.contains("run", ignoreCase = true)

private fun one(v: Double): String = String.format(Locale.US, "%.1f", v)

private fun signedOne(v: Double): String = (if (v > 0) "+" else "") + one(v)

/** m:ss, or h:mm:ss past the hour. */
private fun clock(totalSec: Int): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

private fun pace(secPerKm: Double): String = clock(secPerKm.toInt())
