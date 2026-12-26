package com.noop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.NoopApplication
import com.noop.calls.CallMonitor
import com.noop.calls.CallPrefs
import com.noop.calls.CallSession
import com.noop.calls.CallStore
import com.noop.calls.LiveCall
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// MARK: - Calls — what phone calls do to your heart, and a nudge to walk through them
//
// Reads the sessions CallMonitor records. All numbers compare a call against the wearer's OWN
// heart rate in the few minutes before it, and the "rise" uses only the seconds they were not
// walking, so pacing during a call does not get counted as stress.

@Composable
internal fun CallsScreen() {
    val context = LocalContext.current
    val live by CallMonitor.live.collectAsStateWithLifecycle()
    val revision by CallMonitor.revision.collectAsStateWithLifecycle()
    val sessions by produceState(initialValue = emptyList<CallSession>(), revision) {
        value = withContext(Dispatchers.IO) {
            try {
                CallStore.get(context).recent(100)
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    ScreenScaffold(
        title = "Calls",
        subtitle = "How your heart responds to calls, and a wrist nudge to walk through them.",
    ) {
        live?.let { LiveCallCard(it) }
        CallSummaryCard(sessions)
        CallSettingsCard()
        if (sessions.isEmpty()) {
            NoopCard {
                Text(
                    "No calls recorded yet. Keep NOOP connected to your strap; the next phone, " +
                        "WhatsApp or video call of 20 seconds or more will appear here.",
                    style = NoopType.body,
                    color = Palette.textSecondary,
                )
            }
        } else {
            sessions.forEach { CallCard(it) }
        }
        Text(
            "NOOP reads only whether the phone is in a call. It never listens to audio or reads " +
                "numbers or contacts. Steps come from the phone's motion, so a phone left on a desk " +
                "during an earbud call counts none. Approximate, not medical advice.",
            style = NoopType.footnote,
            color = Palette.textTertiary,
        )
    }
}

@Composable
private fun LiveCallCard(call: LiveCall) {
    NoopCard(tint = Palette.accent) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Overline("On a call now")
            val hr = call.currentHr?.let { "$it bpm" } ?: "no reading"
            val delta = if (call.currentHr != null && call.baselineHr != null) {
                signed(call.currentHr - call.baselineHr) + " vs before"
            } else {
                "no pre-call baseline"
            }
            Text(hr, style = NoopType.title2, color = Palette.textPrimary)
            Text(delta, style = NoopType.subhead, color = Palette.textSecondary)
            Text(
                (if (call.walking) "Walking" else "Still") + " · ${call.steps} steps · ${call.buzzes} nudges",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
        }
    }
}

@Composable
private fun CallSummaryCard(sessions: List<CallSession>) {
    val weekAgo = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
    val week = sessions.filter { it.startMs >= weekAgo }
    val minutes = week.sumOf { it.durationSec } / 60
    val rises = week.mapNotNull { it.riseBpm }
    val recoveries = week.mapNotNull { it.recoverySec }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Overline("Last 7 days")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SummaryStat("${week.size}", "calls")
                SummaryStat("$minutes", "minutes")
                SummaryStat("${week.sumOf { it.steps }}", "steps on calls")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SummaryStat(
                    if (rises.isEmpty()) "–" else signed(rises.average().toInt()),
                    "avg heart-rate rise",
                )
                SummaryStat(
                    if (recoveries.isEmpty()) "–" else formatDuration(recoveries.average().toInt()),
                    "avg time to settle",
                )
            }
        }
    }
}

@Composable
private fun SummaryStat(value: String, label: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, style = NoopType.tileValue, color = Palette.textPrimary)
        Text(label, style = NoopType.caption, color = Palette.textSecondary)
    }
}

@Composable
private fun CallSettingsCard() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(CallPrefs.enabled(context)) }
    var walkBuzz by remember { mutableStateOf(CallPrefs.walkBuzz(context)) }
    var stillMin by remember { mutableIntStateOf(CallPrefs.stillMinutes(context)) }
    var repeatMin by remember { mutableIntStateOf(CallPrefs.repeatMinutes(context)) }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Overline("Settings")
            ToggleLine("Track calls", "Record heart rate around every call.", enabled) {
                enabled = it
                CallPrefs.setEnabled(context, it)
            }
            ToggleLine("Walk nudge", "Buzz the strap when you stay still on a call.", walkBuzz) {
                walkBuzz = it
                CallPrefs.setWalkBuzz(context, it)
            }
            MinutesLine("Nudge after standing still for", stillMin) {
                stillMin = it
                CallPrefs.setStillMinutes(context, it)
            }
            MinutesLine("Repeat the nudge every", repeatMin) {
                repeatMin = it
                CallPrefs.setRepeatMinutes(context, it)
            }
            Text(
                "Test strap buzz",
                style = NoopType.subhead,
                color = Palette.accent,
                modifier = Modifier
                    .clickable { (context.applicationContext as? NoopApplication)?.bleIfStarted?.buzzStrapOnce() }
                    .padding(vertical = 4.dp),
            )
            Text(
                "Clear call history",
                style = NoopType.subhead,
                color = Palette.accent,
                modifier = Modifier.clickable { CallMonitor.clearHistory(context) }.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ToggleLine(label: String, help: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = NoopType.body, color = Palette.textPrimary)
            Text(help, style = NoopType.footnote, color = Palette.textTertiary)
        }
        Spacer(Modifier.width(16.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Palette.surfaceBase,
                checkedTrackColor = Palette.accent,
                uncheckedThumbColor = Palette.textSecondary,
                uncheckedTrackColor = Palette.surfaceInset,
                uncheckedBorderColor = Palette.hairline,
            ),
        )
    }
}

@Composable
private fun MinutesLine(label: String, minutes: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = NoopType.body, color = Palette.textPrimary, modifier = Modifier.weight(1f))
        Text(
            "−",
            style = NoopType.title2,
            color = Palette.accent,
            modifier = Modifier.clickable { if (minutes > 1) onChange(minutes - 1) }.padding(horizontal = 12.dp),
        )
        Text("$minutes min", style = NoopType.bodyNumber, color = Palette.textPrimary)
        Text(
            "+",
            style = NoopType.title2,
            color = Palette.accent,
            modifier = Modifier.clickable { if (minutes < 15) onChange(minutes + 1) }.padding(horizontal = 12.dp),
        )
    }
}

@Composable
private fun CallCard(s: CallSession) {
    val whenText = remember(s.startMs) {
        SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(s.startMs))
    }
    NoopCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (s.kind == "phone") "Phone call" else "Internet call",
                    style = NoopType.headline,
                    color = Palette.textPrimary,
                )
                Text(formatDuration(s.durationSec), style = NoopType.bodyNumber, color = Palette.textSecondary)
            }
            Text(whenText, style = NoopType.caption, color = Palette.textTertiary)
            CallSparkline(s, Modifier.fillMaxWidth().height(56.dp))
            val rise = s.riseBpm
            val readings = s.hr.count { it > 0 }
            if (readings < s.hr.size / 5) {
                Text(
                    "Little or no heart rate was received from the strap during this call.",
                    style = NoopType.subhead,
                    color = Palette.textTertiary,
                )
            }
            val line1 = buildString {
                append(if (s.baselineSource == "after") "Settled after " else "Before ")
                append(s.baselineHr?.toString() ?: "–")
                append(" · on call ")
                append(s.avgHrStill?.toString() ?: s.avgHr?.toString() ?: "–")
                append(" · peak ")
                append(s.peakHr?.toString() ?: "–")
                append(" bpm")
            }
            Text(line1, style = NoopType.subhead, color = Palette.textSecondary)
            val line2 = buildString {
                append(if (rise == null) "Rise unknown" else "Rise ${signed(rise)} bpm")
                append(" · settled ")
                append(s.recoverySec?.let { "in " + formatDuration(it) } ?: "not measured")
            }
            Text(line2, style = NoopType.subhead, color = Palette.textSecondary)
            val hrv = if (s.callRmssd != null && s.baselineRmssd != null) {
                " · HRV ${s.baselineRmssd.toInt()} → ${s.callRmssd.toInt()} ms"
            } else {
                ""
            }
            Text(
                "${s.steps} steps · still ${formatDuration(s.stillSec)} · ${s.buzzes} nudges$hrv",
                style = NoopType.subhead,
                color = Palette.textSecondary,
            )
        }
    }
}

/** Heart rate across the call. Walking stretches are shaded, and a faint line marks the baseline. */
@Composable
private fun CallSparkline(s: CallSession, modifier: Modifier = Modifier) {
    val line = Palette.accent
    val shade = Palette.textTertiary.copy(alpha = 0.18f)
    val base = Palette.textTertiary.copy(alpha = 0.6f)
    Canvas(modifier) {
        val pts = s.hr
        val valid = pts.filter { it > 0 }
        if (pts.size < 2 || valid.size < 2) return@Canvas
        var lo = valid.minOrNull() ?: return@Canvas
        var hi = valid.maxOrNull() ?: return@Canvas
        s.baselineHr?.let { b ->
            if (b < lo) lo = b
            if (b > hi) hi = b
        }
        lo -= 3
        hi += 3
        val span = (hi - lo).coerceAtLeast(1).toFloat()
        val stepX = size.width / (pts.size - 1).toFloat()
        fun y(bpm: Int): Float = size.height - (bpm - lo) / span * size.height

        // Walking stretches.
        var runStart = -1
        for (i in 0..pts.size) {
            val w = i < pts.size && s.walking.getOrElse(i) { 0 } == 1
            if (w && runStart < 0) runStart = i
            if (!w && runStart >= 0) {
                drawRect(
                    color = shade,
                    topLeft = Offset(runStart * stepX, 0f),
                    size = Size((i - runStart).coerceAtLeast(1) * stepX, size.height),
                )
                runStart = -1
            }
        }
        s.baselineHr?.let { b ->
            drawLine(base, Offset(0f, y(b)), Offset(size.width, y(b)), strokeWidth = 1.dp.toPx())
        }
        val path = Path()
        var penDown = false
        for (i in pts.indices) {
            val bpm = pts[i]
            if (bpm <= 0) {
                penDown = false
                continue
            }
            val x = i * stepX
            if (penDown) path.lineTo(x, y(bpm)) else path.moveTo(x, y(bpm))
            penDown = true
        }
        drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

private fun signed(v: Int): String = if (v > 0) "+$v" else v.toString()

private fun formatDuration(totalSec: Int): String {
    val m = totalSec / 60
    val sec = totalSec % 60
    return if (m >= 60) "${m / 60}h ${m % 60}m" else if (m > 0) "${m}m ${sec}s" else "${sec}s"
}
