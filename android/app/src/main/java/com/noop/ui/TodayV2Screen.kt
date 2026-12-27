package com.noop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noop.analytics.DaytimeStress
import com.noop.analytics.lab.HealthRange
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.data.HrBucket
import com.noop.data.WorkoutRow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// MARK: - Today (redesigned)
//
// One calm screen in a fixed order: three score rings, a one-line read of the day, the day's heart
// rate (drag to scrub), today's activities, then a few key numbers. Everything the previous dashboard
// offered is still one tap away through "Full dashboard" at the bottom and the More tab.
//
// It only READS what the app already computes (the day's metric row, the sleep score series, heart
// rate buckets, workouts, live strap state). No scoring happens here.

@Composable
internal fun TodayV2Screen(
    viewModel: AppViewModel,
    onOpenSleep: () -> Unit,
    onOpenStress: () -> Unit,
    onOpenCalls: () -> Unit,
    onOpenLab: () -> Unit,
    onOpenMetric: (String) -> Unit,
    onOpenWorkouts: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenClassic: () -> Unit,
    onOpenHealth: () -> Unit = {},
    onOpenIllness: () -> Unit = {},
) {
    val context = LocalContext.current
    val today by viewModel.today.collectAsStateWithLifecycle()
    val live by viewModel.live.collectAsStateWithLifecycle()
    val workouts by viewModel.workouts.collectAsStateWithLifecycle()
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val scale = remember { UnitPrefs.effortScale(context) }

    LaunchedEffect(Unit) { viewModel.loadWorkouts() }

    // Start / add an activity straight from this page.
    val active by viewModel.activeWorkout.collectAsStateWithLifecycle()
    var showStart by rememberSaveable { mutableStateOf(false) }
    var showLive by rememberSaveable { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    if (showStart) StartWorkoutSheet(vm = viewModel, onDismiss = { showStart = false; viewModel.loadWorkouts() })
    if (showLive && (active != null || WorkoutSessions.recap != null)) {
        Dialog(
            onDismissRequest = { showLive = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            LiveWorkoutScreen(vm = viewModel, onClose = { showLive = false; viewModel.loadWorkouts() })
        }
    }
    if (showAdd) {
        Dialog(
            onDismissRequest = { showAdd = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            AddActivityScreen(
                vm = viewModel,
                onClose = { showAdd = false },
                onSave = { row, replacing ->
                    viewModel.saveManualWorkout(row, replacing)
                    showAdd = false
                },
            )
        }
    }

    // Whether Android may stop the app in the background (re-read every few seconds: the grant is
    // made in a system dialog this screen never hears back from).
    val keptAlive by produceState(initialValue = true) {
        while (true) {
            value = com.noop.ble.BackgroundHealth.isBatteryExempt(context)
            delay(4_000L)
        }
    }

    // Stress in three-minute steps; the card and the chart it opens read this one series.
    val stressDay by produceState(initialValue = StressDay.EMPTY) {
        while (true) {
            value = try {
                loadStressDay(viewModel)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                StressDay.EMPTY
            }
            delay(180_000L)
        }
    }
    var showStress by rememberSaveable { mutableStateOf(false) }
    if (showStress) {
        Dialog(
            onDismissRequest = { showStress = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            StressChartScreen(
                day = stressDay,
                onOpenHourly = { showStress = false; onOpenStress() },
                onClose = { showStress = false },
            )
        }
    }

    // Last night's vitals against this person's own previous 30 days.
    val recentDays by viewModel.recentDays.collectAsStateWithLifecycle()

    val dayStart = remember { startOfTodaySec() }

    // Today's heart rate, refreshed once a minute while the screen is open.
    val hr by produceState(initialValue = emptyList<HrBucket>(), dayStart) {
        while (true) {
            val now = System.currentTimeMillis() / 1000L
            value = try {
                viewModel.workoutHrBuckets(dayStart, now)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                emptyList()
            }
            delay(60_000L)
        }
    }

    // The sleep score for today's row (the same series the previous dashboard read).
    val dayKey = today?.day
    val sleepScore by produceState<Double?>(initialValue = null, dayKey) {
        value = if (dayKey == null) null else try {
            viewModel.repo.resolvedSeries(
                "sleep_performance", "my-whoop", "0000-00-00", "9999-99-99",
                strapDeviceId = viewModel.activeStrapId,
            ).values.firstOrNull { it.first == dayKey }?.second
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
    }

    val recovery = today?.recovery
    val strainStored = today?.strain
    val strainShown = strainStored?.let { UnitFormatter.effortValue(it, scale) }
    val strainMax = if (scale == EffortScale.WHOOP) 21.0 else 100.0
    // Efficiency is stored as a fraction by the strap path and as a percentage by imports.
    val efficiencyPct = today?.efficiency?.let { if (it <= 1.0) it * 100.0 else it }
    val sleepPct = sleepScore ?: efficiencyPct
    // Nights spent ill (and the three after) are not "usual", so they are left out of the range.
    val illness = rememberIllnessState(viewModel)
    val sickEpisodes = illness?.episodes?.map { it.episode }.orEmpty()
    val health = remember(today, recentDays, sickEpisodes) {
        val t = today
        val past = recentDays
            .filter { t != null && it.day < t.day }
            .filter { d ->
                val day = try { java.time.LocalDate.parse(d.day).toEpochDay() } catch (_: Throwable) { null }
                day == null || !com.noop.analytics.lab.IllnessPattern.isSickDay(day, sickEpisodes)
            }
            .takeLast(30)
        HealthRange.Result(
            listOfNotNull(
                HealthRange.check("rhr", t?.restingHr?.toDouble(), past.map { it.restingHr?.toDouble() }, 3.0),
                HealthRange.check("hrv", t?.avgHrv, past.map { it.avgHrv }, 8.0),
                HealthRange.check("resp", t?.respRateBpm, past.map { it.respRateBpm }, 1.0),
                HealthRange.check("temp", t?.skinTempDevC, past.map { it.skinTempDevC }, 0.5),
                HealthRange.check("spo2", t?.spo2Pct, past.map { it.spo2Pct }, 2.0),
            ),
        )
    }

    ScreenScaffold(title = null, topPadding = 20.dp) {
        // Header
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Today", style = NoopType.title1, color = Palette.textPrimary)
                Text(
                    remember { SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date()) },
                    style = NoopType.subhead,
                    color = Palette.textSecondary,
                )
                // How fresh the strap's data is: the time of the newest heart rate on the phone.
                val newest = hr.lastOrNull()?.bucket
                if (newest != null) {
                    val behindMin = (System.currentTimeMillis() / 1000L - newest) / 60L
                    Text(
                        "Synced " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(newest * 1000L)),
                        style = NoopType.caption,
                        color = if (behindMin > 20) Palette.statusWarning else Palette.textTertiary,
                    )
                }
            }
            StrapPill(connected = live.connected, batteryPct = live.batteryPct, onClick = onOpenDevices)
        }

        if (!keptAlive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Metrics.cardRadius))
                    .background(Palette.surfaceRaised)
                    .clickable {
                        try {
                            context.startActivity(com.noop.ble.BackgroundHealth.batteryExemptionIntent(context))
                        } catch (_: Throwable) {
                            try {
                                context.startActivity(com.noop.ble.BackgroundHealth.appBatterySettingsIntent(context))
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    .padding(horizontal = Metrics.cardPadding, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Keep syncing in the background", style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                Text("Allow", style = NoopType.headline, color = Palette.accent)
            }
        }

        // Unwell now, or an early sign that it may be coming.
        IllnessTodayBlock(viewModel, onOpenIllness)

        // Scores
        NoopCard(padding = 20.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScoreRing(
                        label = "SLEEP",
                        value = sleepPct?.let { "${it.roundToInt()}%" },
                        fraction = sleepPct?.let { (it / 100.0).toFloat() },
                        color = Palette.restColor,
                        maxSize = if (wide) 128.dp else 104.dp,
                        onClick = onOpenSleep,
                    )
                    ScoreRing(
                        label = "RECOVERY",
                        value = recovery?.let { "${it.roundToInt()}%" },
                        fraction = recovery?.let { (it / 100.0).toFloat() },
                        color = recovery?.let { Palette.recoveryColor(it) } ?: Palette.chargeColor,
                        maxSize = if (wide) 128.dp else 104.dp,
                        onClick = { onOpenMetric("recovery") },
                    )
                    ScoreRing(
                        label = "STRAIN",
                        value = strainShown?.let { String.format(Locale.US, "%.1f", it) },
                        fraction = strainShown?.let { (it / strainMax).toFloat() },
                        color = Palette.effortColor,
                        maxSize = if (wide) 128.dp else 104.dp,
                        onClick = { onOpenMetric("strain") },
                    )
                }
                val read = dayRead(recovery)
                if (read != null) {
                    Text(
                        read,
                        style = NoopType.body,
                        color = Palette.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Monitors
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.gap)) {
            MonitorCard(
                title = "HEALTH",
                value = if (health.total > 0) "${health.inRange}/${health.total}" else "–",
                valueColor = when {
                    health.total == 0 -> Palette.textTertiary
                    health.inRange == health.total -> Palette.accent
                    else -> Palette.statusWarning
                },
                note = if (health.total > 0) "in range" else "",
                onClick = onOpenHealth,
            )
            val shown = stressDay.latestScored
            val level = shown?.level
            val movingNow = stressDay.latest?.let { it.level == null && it.moving } == true
            MonitorCard(
                title = "STRESS",
                value = level?.let { String.format(Locale.US, "%.1f", it) } ?: "–",
                valueColor = if (level != null) stressBandColor(level) else Palette.textTertiary,
                note = when {
                    level == null || shown == null -> ""
                    movingNow -> "${stressBand(level)} · ${stressClock(shown.ts)} · moving"
                    else -> "${stressBand(level)} · ${stressClock(shown.ts)}"
                },
                onClick = { showStress = true },
            )
        }

        // Activities
        val todaysWorkouts = workouts.filter { it.startTs >= dayStart }.sortedBy { it.startTs }
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Overline("Today's activities")
                val sleepMin = today?.totalSleepMin
                if (sleepMin != null && sleepMin > 0) {
                    ActivityRow(
                        badge = durationText((sleepMin * 60).toInt()),
                        badgeColor = Palette.restColor,
                        title = "Sleep",
                        trailing = efficiencyPct?.let { "${it.roundToInt()}% efficient" } ?: "",
                        onClick = onOpenSleep,
                    )
                }
                todaysWorkouts.forEach { w ->
                    ActivityRow(
                        badge = w.strain?.let { String.format(Locale.US, "%.1f", UnitFormatter.effortValue(it, scale)) }
                            ?: durationText((w.endTs - w.startTs).toInt()),
                        badgeColor = Palette.effortColor,
                        title = w.sport.ifBlank { "Workout" },
                        trailing = clockRange(w),
                        onClick = onOpenWorkouts,
                    )
                }
                if ((sleepMin == null || sleepMin <= 0) && todaysWorkouts.isEmpty()) {
                    Text(
                        "No activity yet",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (active != null) {
                        TodayAction("Open activity", primary = true) { showLive = true }
                    } else {
                        TodayAction("Add activity", primary = false) { showAdd = true }
                        TodayAction("Start activity", primary = true) { showStart = true }
                    }
                }
            }
        }

        // Heart rate
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Overline("Heart rate", modifier = Modifier.weight(1f))
                    val now = live.heartRate
                    if (now != null && live.connected) {
                        Text("$now", style = NoopType.number(26f, androidx.compose.ui.text.font.FontWeight.Bold), color = Palette.textPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text("bpm", style = NoopType.caption, color = Palette.textSecondary)
                    }
                }
                if (hr.size >= 2) {
                    LineChart(
                        values = hr.map { it.avgBpm },
                        modifier = Modifier.fillMaxWidth().height(if (wide) 170.dp else 130.dp),
                        color = Palette.accent,
                        fill = true,
                        selectionEnabled = true,
                        timestamps = hr.map { it.bucket },
                        formatValue = { "${it.roundToInt()} bpm" },
                    )
                } else {
                    Text(
                        "No heart rate yet",
                        style = NoopType.subhead,
                        color = Palette.textSecondary,
                    )
                }
            }
        }

        // Shortcuts
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.gap)) {
            ShortcutTile("Calls", Palette.accent, onOpenCalls)
            ShortcutTile("Lab", Palette.effortColor, onOpenLab)
            ShortcutTile("Illness", Palette.statusWarning, onOpenIllness)
        }

        // Key numbers
        val tiles = listOf(
            KeyTile("HRV", today?.avgHrv?.let { "${it.roundToInt()} ms" }, "hrv"),
            KeyTile("RESTING HR", today?.restingHr?.let { "$it bpm" }, "rhr"),
            KeyTile("STEPS", today?.steps?.let { String.format(Locale.getDefault(), "%,d", it) }, "steps_est"),
            KeyTile("BREATHING", today?.respRateBpm?.let { String.format(Locale.US, "%.1f /min", it) }, "resp"),
        )
        tiles.chunked(if (wide) 4 else 2).forEach { rowTiles ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.gap)) {
                rowTiles.forEach { t -> KeyNumberTile(t, onOpenMetric) }
            }
        }

        Text(
            "Full dashboard",
            style = NoopType.subhead,
            color = Palette.accent,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Metrics.cornerSm))
                .clickable(onClick = onOpenClassic)
                .padding(vertical = 14.dp),
        )
    }
}

/** A tappable half-width card: a name, one big figure, a short note. */
@Composable
private fun RowScope.MonitorCard(title: String, value: String, valueColor: Color, note: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(Metrics.cardRadius))
            .background(Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = Metrics.cardPadding, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = NoopType.overline, color = Palette.textSecondary, maxLines = 1, softWrap = false)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(value, style = NoopType.number(26f, androidx.compose.ui.text.font.FontWeight.Bold), color = valueColor, maxLines = 1)
            if (note.isNotEmpty()) {
                Text(
                    note, style = NoopType.caption, color = Palette.textSecondary,
                    maxLines = 1, softWrap = false, modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun RowScope.TodayAction(label: String, primary: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(if (primary) Palette.accent else Palette.surfaceInset)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = NoopType.headline,
            color = if (primary) Palette.surfaceBase else Palette.textPrimary,
            maxLines = 1, softWrap = false,
        )
    }
}

private data class KeyTile(val label: String, val value: String?, val metricKey: String)

/** One score: a thick ring that fills with the score, the number in the middle, the name below. */
@Composable
private fun RowScope.ScoreRing(
    label: String,
    value: String?,
    fraction: Float?,
    color: Color,
    maxSize: Dp,
    onClick: () -> Unit,
) {
    val track = Palette.surfaceInset
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(Metrics.cornerSm))
            .clickable(onClick = onClick)
            .semantics { contentDescription = "$label ${value ?: "not available yet"}" }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.widthIn(max = maxSize).fillMaxWidth().aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = size.minDimension * 0.085f
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(
                    color = track, startAngle = 0f, sweepAngle = 360f, useCenter = false,
                    topLeft = Offset(inset, inset), size = arcSize, style = Stroke(width = stroke),
                )
                val f = (fraction ?: 0f).coerceIn(0f, 1f)
                if (f > 0f) {
                    drawArc(
                        color = color, startAngle = -90f, sweepAngle = 360f * f, useCenter = false,
                        topLeft = Offset(inset, inset), size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Text(
                value ?: "–",
                style = NoopType.number(if (maxSize >= 120.dp) 32f else 26f, androidx.compose.ui.text.font.FontWeight.Bold),
                color = if (value == null) Palette.textTertiary else Palette.textPrimary,
            )
        }
        Text(label, style = NoopType.overline, color = Palette.textSecondary)
    }
}

@Composable
private fun StrapPill(connected: Boolean, batteryPct: Double?, onClick: () -> Unit) {
    val text = when {
        !connected -> "Not connected"
        batteryPct != null -> "${batteryPct.roundToInt()}%"
        else -> "Connected"
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(Metrics.cornerPill))
                .background(if (connected) Palette.accent else Palette.textTertiary),
        )
        Text(text, style = NoopType.captionNumber, color = Palette.textPrimary)
    }
}

@Composable
private fun RowScope.ShortcutTile(label: String, tint: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(Metrics.cornerPill)).background(tint))
        Text(
            label,
            style = NoopType.headline,
            color = Palette.textPrimary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ActivityRow(badge: String, badgeColor: Color, title: String, trailing: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Metrics.cornerSm))
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(84.dp)
                .clip(RoundedCornerShape(Metrics.cornerSm))
                .background(badgeColor)
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(badge, style = NoopType.number(15f, androidx.compose.ui.text.font.FontWeight.Bold), color = Palette.surfaceBase)
        }
        Text(title, style = NoopType.headline, color = Palette.textPrimary, modifier = Modifier.weight(1f))
        Text(trailing, style = NoopType.caption, color = Palette.textSecondary)
    }
}

@Composable
private fun RowScope.KeyNumberTile(tile: KeyTile, onOpenMetric: (String) -> Unit) {
    NoopCard(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(Metrics.cardRadius))
            .clickable { onOpenMetric(tile.metricKey) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tile.label, style = NoopType.overline, color = Palette.textSecondary)
            Text(
                tile.value ?: "–",
                style = NoopType.number(24f, androidx.compose.ui.text.font.FontWeight.Bold),
                color = if (tile.value == null) Palette.textTertiary else Palette.textPrimary,
            )
        }
    }
}

/** A one-line read of the day from the recovery score (conventional thirds). */
private fun dayRead(recovery: Double?): String? = when {
    recovery == null -> null
    recovery >= 67.0 -> "Recovered. Good day to push."
    recovery >= 34.0 -> "Moderate. Keep it steady."
    else -> "Low. Take it easy."
}

private fun startOfTodaySec(): Long {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0)
    c.set(Calendar.MINUTE, 0)
    c.set(Calendar.SECOND, 0)
    c.set(Calendar.MILLISECOND, 0)
    return c.timeInMillis / 1000L
}

private fun durationText(totalSec: Int): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

private fun clockRange(w: WorkoutRow): String {
    val f = SimpleDateFormat("h:mm a", Locale.getDefault())
    return f.format(Date(w.startTs * 1000L)) + " to " + f.format(Date(w.endTs * 1000L))
}
