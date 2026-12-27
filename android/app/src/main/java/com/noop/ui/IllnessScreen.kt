package com.noop.ui

import android.app.DatePickerDialog
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.analytics.lab.IllnessPattern
import com.noop.analytics.lab.IllnessPattern.Signal
import com.noop.illness.IllnessState
import com.noop.illness.IllnessStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

// Illness: log when unwell, see what the body did in the run-up, and get an early sign when a later
// morning looks the same. The maths is in IllnessPattern; this file is the screens.
//
// A comparison with the wearer's own history. Never a diagnosis, and the copy never names a condition
// the wearer did not log themselves.

/** Bumped after every change to the illness log, so every screen showing it rebuilds. */
internal object IllnessBus {
    var version by mutableIntStateOf(0)
}

internal val ILLNESS_SYMPTOMS = listOf("Cold", "Cough", "Fever", "Sore throat", "Body ache", "Stomach")

@Composable
internal fun rememberIllnessState(viewModel: AppViewModel): IllnessState? {
    val context = LocalContext.current.applicationContext
    val days by viewModel.recentDays.collectAsStateWithLifecycle()
    val today by viewModel.today.collectAsStateWithLifecycle()
    val version = IllnessBus.version
    val state by produceState<IllnessState?>(initialValue = null, days, today?.day, version) {
        value = try {
            withContext(Dispatchers.Default) { IllnessState.build(context, days, today?.day) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
    }
    return state
}

private fun signalName(s: Signal): String = when (s) {
    Signal.RESTING_HR -> "Resting HR"
    Signal.HRV -> "HRV"
    Signal.BREATHING -> "Breathing"
    Signal.SKIN_TEMP -> "Skin temp"
}

private fun signalShort(s: Signal): String = when (s) {
    Signal.RESTING_HR -> "HR"
    Signal.HRV -> "HRV"
    Signal.BREATHING -> "Breath"
    Signal.SKIN_TEMP -> "Temp"
}

/** A difference from usual in the signal's own unit, with a real minus sign. */
private fun deltaText(s: Signal, delta: Double): String {
    val text = when (s) {
        Signal.RESTING_HR, Signal.HRV -> String.format(Locale.US, "%+d", delta.roundToInt())
        Signal.BREATHING -> String.format(Locale.US, "%+.1f", delta)
        Signal.SKIN_TEMP -> String.format(Locale.US, "%+.1f°", delta)
    }
    return text.replace('-', '−')
}

@Composable
private fun zColor(z: Double): Color = when {
    z >= 2.0 -> Palette.statusCritical
    z >= IllnessPattern.Z_SOFT -> Palette.statusWarning
    else -> Palette.textSecondary
}

private fun dayText(epochDay: Long, pattern: String = "d MMM yyyy"): String =
    LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))

private fun leadText(lead: Int?, hasUsual: Boolean): String = when {
    !hasUsual -> "–"
    lead == null -> "None"
    lead == 0 -> "On the day"
    lead == 1 -> "1 day"
    else -> "$lead days"
}

// ── Shared pieces ────────────────────────────────────────────────────────────────────────────────

@Composable
private fun IllnessPanel(title: String?, trailing: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = NoopType.overline, color = Palette.textTertiary, modifier = Modifier.weight(1f))
                if (trailing != null) Text(trailing, style = NoopType.caption, color = Palette.textTertiary, maxLines = 1)
            }
        }
        content()
    }
}

@Composable
private fun PillButton(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    height: Int = 52,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(height.dp)
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(
                when {
                    !enabled -> Palette.surfaceInset
                    primary -> Palette.statusWarning
                    else -> Palette.surfaceInset
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = NoopType.headline, maxLines = 1, softWrap = false,
            color = when {
                !enabled -> Palette.textTertiary
                primary -> Palette.surfaceBase
                else -> Palette.textPrimary
            },
        )
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = NoopType.subhead,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        softWrap = false,
        color = if (selected) Palette.surfaceBase else Palette.textPrimary,
        modifier = Modifier
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(if (selected) Palette.textPrimary else Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun ReadingChip(text: String) {
    Text(
        text, style = NoopType.caption, fontWeight = FontWeight.SemiBold, color = Palette.textPrimary,
        maxLines = 1, softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

private fun pickDay(context: android.content.Context, current: Long, max: Long, onPicked: (Long) -> Unit) {
    val d = LocalDate.ofEpochDay(current)
    DatePickerDialog(
        context,
        { _, y, m, day -> onPicked(LocalDate.of(y, m + 1, day).toEpochDay()) },
        d.year, d.monthValue - 1, d.dayOfMonth,
    ).apply {
        datePicker.maxDate = Calendar.getInstance().apply {
            val md = LocalDate.ofEpochDay(max)
            clear(); set(md.year, md.monthValue - 1, md.dayOfMonth, 23, 59)
        }.timeInMillis
    }.show()
}

// ── Log ──────────────────────────────────────────────────────────────────────────────────────────

/**
 * Log or edit an illness.
 * @param editing the stored illness being edited, or null for a new one.
 * @param past a new illness that is already over, so it asks for both dates.
 */
@Composable
internal fun SickLogSheet(
    state: IllnessState,
    editing: IllnessStore.Stored?,
    past: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { IllnessStore.get(context) }
    var symptoms by remember { mutableStateOf(editing?.symptoms?.toSet() ?: emptySet()) }
    var start by remember { mutableStateOf(editing?.start ?: if (past) state.today - 7 else state.today) }
    var end by remember { mutableStateOf(editing?.end ?: if (past) state.today - 3 else null) }
    val showEnd = past || editing != null

    // What the run-up looked like for the chosen day, against the other logged illnesses.
    val preview = remember(start, end, state) {
        val others = state.episodes.filter { it.id != editing?.id }.map { it.episode }
        val episode = IllnessPattern.Episode(start, end)
        IllnessPattern.analyse(state.days, episode, others + episode)
    }
    val valid = symptoms.isNotEmpty() && start <= state.today && (end == null || (end ?: 0L) >= start)

    Box(Modifier.fillMaxSize().background(Palette.surfaceBase).navigationBarsPadding()) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (editing != null || past) "Illness" else "Not well",
                    style = NoopType.title1, color = Palette.textPrimary, modifier = Modifier.weight(1f),
                )
                Text(
                    "Close", style = NoopType.subhead, color = Palette.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(Metrics.cornerPill))
                        .background(Palette.surfaceRaised)
                        .clickable(onClick = onClose)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("WHAT", style = NoopType.overline, color = Palette.textTertiary)
                    ILLNESS_SYMPTOMS.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { name ->
                                val on = name in symptoms
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(60.dp)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(if (on) Palette.statusWarning else Palette.surfaceRaised)
                                        .clickable { symptoms = if (on) symptoms - name else symptoms + name },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        name, style = NoopType.headline, maxLines = 1,
                                        color = if (on) Palette.surfaceBase else Palette.textPrimary,
                                    )
                                }
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("STARTED", style = NoopType.overline, color = Palette.textTertiary)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Chip("Today", start == state.today) { start = state.today }
                        Chip("Yesterday", start == state.today - 1) { start = state.today - 1 }
                        Chip("2 days ago", start == state.today - 2) { start = state.today - 2 }
                        val other = start < state.today - 2
                        Chip(if (other) dayText(start, "d MMM") else "Pick a day", other) {
                            pickDay(context, start, state.today) { start = it }
                        }
                    }
                }

                if (showEnd) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("ENDED", style = NoopType.overline, color = Palette.textTertiary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Chip("Still unwell", end == null) { end = null }
                            Chip(end?.let { dayText(it, "d MMM") } ?: "Pick a day", end != null) {
                                pickDay(context, end ?: state.today, state.today) { end = it }
                            }
                        }
                    }
                }

                IllnessPanel("THE 7 DAYS BEFORE", "vs your usual") {
                    if (preview.usual.isEmpty()) {
                        Text("Not enough history yet", style = NoopType.subhead, color = Palette.textSecondary)
                    } else {
                        val lead = preview.leadDays
                        // Each signal at its furthest from usual inside the run-up (or on the day itself).
                        val window = preview.days.filter { it.lag in -(lead ?: 0)..0 }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Signal.values().forEach { s ->
                                val r = window.mapNotNull { it.readings[s] }.maxByOrNull { it.z }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        r?.let { deltaText(s, it.delta) } ?: "–",
                                        style = NoopType.number(20f, FontWeight.Bold),
                                        color = if (r != null) zColor(r.z) else Palette.textTertiary,
                                        maxLines = 1, softWrap = false,
                                    )
                                    Text(
                                        signalShort(s).uppercase(Locale.getDefault()), style = NoopType.overline,
                                        color = Palette.textTertiary, maxLines = 1, softWrap = false,
                                    )
                                }
                            }
                        }
                        val mover = preview.firstMover
                        Text(
                            when {
                                lead == null -> "No early sign"
                                lead == 0 -> "Showed up on the day"
                                mover != null -> "${signalName(mover)} moved first, " + (if (lead == 1) "1 day" else "$lead days") + " before"
                                else -> (if (lead == 1) "1 day" else "$lead days") + " of warning"
                            },
                            style = NoopType.subhead, color = Palette.textSecondary,
                        )
                    }
                }
            }

            if (editing != null) {
                Text(
                    "Delete",
                    style = NoopType.subhead, color = Palette.statusCritical, textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            store.delete(editing.id)
                            IllnessBus.version++
                            onClose()
                        }
                        .padding(vertical = 8.dp),
                )
            }
            PillButton(
                label = if (editing != null || past) "Save" else "Start tracking",
                primary = true, height = 64, enabled = valid, modifier = Modifier.fillMaxWidth(),
            ) {
                if (editing != null) store.update(editing.id, start, end, symptoms.toList())
                else store.add(start, end, symptoms.toList())
                IllnessBus.version++
                onClose()
            }
        }
    }
}

// ── Today ────────────────────────────────────────────────────────────────────────────────────────

/** The "strained" flags inside the app's general early-warning sentence, as short chips. */
private fun generalFlags(alert: String): List<String> =
    alert.substringAfter(" - ", "").substringBefore(". Consider").split(", ")
        .map { it.trim().replaceFirstChar { c -> c.uppercase() } }.filter { it.isNotEmpty() }

/**
 * What Today shows about illness, in order of priority: the illness in progress, else an early sign
 * (from the wearer's own logged illnesses, or the app's general check), else nothing.
 */
@Composable
internal fun IllnessTodayBlock(viewModel: AppViewModel, onOpenIllness: () -> Unit) {
    val context = LocalContext.current
    val state = rememberIllnessState(viewModel) ?: return
    val liveAlert by viewModel.healthAlert.collectAsStateWithLifecycle()
    // Automated screenshots only: a made-up alert, so the card has something to draw.
    val general = if (ScreenshotHook.route == "today_sign") {
        "Your body looks strained - resting HR +6 bpm, HRV −22%. Consider taking it easy."
    } else {
        liveAlert
    }
    val store = remember { IllnessStore.get(context) }
    var logging by remember { mutableStateOf(false) }

    if (logging) {
        Dialog(onDismissRequest = { logging = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            SickLogSheet(state = state, editing = null, past = false, onClose = { logging = false })
        }
    }

    val open = state.open
    if (open != null) {
        val day = (state.today - open.start + 1).coerceAtLeast(1)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Metrics.cardRadius))
                .background(Palette.surfaceRaised)
                .clickable(onClick = onOpenIllness)
                .padding(Metrics.cardPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("NOT WELL · DAY $day", style = NoopType.overline, color = Palette.statusWarning, modifier = Modifier.weight(1f))
                if (state.backToNormal) Text("Back to normal?", style = NoopType.caption, color = Palette.textSecondary)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    open.symptoms.joinToString(" · ").ifEmpty { "Unwell" },
                    style = NoopType.title2, color = Palette.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                PillButton("Better", primary = state.backToNormal, modifier = Modifier.width(120.dp), height = 48) {
                    // Feeling better today means yesterday was the last sick day.
                    store.update(open.id, open.start, max(open.start, state.today - 1), open.symptoms)
                    IllnessBus.version++
                }
            }
        }
        return
    }

    if (state.dismissed) return
    val match = state.match
    val personal = state.showPersonalSign && match != null
    val flags = general?.let { generalFlags(it) }.orEmpty()
    if (!personal && flags.isEmpty()) return
    val kind = if (personal) "personal" else "general"
    LaunchedEffect(state.today, kind) { withContext(Dispatchers.IO) { store.recordSign(state.today, kind) } }

    val amber = Palette.statusWarning
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Metrics.cardRadius))
            .background(Palette.surfaceRaised)
            .border(1.dp, amber.copy(alpha = 0.45f), RoundedCornerShape(Metrics.cardRadius))
            .padding(Metrics.cardPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("EARLY SIGN", style = NoopType.overline, color = amber, modifier = Modifier.weight(1f))
            if (personal && match != null) {
                Text("matches ${match.matched.size} of ${match.comparable}", style = NoopType.caption, color = Palette.textSecondary)
            }
        }
        val headline = if (personal && match != null) {
            val best = match.matched.first().episode
            val stored = state.episodes.firstOrNull { it.start == best.start }
            val what = stored?.symptoms?.firstOrNull()?.lowercase(Locale.getDefault()) ?: "illness"
            "Looks like the run-up to your $what in ${dayText(best.start, "MMMM")}"
        } else {
            "Your body looks strained"
        }
        Text(headline, style = NoopType.title2, color = Palette.textPrimary)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (personal && match != null) {
                match.readings.forEach { (s, r) -> ReadingChip("${signalName(s)} ${deltaText(s, r.delta)}") }
                if (match.hardDayBefore) ReadingChip("Hard day yesterday")
            } else {
                flags.forEach { ReadingChip(it) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("I feel fine", primary = false, modifier = Modifier.weight(1f), height = 48) {
                store.answerSign(state.today, kind, "fine")
                IllnessBus.version++
            }
            PillButton("Not well", primary = true, modifier = Modifier.weight(1f), height = 48) {
                store.answerSign(state.today, kind, "sick")
                logging = true
            }
        }
    }

    // Plain rest advice. Nothing here is treatment.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Metrics.cardRadius))
            .background(Palette.surfaceRaised)
            .padding(Metrics.cardPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("TONIGHT", style = NoopType.overline, color = Palette.textTertiary)
        listOf("Sleep" to "Early night", "Training" to "Easy or none", "Alcohol" to "Skip").forEach { (k, v) ->
            Row(Modifier.fillMaxWidth()) {
                Text(k, style = NoopType.body, color = Palette.textSecondary, modifier = Modifier.weight(1f))
                Text(v, style = NoopType.headline, color = Palette.textPrimary)
            }
        }
    }
}

// ── Illness screen ───────────────────────────────────────────────────────────────────────────────

@Composable
internal fun IllnessScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val store = remember { IllnessStore.get(context) }
    // Automated screenshots only: two made-up illnesses, so the screen has something to draw.
    LaunchedEffect(Unit) {
        if (ScreenshotHook.route != null && store.episodes().isEmpty()) {
            val t = LocalDate.now().toEpochDay()
            store.add(t - 34, t - 30, listOf("Cold", "Cough"))
            store.add(t - 80, t - 77, listOf("Fever"))
            IllnessBus.version++
        }
    }
    val state = rememberIllnessState(viewModel)
    var sheet by remember { mutableStateOf<Triple<IllnessStore.Stored?, Boolean, Int>?>(null) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = try {
                context.contentResolver.openOutputStream(uri)?.use { it.write(store.exportJson().toByteArray()) } != null
            } catch (_: Throwable) {
                false
            }
            Toast.makeText(context, if (ok) "Exported" else "Export failed", Toast.LENGTH_SHORT).show()
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val n = try {
                context.contentResolver.openInputStream(uri)?.use { store.importJson(it.readBytes().decodeToString()) }
            } catch (_: Throwable) {
                null
            }
            IllnessBus.version++
            Toast.makeText(context, if (n != null) "Imported $n" else "Not an illness export", Toast.LENGTH_SHORT).show()
        }
    }

    val s = state
    if (s != null) {
        sheet?.let { (editing, past, _) ->
            Dialog(onDismissRequest = { sheet = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                SickLogSheet(state = s, editing = editing, past = past, onClose = { sheet = null })
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Palette.surfaceBase)) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Illness", style = NoopType.title1, color = Palette.textPrimary)
                if (s != null) {
                    Text(
                        if (s.episodes.isEmpty()) "Nothing logged" else "${s.episodes.size} logged",
                        style = NoopType.subhead, color = Palette.textSecondary,
                    )
                }
            }
            if (s == null) return@Column

            val open = s.open
            if (open != null) {
                IllnessPanel("NOT WELL · DAY ${(s.today - open.start + 1).coerceAtLeast(1)}", if (s.backToNormal) "Back to normal?" else null) {
                    Text(open.symptoms.joinToString(" · ").ifEmpty { "Unwell" }, style = NoopType.title2, color = Palette.textPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Edit", primary = false, modifier = Modifier.weight(1f), height = 48) { sheet = Triple(open, false, 0) }
                        PillButton("Better", primary = true, modifier = Modifier.weight(1f), height = 48) {
                            store.update(open.id, open.start, max(open.start, s.today - 1), open.symptoms)
                            IllnessBus.version++
                        }
                    }
                }
            }

            val analyses = s.analyses.map { it.second }.filter { it.usual.isNotEmpty() }
            if (analyses.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SummaryTile("FIRST SIGN", leadText(s.summary.leadDays, true), if ((s.summary.leadDays ?: 0) > 0) "before" else "")
                    SummaryTile("MOVES FIRST", s.summary.firstMover?.let { signalShort(it) } ?: "–", "")
                    SummaryTile("LASTS", s.summary.lastsDays?.let { if (it == 1) "1 day" else "$it days" } ?: "–", "typical")
                }

                IllnessPanel("BEFORE YOU GET SICK", "7 days before → 3 after") {
                    val colors = listOf(Palette.statusCritical, Palette.restColor, Palette.statusWarning, Palette.effortColor)
                    Signal.values().forEachIndexed { i, sig ->
                        val course = IllnessPattern.typicalCourse(analyses, sig)
                        val onDay = analyses.mapNotNull { a -> a.days.firstOrNull { it.lag == 0 }?.readings?.get(sig)?.delta }.sorted()
                        CourseLane(
                            name = signalName(sig), color = colors[i], points = course, down = !sig.up,
                            value = if (onDay.isEmpty()) "–" else deltaText(sig, onDay[(onDay.size - 1) / 2]),
                        )
                    }
                    val sleep = IllnessPattern.typicalSleep(analyses)
                    if (sleep.size >= 2) {
                        val scale = sleep.maxOf { abs(it.second) }.coerceAtLeast(30.0)
                        val at0 = sleep.firstOrNull { it.first == 0 }?.second
                        CourseLane(
                            // Drawn on the same axis as the others: a line that dips is less sleep.
                            name = "Sleep", color = Palette.accent, points = sleep.map { it.first to (-it.second / scale * 3.0) }, down = true,
                            value = at0?.let { String.format(Locale.US, "%+dm", it.roundToInt()).replace('-', '−') } ?: "–",
                        )
                    }
                }
            }

            if (s.signsShown > 0) {
                Text(
                    "Early signs: ${s.signsShown} shown · ${s.signsRight} right",
                    style = NoopType.caption, color = Palette.textTertiary,
                )
            }

            if (s.episodes.isNotEmpty()) {
                IllnessPanel("LOGGED") {
                    s.analyses.sortedByDescending { it.first.start }.forEach { (e, a) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { sheet = Triple(e, false, 0) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    e.symptoms.joinToString(" · ").ifEmpty { "Unwell" }, style = NoopType.headline,
                                    color = Palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                val length = e.end?.let { (it - e.start + 1).toInt() }
                                Text(
                                    dayText(e.start) + " · " + when (length) {
                                        null -> "ongoing"
                                        1 -> "1 day"
                                        else -> "$length days"
                                    },
                                    style = NoopType.caption, color = Palette.textSecondary, maxLines = 1,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    leadText(a.leadDays, a.usual.isNotEmpty()), style = NoopType.number(16f, FontWeight.Bold),
                                    color = Palette.textPrimary, maxLines = 1,
                                )
                                Text("FIRST SIGN", style = NoopType.overline, color = Palette.textTertiary, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            if (open == null) {
                PillButton("Not well", primary = true, height = 64, modifier = Modifier.fillMaxWidth()) { sheet = Triple(null, false, 0) }
            }
            PillButton("Add a past illness", primary = false, height = 56, modifier = Modifier.fillMaxWidth()) { sheet = Triple(null, true, 0) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                Text(
                    "Export", style = NoopType.subhead, color = Palette.textSecondary,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { exporter.launch("noop-illness.json") }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
                Text(
                    "Import", style = NoopType.subhead, color = Palette.textSecondary,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { importer.launch(arrayOf("application/json", "*/*")) }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun RowScope.SummaryTile(label: String, value: String, note: String) {
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = NoopType.overline, color = Palette.textTertiary, maxLines = 1, softWrap = false)
        Text(value, style = NoopType.number(22f, FontWeight.Bold), color = Palette.textPrimary, maxLines = 1, softWrap = false)
        if (note.isNotEmpty()) Text(note, style = NoopType.caption, color = Palette.textTertiary, maxLines = 1)
    }
}

/**
 * One signal across the days around falling sick: lag -7 on the left, +3 on the right, a vertical mark
 * on the day the wearer felt sick. [points] are in spreads, positive = illness-ward; [down] draws that
 * direction downward (HRV and sleep fall when unwell).
 */
@Composable
private fun CourseLane(name: String, color: Color, points: List<Pair<Int, Double>>, down: Boolean, value: String) {
    val track = Palette.hairlineStrong
    val mark = Palette.statusWarning
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(name, style = NoopType.caption, fontWeight = FontWeight.SemiBold, color = Palette.textSecondary, maxLines = 1, modifier = Modifier.width(78.dp))
        Canvas(Modifier.weight(1f).height(34.dp)) {
            val span = (IllnessPattern.LOOKBACK_DAYS + 3).toFloat()
            fun x(lag: Int) = size.width * (lag + IllnessPattern.LOOKBACK_DAYS) / span
            val rest = if (down) size.height * 0.22f else size.height * 0.78f
            val reach = size.height * 0.62f
            val top = points.maxOfOrNull { abs(it.second) }?.coerceAtLeast(3.0) ?: 3.0
            fun y(z: Double): Float {
                val f = (z / top).toFloat().coerceIn(-0.35f, 1f)
                return if (down) rest + reach * f else rest - reach * f
            }
            drawLine(track, Offset(0f, rest), Offset(size.width, rest), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 10f)))
            drawLine(mark, Offset(x(0), 0f), Offset(x(0), size.height), strokeWidth = 1.5.dp.toPx())
            if (points.size >= 2) {
                val path = Path()
                points.forEachIndexed { i, (lag, z) -> if (i == 0) path.moveTo(x(lag), y(z)) else path.lineTo(x(lag), y(z)) }
                drawPath(path, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Text(
            value, style = NoopType.number(15f, FontWeight.Bold), color = color, maxLines = 1, softWrap = false,
            textAlign = TextAlign.End, modifier = Modifier.width(52.dp),
        )
    }
}
