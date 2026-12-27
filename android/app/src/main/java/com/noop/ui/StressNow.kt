package com.noop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noop.analytics.DaytimeStress
import com.noop.analytics.WorkoutDetector
import com.noop.analytics.lab.ShortStress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale

// Today's stress in three-minute steps: the Today card's figure and the chart behind it both read
// this one series, so they cannot disagree. The hourly Stress screen is a separate, coarser view.

internal data class StressDay(
    val points: List<ShortStress.Point>,
    /** Heart rate the levels are measured against, and whether it is the 30-day personal baseline. */
    val refHr: Double?,
    val personalBaseline: Boolean,
) {
    val latest: ShortStress.Point? get() = points.lastOrNull()
    val latestScored: ShortStress.Point? get() = points.lastOrNull { it.level != null }

    companion object {
        val EMPTY = StressDay(emptyList(), null, false)
    }
}

/**
 * Three-minute stress points per day. Past days never change, so they are computed once and kept for
 * as long as the app stays in memory; today is always recomputed.
 */
internal object StressHistory {
    private val cache = HashMap<String, List<ShortStress.Point>>()

    /** Heart rate the levels are measured against: the 30-day baseline, else today's floor. */
    suspend fun reference(vm: AppViewModel): Pair<Double, Boolean>? = reference(vm.repo, vm.activeStrapId)

    suspend fun reference(
        repo: com.noop.data.WhoopRepository,
        strapId: String,
    ): Pair<Double, Boolean>? = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis() / 1000L
        val zone = ZoneId.systemDefault()
        val window = stressLocalDayWindowContaining(now, zone)
        // Asked for regardless of the Stress screen's toggle: a three-minute reading early in the day
        // has no "calm hours of today" to lean on.
        val mode = try {
            selectedDaytimeStressMode(repo, strapId, window.day, zone, personalBaseline = true)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        val personal = (mode as? DaytimeStress.ScoringMode.BaselineRelative)?.hr?.baseline
        if (personal != null) return@withContext personal to true
        val hr = repo.hrSamplesUnion(strapId, window.fromEpochSecond, now, limit = 200_000)
        ShortStress.dayFloor(hr.map { it.bpm })?.let { it to false }
    }

    /** One local day's points against [refHr]. */
    suspend fun day(vm: AppViewModel, day: java.time.LocalDate, refHr: Double): List<ShortStress.Point> =
        day(vm.repo, vm.activeStrapId, day, refHr)

    suspend fun day(
        repo: com.noop.data.WhoopRepository,
        strapId: String,
        day: java.time.LocalDate,
        refHr: Double,
    ): List<ShortStress.Point> =
        withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis() / 1000L
            val zone = ZoneId.systemDefault()
            val window = stressLocalDayWindow(day, zone)
            val isToday = now <= window.toEpochSecondInclusive
            val key = "$strapId|$day|${refHr.toInt()}"
            if (!isToday) synchronized(cache) { cache[key] }?.let { return@withContext it }
            val from = window.fromEpochSecond
            val to = minOf(now, window.toEpochSecondInclusive)
            if (to <= from) return@withContext emptyList()
            val hr = repo.hrSamplesUnion(strapId, from, to, limit = 200_000)
            val points = if (hr.size < ShortStress.MIN_SAMPLES) {
                emptyList()
            } else {
                val gravity = repo.gravitySamplesUnion(strapId, from, to, limit = 200_000)
                val motion = WorkoutDetector.activitySeries(gravity)
                    .map { it.ts to (it.intensity > WorkoutDetector.motionThreshold) }
                ShortStress.series(hr.map { it.ts to it.bpm }, motion, refHr, from, to)
            }
            if (!isToday) synchronized(cache) { cache[key] = points }
            points
        }
}

internal suspend fun loadStressDay(vm: AppViewModel): StressDay {
    val ref = StressHistory.reference(vm) ?: return StressDay.EMPTY
    val today = java.time.LocalDate.now(ZoneId.systemDefault())
    val points = StressHistory.day(vm, today, ref.first)
    if (points.isEmpty()) return StressDay.EMPTY
    return StressDay(points = points, refHr = ref.first, personalBaseline = ref.second)
}

internal fun stressBand(level: Double): String = when {
    level >= DaytimeStress.highBandFloor -> "High"
    level >= 1.0 -> "Medium"
    else -> "Low"
}

@Composable
internal fun stressBandColor(level: Double): Color = when {
    level >= DaytimeStress.highBandFloor -> Palette.statusCritical
    level >= 1.0 -> Palette.stressColor
    else -> Palette.accent
}

internal fun stressClock(ts: Long): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ts * 1000L))

/** Full-screen stress chart for today: every three-minute reading, draggable. */
@Composable
internal fun StressChartScreen(day: StressDay, onOpenHourly: () -> Unit, onClose: () -> Unit) {
    val scored = remember(day) { day.points.filter { it.level != null } }
    val low = Palette.accent
    val mid = Palette.stressColor
    val high = Palette.statusCritical
    val colors = remember(scored, low, mid, high) {
        scored.map { p ->
            val l = p.level ?: 0.0
            if (l >= DaytimeStress.highBandFloor) high else if (l >= 1.0) mid else low
        }
    }
    Box(Modifier.fillMaxSize().background(Palette.surfaceBase).navigationBarsPadding()) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Stress", style = NoopType.title1, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text(
                    "Close", style = NoopType.subhead, color = Palette.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(Metrics.cornerPill))
                        .background(Palette.surfaceRaised)
                        .clickable(onClick = onClose)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            // Now
            val latest = day.latest
            val shown = day.latestScored
            val level = shown?.level
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    level?.let { String.format(Locale.US, "%.1f", it) } ?: "–",
                    style = NoopType.display(72f),
                    color = if (level != null) stressBandColor(level) else Palette.textTertiary,
                )
                Column(Modifier.padding(bottom = 12.dp)) {
                    if (level != null && shown != null) {
                        Text(stressBand(level), style = NoopType.headline, color = Palette.textPrimary)
                        Text(stressClock(shown.ts), style = NoopType.subhead, color = Palette.textSecondary)
                    }
                    if (latest != null && latest.level == null && latest.moving) {
                        Text("Moving", style = NoopType.subhead, color = Palette.textSecondary)
                    }
                }
            }

            // Chart
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Metrics.cardRadius))
                    .background(Palette.surfaceRaised)
                    .padding(Metrics.cardPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("TODAY", style = NoopType.overline, color = Palette.textSecondary)
                if (scored.size >= 2) {
                    LineChart(
                        values = scored.map { it.level ?: 0.0 },
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                        color = mid,
                        fill = false,
                        selectionEnabled = true,
                        formatValue = { String.format(Locale.US, "%.1f", it) },
                        timestamps = scored.map { it.ts },
                        pointColors = colors,
                    )
                } else {
                    Text("Not enough readings yet", style = NoopType.subhead, color = Palette.textSecondary)
                }
            }

            // Time in each band
            val stepMin = (ShortStress.STEP_S / 60L).toInt()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BandTile("LOW", scored.count { (it.level ?: 0.0) < 1.0 } * stepMin, low)
                BandTile("MEDIUM", scored.count { val l = it.level ?: 0.0; l >= 1.0 && l < DaytimeStress.highBandFloor } * stepMin, mid)
                BandTile("HIGH", scored.count { (it.level ?: 0.0) >= DaytimeStress.highBandFloor } * stepMin, high)
            }

            day.refHr?.let { ref ->
                Text(
                    "Baseline ${ref.toInt()} bpm" + if (day.personalBaseline) " · 30 days" else " · today",
                    style = NoopType.caption,
                    color = Palette.textTertiary,
                )
            }

            Text(
                "Hourly view",
                style = NoopType.subhead,
                color = Palette.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(Metrics.cornerSm))
                    .clickable(onClick = onOpenHourly)
                    .padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun RowScope.BandTile(label: String, minutes: Int, color: Color) {
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = NoopType.overline, color = color, maxLines = 1, softWrap = false)
        Text(
            if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m",
            style = NoopType.number(22f, FontWeight.Bold),
            color = Palette.textPrimary,
            maxLines = 1,
            softWrap = false,
        )
    }
}
