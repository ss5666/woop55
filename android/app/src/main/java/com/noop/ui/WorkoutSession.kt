package com.noop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noop.analytics.HrZoneSet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

// The in-workout screen and the summary shown when a workout ends.
//
// WORKING  the heart rate fills the screen and the backdrop glows in the current zone's colour.
// RESTING  a ring that fills as the heart comes down, with every effort so far listed beneath.
// SUMMARY  the session's numbers, a heart-rate line that can be scrubbed, zones and efforts.
//
// Rest is ALWAYS the wearer's call, made with the Rest / Go button. Heart rate falls for many
// reasons in the middle of an effort (a downhill, easing the pace, a loose strap), so nothing here
// changes mode from heart rate alone.

// ── Rest tracking (plain Kotlin, unit-tested) ────────────────────────────────────────────────────

/** One finished effort: how long it lasted, its peak heart rate, and how far the heart fell after. */
internal data class EffortMark(val durationS: Int, val peak: Int, val drop: Int?)

/**
 * Splits a workout into efforts and rests. The only thing that moves it between the two is
 * [toggle]; [onSample] records heart rate but never changes mode.
 */
internal class RestTracker(startMs: Long) {
    var resting: Boolean = false
        private set
    var restStartMs: Long = 0L
        private set
    var effortStartMs: Long = startMs
        private set

    /** Peak heart rate of the effort that just ended. Meaningful while [resting]. */
    var restPeak: Int = 0
        private set

    private var effortPeak = 0
    private var hrAt60: Int? = null
    private var readyBuzzed = false
    private val marks = ArrayList<EffortMark>()

    /** Efforts that are finished and measured. */
    val efforts: List<EffortMark> get() = marks

    /**
     * Feed one heart-rate reading. Returns true once per rest, at the moment heart rate first comes
     * down to [readyAt], which is the cue for the "ready" strap buzz. An effort that never climbed
     * well above [readyAt] gives no cue.
     */
    fun onSample(bpm: Int, nowMs: Long, readyAt: Int): Boolean {
        if (!resting) {
            if (bpm > effortPeak) effortPeak = bpm
            return false
        }
        if (hrAt60 == null && nowMs - restStartMs >= 60_000L) hrAt60 = bpm
        if (!readyBuzzed && restPeak - readyAt >= READY_MIN_GAP && bpm <= readyAt) {
            readyBuzzed = true
            return true
        }
        return false
    }

    /** The Rest / Go button. */
    fun toggle(bpm: Int?, nowMs: Long) {
        if (!resting) {
            restPeak = maxOf(effortPeak, bpm ?: 0)
            restStartMs = nowMs
            hrAt60 = null
            readyBuzzed = false
            resting = true
        } else {
            open(bpm)?.let { marks.add(it) }
            effortStartMs = nowMs
            effortPeak = 0
            resting = false
        }
    }

    /** The effort that just ended and is still being measured, while resting. */
    fun open(bpm: Int?): EffortMark? {
        if (!resting) return null
        val settled = hrAt60 ?: bpm
        return EffortMark(
            durationS = ((restStartMs - effortStartMs) / 1000L).toInt().coerceAtLeast(0),
            peak = restPeak,
            drop = if (settled != null && restPeak > 0) restPeak - settled else null,
        )
    }

    /** Every effort of the session, for the summary. Empty when Rest was never used. */
    fun finish(bpm: Int?, nowMs: Long): List<EffortMark> {
        if (resting) return marks + listOfNotNull(open(bpm))
        if (marks.isEmpty()) return emptyList()
        val durationS = ((nowMs - effortStartMs) / 1000L).toInt()
        return if (durationS >= 10 && effortPeak > 0) marks + EffortMark(durationS, effortPeak, null)
        else marks.toList()
    }

    companion object {
        const val READY_MIN_GAP = 10

        /** How much smaller the last measured drop is than the first, in bpm. Null with under two. */
        fun fade(efforts: List<EffortMark>): Int? {
            val drops = efforts.mapNotNull { it.drop }
            if (drops.size < 2) return null
            return drops.first() - drops.last()
        }
    }
}

/** Everything the summary needs, captured at the moment the workout ends. */
internal data class WorkoutRecap(
    val sport: String,
    val startMs: Long,
    val endMs: Long,
    val activeS: Long,
    val ts: List<Long>,
    val bpm: List<Int>,
    val avgHr: Int,
    val peakHr: Int,
    val liveStrain: Double,
    val gps: Boolean,
    val distanceM: Double,
    val paceSecPerKm: Double?,
    val efforts: List<EffortMark>,
    val endBpm: Int?,
)

/** Process-wide holder, so a fold / unfold (which rebuilds the screen) does not lose the session. */
internal object WorkoutSessions {
    private var trackerKey = Long.MIN_VALUE
    private var tracker: RestTracker? = null

    fun tracker(startMs: Long): RestTracker {
        val t = tracker
        if (t != null && trackerKey == startMs) return t
        return RestTracker(startMs).also { tracker = it; trackerKey = startMs }
    }

    /** The workout that just ended, while its summary is on screen. */
    var recap by mutableStateOf<WorkoutRecap?>(null)
}

internal object WorkoutMath {
    /** Seconds spent in each zone; index 0 is below zone 1. Samples arrive about once a second. */
    fun zoneSeconds(bpm: List<Int>, zoneSet: HrZoneSet): List<Int> {
        val out = IntArray(6)
        for (b in bpm) out[zoneSet.zoneNumber(b.toDouble()).coerceIn(0, 5)]++
        return out.toList()
    }

    /** Position 0..1 along a five-zone bar: the zone, plus how far through it the heart rate sits. */
    fun zoneFraction(bpm: Int?, zoneSet: HrZoneSet): Float? {
        val b = bpm?.toDouble() ?: return null
        val zone = zoneSet.zoneNumber(b)
        val z = zoneSet.zones.firstOrNull { it.number == zone } ?: return null
        val width = z.upper - z.lower
        if (width <= 0.0) return null
        val within = ((b - z.lower) / width).coerceIn(0.0, 1.0)
        return (((zone - 1) + within) / 5.0).toFloat()
    }

    /** "Recovered enough to go again": back under 65% of max heart rate. */
    fun readyAt(hrMax: Int): Int = (hrMax * 0.65).roundToInt()
}

// ── In-workout screen ────────────────────────────────────────────────────────────────────────────

/** What the in-workout screen draws, as plain values. */
internal data class WorkoutFrame(
    val sport: String,
    val paused: Boolean,
    val bpm: Int?,
    val zone: Int,
    val zoneFraction: Float?,
    val elapsedS: Long,
    val avgHr: Int,
    val peakHr: Int,
    val distance: String?,
    val pace: String?,
    val strainText: String,
    val strainFraction: Float,
    val recent: List<Double>,
    val hrMax: Int,
    val readyAt: Int,
    val resting: Boolean,
    val restPeak: Int,
    val restElapsedS: Long,
    val effortNumber: Int,
    val effortElapsedS: Long,
    /** While resting: every effort so far, the one being measured last. */
    val efforts: List<EffortMark>,
)

@Composable
internal fun WorkoutLiveBody(
    f: WorkoutFrame,
    onRest: () -> Unit,
    onPause: () -> Unit,
    onEnd: () -> Unit,
    onDiscard: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    val zoneColor = if (f.zone >= 1) Palette.hrZoneColor(f.zone) else Palette.textSecondary
    val glow by animateColorAsState(
        targetValue = if (f.resting) Palette.accent else zoneColor,
        animationSpec = tween(600),
        label = "workoutGlow",
    )
    WorkoutBackdrop(glow) { wide ->
        if (wide) {
            // Unfolded: the heart rate and the buttons on the left, everything else on the right.
            Row(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    WorkoutHeader(f, glow)
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center,
                    ) { WorkoutHero(f) }
                    WorkoutControls(f, onRest, onPause, onEnd, onDiscard)
                }
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    WorkoutDetails(f, zoneColor)
                    extra()
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 24.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    WorkoutHeader(f, glow)
                    WorkoutHero(f)
                    WorkoutDetails(f, zoneColor)
                    extra()
                }
                // Buttons stay put at the bottom, in reach of a thumb, whatever is scrolled above.
                WorkoutControls(f, onRest, onPause, onEnd, onDiscard)
            }
        }
    }
}

@Composable
private fun WorkoutBackdrop(glow: Color, content: @Composable (wide: Boolean) -> Unit) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.surfaceBase)
            .drawBehind {
                val center = Offset(size.width / 2f, size.height * 0.22f)
                val radius = maxOf(size.width, size.height) * 0.7f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glow.copy(alpha = 0.28f), Color.Transparent),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }
            .navigationBarsPadding(),
    ) {
        content(maxWidth >= 600.dp)
    }
}

@Composable
private fun WorkoutHeader(f: WorkoutFrame, glow: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            f.sport, style = NoopType.title2, color = Palette.textPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            when {
                f.paused -> "PAUSED"
                f.resting -> "RESTING"
                else -> "LIVE"
            },
            style = NoopType.overline,
            color = Palette.surfaceBase,
            modifier = Modifier
                .background(glow, RoundedCornerShape(50))
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun WorkoutHero(f: WorkoutFrame) {
    if (!f.resting) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    f.bpm?.toString() ?: "–",
                    style = NoopType.display(116f),
                    color = Palette.textPrimary,
                    maxLines = 1,
                )
                Text(
                    if (f.zone >= 1) "BPM · ZONE ${f.zone}" else "BPM",
                    style = NoopType.overline,
                    color = Palette.textSecondary,
                )
            }
            WorkoutZoneBar(zone = f.zone, fraction = f.zoneFraction)
        }
    } else {
        val b = f.bpm
        val span = (f.restPeak - f.readyAt).coerceAtLeast(1)
        val progress = if (b == null) 0f else ((f.restPeak - b).toFloat() / span).coerceIn(0f, 1f)
        val track = Palette.surfaceInset
        val fill = Palette.accent
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(modifier = Modifier.size(248.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 14.dp.toPx()
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val topLeft = Offset(stroke / 2f, stroke / 2f)
                    drawArc(
                        color = track, startAngle = 0f, sweepAngle = 360f, useCenter = false,
                        topLeft = topLeft, size = arcSize, style = Stroke(width = stroke),
                    )
                    if (progress > 0f) {
                        drawArc(
                            color = fill, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false,
                            topLeft = topLeft, size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(b?.toString() ?: "–", style = NoopType.display(76f), color = Palette.textPrimary, maxLines = 1)
                    Text("BPM", style = NoopType.overline, color = Palette.textSecondary)
                    if (b != null && f.restPeak > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "−${(f.restPeak - b).coerceAtLeast(0)} in ${elapsedClock(f.restElapsedS)}",
                            style = NoopType.number(20f, FontWeight.Bold),
                            color = fill,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkoutDetails(f: WorkoutFrame, zoneColor: Color) {
    if (!f.resting) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            WorkoutTile("TIME", elapsedClock(f.elapsedS), Modifier.weight(1f))
            if (f.distance != null && f.pace != null) {
                DistancePaceTiles(f.distance, f.pace)
            } else {
                WorkoutTile("AVG", if (f.avgHr > 0) "${f.avgHr}" else "–", Modifier.weight(1f))
                WorkoutTile("PEAK", if (f.peakHr > 0) "${f.peakHr}" else "–", Modifier.weight(1f))
            }
        }
        WorkoutPanel {
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth()) {
                Text("STRAIN", style = NoopType.overline, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                Text(f.strainText, style = NoopType.number(22f, FontWeight.Bold), color = Palette.textPrimary)
            }
            WorkoutMeter(fraction = f.strainFraction, color = Palette.effortColor)
        }
        if (f.recent.size >= 2) {
            WorkoutPanel {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("LAST 5 MIN", style = NoopType.overline, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                    Text(
                        "Effort ${f.effortNumber} · ${elapsedClock(f.effortElapsedS)}",
                        style = NoopType.caption,
                        color = Palette.textSecondary,
                    )
                }
                LineChart(
                    values = f.recent,
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                    color = zoneColor,
                    fill = false,
                )
            }
        }
    } else {
        val ready = f.bpm != null && f.bpm <= f.readyAt
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            WorkoutTile(if (ready) "READY" else "READY AT", "${f.readyAt}", Modifier.weight(1f))
            WorkoutTile("TOTAL", elapsedClock(f.elapsedS), Modifier.weight(1f))
        }
        if (f.efforts.isNotEmpty()) {
            WorkoutPanel {
                Text("EFFORTS", style = NoopType.overline, color = Palette.textSecondary)
                f.efforts.forEachIndexed { i, e -> EffortLine(i + 1, e, f.hrMax) }
            }
        }
    }
}

@Composable
private fun WorkoutControls(
    f: WorkoutFrame,
    onRest: () -> Unit,
    onPause: () -> Unit,
    onEnd: () -> Unit,
    onDiscard: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            WorkoutButton(
                label = if (f.resting) "Go" else "Rest",
                background = Palette.surfaceRaised, content = Palette.textPrimary,
                modifier = Modifier.weight(1f), onClick = onRest,
            )
            WorkoutButton(
                label = if (f.paused) "Resume" else "Pause",
                background = Palette.textPrimary, content = Palette.surfaceBase,
                modifier = Modifier.weight(1.4f), onClick = onPause,
            )
            WorkoutButton(
                label = "End",
                background = Palette.surfaceRaised, content = Palette.statusCritical,
                modifier = Modifier.weight(1f), onClick = onEnd,
            )
        }
        Text(
            "Discard",
            style = NoopType.subhead,
            color = Palette.textTertiary,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onDiscard)
                .padding(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}

// ── Shared pieces ────────────────────────────────────────────────────────────────────────────────

@Composable
private fun WorkoutPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun WorkoutTile(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Palette.textPrimary) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = NoopType.overline, color = Palette.textSecondary, maxLines = 1, softWrap = false)
        Text(
            value,
            style = NoopType.number(24f, FontWeight.Bold),
            color = valueColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Distance and pace side by side. The formatted text arrives as "3.42 km" / "5:31 /km"; the number
 * goes in the tile and the unit becomes the distance tile's label, so neither is cut short.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.DistancePaceTiles(distance: String, pace: String) {
    val unit = distance.substringAfter(' ', "").uppercase(Locale.getDefault())
    WorkoutTile(unit.ifEmpty { "DISTANCE" }, distance.substringBefore(' '), Modifier.weight(1f))
    WorkoutTile("PACE", pace.substringBefore(' '), Modifier.weight(1f))
}

@Composable
private fun WorkoutButton(
    label: String,
    background: Color,
    content: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(64.dp)
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = NoopType.headline, color = content, maxLines = 1)
    }
}

@Composable
private fun WorkoutMeter(fraction: Float, color: Color) {
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(Palette.surfaceInset),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(color),
        )
    }
}

/** Five zone segments with the current one lit, and a marker at the heart rate's exact position. */
@Composable
private fun WorkoutZoneBar(zone: Int, fraction: Float?) {
    Box(modifier = Modifier.fillMaxWidth().height(22.dp), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
            for (z in 1..5) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Palette.hrZoneColor(z).copy(alpha = if (z == zone) 1f else 0.3f)),
                )
            }
        }
        if (fraction != null) {
            val at = fraction.coerceIn(0.002f, 0.998f)
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(at))
                Box(Modifier.width(4.dp).height(22.dp).clip(RoundedCornerShape(50)).background(Palette.textPrimary))
                Spacer(Modifier.weight(1f - at))
            }
        }
    }
}

@Composable
private fun EffortLine(number: Int, e: EffortMark, hrMax: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("$number", style = NoopType.number(16f), color = Palette.textTertiary, modifier = Modifier.width(20.dp))
        Text(
            elapsedClock(e.durationS.toLong()), style = NoopType.caption, color = Palette.textSecondary,
            maxLines = 1, softWrap = false, modifier = Modifier.width(48.dp),
        )
        Box(Modifier.weight(1f)) {
            WorkoutMeter(
                fraction = if (hrMax > 0) e.peak.toFloat() / hrMax else 0f,
                color = Palette.statusWarning,
            )
        }
        Text(if (e.peak > 0) "${e.peak}" else "–", style = NoopType.number(16f), color = Palette.textPrimary, maxLines = 1)
        Text(
            e.drop?.let { "−${it.coerceAtLeast(0)}" } ?: "–",
            style = NoopType.number(16f),
            color = Palette.accent,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.End,
            modifier = Modifier.width(44.dp),
        )
    }
}

// ── Summary ──────────────────────────────────────────────────────────────────────────────────────

/** The summary's computed figures. Anything not known yet is null and drawn as a dash. */
internal data class WorkoutSummaryStats(
    val strainText: String,
    val distance: String?,
    val pace: String?,
    val kcal: Int?,
    /** Heart-rate fall in the first minute after stopping. */
    val after1Min: Int?,
    /** Seconds left before [after1Min] can be read; null once it has passed. */
    val afterWaitS: Long?,
    val driftPct: Double?,
    /** Average heart rate against the previous session of the same sport. */
    val vsLastBpm: Int?,
)

@Composable
internal fun WorkoutSummaryBody(
    recap: WorkoutRecap,
    zoneSet: HrZoneSet,
    hrMax: Int,
    stats: WorkoutSummaryStats,
    onDone: () -> Unit,
) {
    val zoneSeconds = remember(recap, zoneSet) { WorkoutMath.zoneSeconds(recap.bpm, zoneSet) }
    WorkoutBackdrop(Palette.accent) { wide ->
        if (wide) {
            Row(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    SummaryHeader(recap)
                    SummaryNumbers(recap, stats, zoneSeconds)
                    SummaryChart(recap, zoneSet, tall = true)
                }
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        SummaryZones(zoneSeconds)
                        SummaryEfforts(recap, hrMax)
                        SummaryAfter(stats)
                    }
                    Spacer(Modifier.height(16.dp))
                    SummaryDone(onDone)
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 24.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    SummaryHeader(recap)
                    SummaryNumbers(recap, stats, zoneSeconds)
                    SummaryChart(recap, zoneSet)
                    SummaryZones(zoneSeconds)
                    SummaryEfforts(recap, hrMax)
                    SummaryAfter(stats)
                }
                SummaryDone(onDone)
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SummaryHeader(recap: WorkoutRecap) {
    val whenText = remember(recap.startMs) {
        SimpleDateFormat("EEE d MMM · h:mm a", Locale.getDefault()).format(Date(recap.startMs))
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(recap.sport, style = NoopType.title1, color = Palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(whenText, style = NoopType.subhead, color = Palette.textSecondary, maxLines = 1)
    }
}

@Composable
private fun SummaryNumbers(recap: WorkoutRecap, stats: WorkoutSummaryStats, zoneSeconds: List<Int>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            WorkoutTile("TIME", elapsedClock(recap.activeS), Modifier.weight(1f))
            WorkoutTile("STRAIN", stats.strainText, Modifier.weight(1f), valueColor = Palette.effortColor)
            WorkoutTile("AVG", if (recap.avgHr > 0) "${recap.avgHr}" else "–", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            WorkoutTile("PEAK", if (recap.peakHr > 0) "${recap.peakHr}" else "–", Modifier.weight(1f))
            if (stats.distance != null && stats.pace != null) {
                DistancePaceTiles(stats.distance, stats.pace)
            } else {
                WorkoutTile("ZONE 4–5", elapsedClock((zoneSeconds[4] + zoneSeconds[5]).toLong()), Modifier.weight(1f))
                WorkoutTile("KCAL", stats.kcal?.toString() ?: "–", Modifier.weight(1f))
            }
        }
    }
}

/** The whole session's heart rate, coloured by zone. Drag across it to read any moment. */
@Composable
private fun SummaryChart(recap: WorkoutRecap, zoneSet: HrZoneSet, tall: Boolean = false) {
    if (recap.bpm.size < 2 || recap.ts.size != recap.bpm.size) return
    // Every second up to an hour; beyond that, evenly thinned so the line stays quick to draw.
    val step = recap.bpm.size / 3600 + 1
    val index = remember(recap) { recap.bpm.indices.filter { it % step == 0 } }
    val values = remember(recap) { index.map { recap.bpm[it].toDouble() } }
    val times = remember(recap) { index.map { recap.ts[it] } }
    val below = Palette.textTertiary
    val zoneColors = (1..5).map { Palette.hrZoneColor(it) }
    val colors = remember(recap, zoneSet, zoneColors, below) {
        values.map { v ->
            val z = zoneSet.zoneNumber(v)
            if (z >= 1) zoneColors[z - 1] else below
        }
    }
    WorkoutPanel {
        Text("HEART RATE", style = NoopType.overline, color = Palette.textSecondary)
        LineChart(
            values = values,
            modifier = Modifier.fillMaxWidth().height(if (tall) 280.dp else 170.dp),
            color = Palette.accent,
            fill = false,
            selectionEnabled = true,
            formatValue = { "${it.roundToInt()} bpm" },
            timestamps = times,
            pointColors = colors,
        )
    }
}

@Composable
private fun SummaryZones(zoneSeconds: List<Int>) {
    val longest = (1..5).maxOf { zoneSeconds[it] }
    if (longest <= 0) return
    WorkoutPanel {
        Text("ZONES", style = NoopType.overline, color = Palette.textSecondary)
        for (z in 5 downTo 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("$z", style = NoopType.number(16f), color = Palette.textTertiary, modifier = Modifier.width(20.dp))
                Box(Modifier.weight(1f)) {
                    WorkoutMeter(fraction = zoneSeconds[z].toFloat() / longest, color = Palette.hrZoneColor(z))
                }
                Text(
                    elapsedClock(zoneSeconds[z].toLong()),
                    style = NoopType.number(16f),
                    color = Palette.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(60.dp),
                )
            }
        }
    }
}

@Composable
private fun SummaryEfforts(recap: WorkoutRecap, hrMax: Int) {
    if (recap.efforts.isEmpty()) return
    val fade = RestTracker.fade(recap.efforts)
    WorkoutPanel {
        Text("EFFORTS", style = NoopType.overline, color = Palette.textSecondary)
        recap.efforts.forEachIndexed { i, e -> EffortLine(i + 1, e, hrMax) }
        if (fade != null && fade >= 5) {
            Text("Recovery faded $fade bpm", style = NoopType.subhead, color = Palette.statusWarning)
        }
    }
}

@Composable
private fun SummaryAfter(stats: WorkoutSummaryStats) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        val after = stats.after1Min
        WorkoutTile(
            "HR DROP",
            when {
                after != null -> if (after >= 0) "−$after" else "+${-after}"
                stats.afterWaitS != null -> elapsedClock(stats.afterWaitS)
                else -> "–"
            },
            Modifier.weight(1f),
            valueColor = if (after != null) Palette.accent else Palette.textTertiary,
        )
        WorkoutTile(
            "DRIFT",
            stats.driftPct?.let { String.format(Locale.US, "%+.1f%%", it) } ?: "–",
            Modifier.weight(1f),
        )
        WorkoutTile(
            "VS LAST",
            stats.vsLastBpm?.let { String.format(Locale.US, "%+d", it) } ?: "–",
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun SummaryDone(onDone: () -> Unit) {
    WorkoutButton(
        label = "Done",
        background = Palette.textPrimary, content = Palette.surfaceBase,
        modifier = Modifier.fillMaxWidth(), onClick = onDone,
    )
}

// ── Demo preview (automated screenshots only) ────────────────────────────────────────────────────

/**
 * Draws the workout screens from a made-up interval session. Reached only through [ScreenshotHook],
 * which does nothing outside the demo flavour.
 */
@Composable
internal fun WorkoutPreview(route: String) {
    val context = LocalContext.current
    val profile = remember { ProfileStore.from(context.applicationContext) }
    val zoneSet = remember { profile.hrZoneSet }
    val hrMax = profile.hrMax
    val readyAt = WorkoutMath.readyAt(hrMax)
    val bpm = remember(hrMax) { previewSeries(hrMax) }
    val startMs = remember { System.currentTimeMillis() - bpm.size * 1000L }
    val efforts = listOf(
        EffortMark(240, (hrMax * 0.90).roundToInt(), 38),
        EffortMark(240, (hrMax * 0.92).roundToInt(), 35),
        EffortMark(240, (hrMax * 0.93).roundToInt(), 31),
        EffortMark(240, (hrMax * 0.94).roundToInt(), 27),
    )
    if (route == "workout_summary") {
        WorkoutSummaryBody(
            recap = WorkoutRecap(
                sport = "Running", startMs = startMs, endMs = startMs + bpm.size * 1000L,
                activeS = bpm.size.toLong(),
                ts = bpm.indices.map { startMs / 1000L + it }, bpm = bpm,
                avgHr = bpm.average().roundToInt(), peakHr = bpm.max(), liveStrain = 62.0,
                gps = true, distanceM = 6200.0, paceSecPerKm = 328.0,
                efforts = efforts, endBpm = bpm.last(),
            ),
            zoneSet = zoneSet,
            hrMax = hrMax,
            stats = WorkoutSummaryStats(
                strainText = "13.0", distance = "6.20 km", pace = "5:28 /km", kcal = 512,
                after1Min = 29, afterWaitS = null, driftPct = 4.2, vsLastBpm = -4,
            ),
            onDone = {},
        )
        return
    }
    val resting = route == "workout_rest"
    // Mid-way through the third effort, or 42 seconds into the rest after it.
    val at = if (resting) 300 + 3 * 390 - 150 + 42 else 300 + 2 * 390 + 130
    val now = bpm[at]
    WorkoutLiveBody(
        f = WorkoutFrame(
            sport = "Running", paused = false, bpm = now,
            zone = zoneSet.zoneNumber(now.toDouble()),
            zoneFraction = WorkoutMath.zoneFraction(now, zoneSet),
            elapsedS = at.toLong(), avgHr = bpm.take(at).average().roundToInt(), peakHr = bpm.take(at).max(),
            distance = "3.42 km", pace = "5:31 /km",
            strainText = "9.8", strainFraction = 0.47f,
            recent = bpm.subList(at - 300, at).map { it.toDouble() },
            hrMax = hrMax, readyAt = readyAt,
            resting = resting, restPeak = efforts[2].peak, restElapsedS = 42,
            effortNumber = 3, effortElapsedS = 130,
            efforts = if (resting) efforts.take(2) + EffortMark(240, efforts[2].peak, efforts[2].peak - now) else emptyList(),
        ),
        onRest = {}, onPause = {}, onEnd = {}, onDiscard = {},
    )
}

/** Five-minute warm-up, then five rounds of four minutes hard and two and a half easy. */
private fun previewSeries(hrMax: Int): List<Int> {
    val out = ArrayList<Int>()
    var hr = hrMax * 0.50
    fun phase(seconds: Int, target: Double, tau: Double) {
        repeat(seconds) {
            hr += (target - hr) * (1.0 - exp(-1.0 / tau))
            out.add((hr + 1.5 * sin(out.size / 7.0)).roundToInt())
        }
    }
    phase(300, hrMax * 0.68, 60.0)
    repeat(5) { round ->
        phase(240, hrMax * (0.91 + 0.01 * round), 35.0)
        phase(150, hrMax * 0.62, 55.0 + 6.0 * round)
    }
    return out
}
