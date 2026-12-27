package com.noop.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noop.analytics.Sport
import com.noop.analytics.WorkoutSport
import com.noop.data.HrBucket
import com.noop.data.WorkoutRow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// The two ways an activity begins: Start (track it now) and Add (it already happened).
// Both pick the sport from the same grid of tiles.

@Composable
private fun SheetFrame(content: @Composable (wide: Boolean) -> Unit) {
    val glow = Palette.accent
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.surfaceBase)
            .drawBehind {
                val center = Offset(size.width / 2f, 0f)
                val radius = maxOf(size.width, size.height) * 0.6f
                drawCircle(
                    brush = Brush.radialGradient(listOf(glow.copy(alpha = 0.14f), Color.Transparent), center, radius),
                    radius = radius, center = center,
                )
            }
            .navigationBarsPadding(),
    ) {
        val wide = maxWidth >= 600.dp
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 24.dp)) {
                content(wide)
            }
        }
    }
}

@Composable
private fun SheetHeader(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = NoopType.title1, color = Palette.textPrimary, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier.size(44.dp).clip(CircleShape).background(Palette.surfaceRaised).clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Close, contentDescription = "Close", tint = Palette.textSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SheetLabel(text: String) {
    Text(text, style = NoopType.overline, color = Palette.textTertiary)
}

@Composable
private fun SearchPill(query: String, onChange: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = Palette.textTertiary, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text("Search", style = NoopType.body, color = Palette.textTertiary)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = NoopType.body.copy(color = Palette.textPrimary),
                cursorBrush = SolidColor(Palette.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SportTile(sport: Sport, selected: Boolean, onPick: () -> Unit) {
    val fg = if (selected) Palette.surfaceBase else Palette.textPrimary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(if (selected) Palette.accent else Palette.surfaceRaised)
            .clickable(onClick = onPick)
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Icon(sportIcon(sport.name), contentDescription = null, tint = fg, modifier = Modifier.size(26.dp))
        Text(
            sport.name, style = NoopType.subhead, fontWeight = FontWeight.SemiBold, color = fg,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SportChip(sport: Sport, selected: Boolean, onPick: () -> Unit) {
    val fg = if (selected) Palette.surfaceBase else Palette.textPrimary
    Row(
        modifier = Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(if (selected) Palette.accent else Palette.surfaceRaised)
            .clickable(onClick = onPick)
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(sportIcon(sport.name), contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(sport.name, style = NoopType.subhead, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
    }
}

/** Search, recent chips, then every sport as a tile. Fills the height it is given. */
@Composable
private fun SportPicker(
    selected: Sport?,
    onPick: (Sport) -> Unit,
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val all = remember(query) { WorkoutSport.all.filter { it.name.contains(query, ignoreCase = true) } }
    val recents = remember(query) {
        if (query.isNotBlank()) emptyList()
        else RecentSportsPrefs.recent(context)
            .mapNotNull { n -> WorkoutSport.all.firstOrNull { it.name.equals(n, ignoreCase = true) } }
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SearchPill(query) { query = it }
        LazyVerticalGrid(
            columns = GridCells.Fixed(if (wide) 5 else 3),
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (recents.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SheetLabel("RECENT")
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            recents.forEach { sp -> SportChip(sp, sp == selected) { onPick(sp) } }
                        }
                        SheetLabel("ALL")
                    }
                }
            }
            items(all) { sp -> SportTile(sp, sp == selected) { onPick(sp) } }
        }
    }
}

@Composable
private fun SheetButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(if (enabled) Palette.accent else Palette.surfaceInset)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = NoopType.title2,
            color = if (enabled) Palette.surfaceBase else Palette.textTertiary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

// ── Start ────────────────────────────────────────────────────────────────────────────────────────

/**
 * Pick a sport and go. There is no route switch: an outdoor distance sport records its route when
 * location is available and simply goes without when it is not.
 */
@Composable
internal fun StartActivityScreen(
    selected: Sport,
    onSelect: (Sport) -> Unit,
    onStart: () -> Unit,
    onClose: () -> Unit,
) {
    SheetFrame { wide ->
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SheetHeader("Start", onClose)
            SportPicker(selected = selected, onPick = onSelect, wide = wide, modifier = Modifier.fillMaxWidth().weight(1f))
            SheetButton("Start ${selected.name}", enabled = true, onClick = onStart)
        }
    }
}

// ── Add ──────────────────────────────────────────────────────────────────────────────────────────

/**
 * Add an activity that already happened: what, which day, from when to when. Duration follows from
 * the two times. Heart rate, Strain and calories are not typed in; saving scores the activity from
 * the heart rate the strap recorded in that window.
 */
@Composable
internal fun AddActivityScreen(
    vm: AppViewModel,
    onClose: () -> Unit,
    onSave: (row: WorkoutRow, replacing: WorkoutRow?) -> Unit,
) {
    val context = LocalContext.current
    var sport by remember {
        mutableStateOf(
            RecentSportsPrefs.recent(context)
                .firstNotNullOfOrNull { n -> WorkoutSport.all.firstOrNull { it.name.equals(n, ignoreCase = true) } },
        )
    }
    val nowMs = remember { System.currentTimeMillis() / 60_000L * 60_000L }
    var endMs by remember { mutableLongStateOf(nowMs) }
    var startMs by remember { mutableLongStateOf(nowMs - 45L * 60_000L) }

    fun dayStart(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val today = dayStart(System.currentTimeMillis())
    val chosenDay = dayStart(startMs)

    /** Move both times to another day, keeping the clock times. */
    fun moveToDay(day: Long) {
        val shift = day - chosenDay
        startMs += shift
        endMs += shift
    }
    /** Set a clock time on the chosen day; an end at or before the start means it ran past midnight. */
    fun setTime(isStart: Boolean, hour: Int, minute: Int) {
        val t = Calendar.getInstance().apply {
            timeInMillis = chosenDay
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
        }.timeInMillis
        if (isStart) {
            val length = endMs - startMs
            startMs = t
            if (endMs <= startMs) endMs = startMs + length.coerceAtLeast(60_000L)
        } else {
            endMs = if (t <= startMs) t + 24L * 3_600_000L else t
        }
    }
    fun pickTime(isStart: Boolean) {
        val c = Calendar.getInstance().apply { timeInMillis = if (isStart) startMs else endMs }
        TimePickerDialog(
            context, { _, h, m -> setTime(isStart, h, m) },
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), false,
        ).show()
    }
    fun pickDay() {
        val c = Calendar.getInstance().apply { timeInMillis = chosenDay }
        DatePickerDialog(
            context,
            { _, y, mo, d ->
                moveToDay(Calendar.getInstance().apply { clear(); set(y, mo, d) }.timeInMillis)
            },
            c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH),
        ).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
    }

    val picked = sport
    val row = remember(picked, startMs, endMs) {
        if (picked == null) null else WorkoutEditing.buildManualRowFromSpan(
            // A manual workout lives under the strap source, where live-tracked sessions land.
            deviceId = "my-whoop",
            startSeconds = startMs / 1000L,
            endSeconds = endMs / 1000L,
            sport = picked.name,
            avgHr = null,
            energyKcal = null,
        )
    }
    val minutes = ((endMs - startMs) / 60_000L).toInt()
    val length = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "$minutes min"

    // What the strap recorded in that window, so it is clear what the activity will be scored from.
    val recorded by produceState(initialValue = emptyList<HrBucket>(), startMs, endMs) {
        value = try {
            if (endMs > startMs) vm.workoutHrBuckets(startMs / 1000L, endMs / 1000L) else emptyList()
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            emptyList()
        }
    }

    SheetFrame { wide ->
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SheetHeader("Add", onClose)
            SportPicker(selected = picked, onPick = { sport = it }, wide = wide, modifier = Modifier.fillMaxWidth().weight(1f))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DayChip("Today", chosenDay == today) { moveToDay(today) }
                    DayChip("Yesterday", chosenDay == today - 86_400_000L) { moveToDay(today - 86_400_000L) }
                    val other = chosenDay != today && chosenDay != today - 86_400_000L
                    DayChip(
                        if (other) SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(chosenDay)) else "Pick a day",
                        other,
                    ) { pickDay() }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TimeTile("START", startMs) { pickTime(true) }
                    TimeTile("END", endMs) { pickTime(false) }
                }
            }

            if (recorded.size >= 2) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Palette.surfaceRaised)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("FROM YOUR STRAP", style = NoopType.overline, color = Palette.textTertiary, modifier = Modifier.weight(1f))
                        Text(
                            "${recorded.map { it.avgBpm }.average().roundToInt()} avg · ${recorded.maxOf { it.maxBpm }.roundToInt()} peak",
                            style = NoopType.caption, color = Palette.textSecondary,
                        )
                    }
                    LineChart(
                        values = recorded.map { it.avgBpm },
                        modifier = Modifier.fillMaxWidth().height(if (wide) 72.dp else 48.dp),
                        color = Palette.statusWarning,
                        fill = false,
                    )
                }
            }

            SheetButton(
                label = if (picked == null) "Pick an activity" else if (row == null) "Check the times" else "Add ${picked.name} · $length",
                enabled = row != null,
            ) { row?.let { onSave(it, null) } }
        }
    }
}

@Composable
private fun DayChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = NoopType.subhead,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) Palette.surfaceBase else Palette.textPrimary,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(if (selected) Palette.textPrimary else Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
    )
}

@Composable
private fun RowScope.TimeTile(label: String, ms: Long, onClick: () -> Unit) {
    val clock = remember(ms) { SimpleDateFormat("h:mm", Locale.getDefault()).format(Date(ms)) }
    val half = remember(ms) { SimpleDateFormat("a", Locale.getDefault()).format(Date(ms)).uppercase(Locale.getDefault()) }
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(22.dp))
            .background(Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SheetLabel(label)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(clock, style = NoopType.number(36f, FontWeight.Bold), color = Palette.textPrimary, maxLines = 1)
            Text(half, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.padding(bottom = 5.dp))
        }
    }
}
