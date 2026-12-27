package com.noop.ui

import android.Manifest
import android.content.Context
import android.location.Geocoder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noop.analytics.DaytimeStress
import com.noop.analytics.lab.ShortStress
import com.noop.analytics.lab.StayPoints
import com.noop.places.PlaceStore
import com.noop.places.PlaceTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Places: where the day was spent, and how heart rate and stress ran in each area.
//
// A place is somewhere the phone stayed put (StayPoints decides what counts; a drive or a traffic jam
// does not). Places that resolve to the same locality name are shown as one area. Heart rate and
// stress come from the same three-minute series the Today card uses.

internal data class PlaceVisit(val startTs: Long, val endTs: Long, val avgHr: Double?, val stress: Double?)

internal data class PlaceSummary(
    val id: Int,
    val lat: Double,
    val lon: Double,
    val name: String,
    /** Centres of the spots merged into this area; a rename is written to each. */
    val members: List<Pair<Double, Double>>,
    val totalS: Long,
    val days: Int,
    val avgHr: Double?,
    val stress: Double?,
    val low: Int,
    val mid: Int,
    val high: Int,
    /** Mean stress by hour of day (0–23) while here. */
    val hourly: List<Pair<Int, Double>>,
    val visits: List<PlaceVisit>,
)

internal data class PlacesModel(
    val places: List<PlaceSummary>,
    /** Waking-hours averages across the whole range, for "vs usual". */
    val usualHr: Double?,
    val usualStress: Double?,
    val lastFix: Pair<Double, Double>?,
)

private fun summarise(
    id: Int,
    name: String,
    parts: List<StayPoints.Place>,
    points: List<ShortStress.Point>,
    zone: ZoneId,
): PlaceSummary {
    val stays = parts.flatMap { it.stays }.sortedBy { it.startTs }
    val weight = parts.sumOf { it.totalS.toDouble().coerceAtLeast(1.0) }
    val lat = parts.sumOf { it.lat * it.totalS.toDouble().coerceAtLeast(1.0) } / weight
    val lon = parts.sumOf { it.lon * it.totalS.toDouble().coerceAtLeast(1.0) } / weight
    val here = ArrayList<ShortStress.Point>()
    val visits = stays.map { s ->
        val pts = points.filter { it.ts > s.startTs && it.ts <= s.endTs }
        here.addAll(pts)
        PlaceVisit(
            startTs = s.startTs, endTs = s.endTs,
            avgHr = pts.mapNotNull { it.meanHr }.takeIf { it.isNotEmpty() }?.average(),
            stress = pts.mapNotNull { it.level }.takeIf { it.isNotEmpty() }?.average(),
        )
    }
    val levels = here.mapNotNull { it.level }
    val hourly = here
        .filter { it.level != null }
        .groupBy { Instant.ofEpochSecond(it.ts).atZone(zone).hour }
        .map { (hour, pts) -> hour to pts.mapNotNull { it.level }.average() }
        .sortedBy { it.first }
    return PlaceSummary(
        id = id, lat = lat, lon = lon, name = name,
        members = parts.map { it.lat to it.lon },
        totalS = stays.sumOf { it.durationS },
        days = stays.map { Instant.ofEpochSecond(it.startTs).atZone(zone).toLocalDate() }.distinct().size,
        avgHr = here.mapNotNull { it.meanHr }.takeIf { it.isNotEmpty() }?.average(),
        stress = levels.takeIf { it.isNotEmpty() }?.average(),
        low = levels.count { it < 1.0 },
        mid = levels.count { it >= 1.0 && it < DaytimeStress.highBandFloor },
        high = levels.count { it >= DaytimeStress.highBandFloor },
        hourly = hourly,
        visits = visits.sortedByDescending { it.startTs },
    )
}

internal suspend fun loadPlaces(vm: AppViewModel, context: Context, days: Int): PlacesModel =
    withContext(Dispatchers.Default) {
        val zone = ZoneId.systemDefault()
        val first = LocalDate.now(zone).minusDays((days - 1).toLong())
        val from = first.atStartOfDay(zone).toEpochSecond()
        val now = System.currentTimeMillis() / 1000L
        val store = PlaceStore.get(context)
        val clusters = StayPoints.places(StayPoints.stays(store.fixes(from, now)))
        val last = store.lastFix()?.let { it.lat to it.lon }
        if (clusters.isEmpty()) return@withContext PlacesModel(emptyList(), null, null, last)

        val points = ArrayList<ShortStress.Point>()
        val ref = try {
            StressHistory.reference(vm)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        if (ref != null) {
            for (d in 0 until days) {
                try {
                    points.addAll(StressHistory.day(vm, first.plusDays(d.toLong()), ref.first))
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
            }
        }
        points.sortBy { it.ts }

        // Spots that resolve to the same name are one area.
        val names = store.names()
        val groups = LinkedHashMap<String, MutableList<StayPoints.Place>>()
        for (c in clusters) {
            val name = names
                .map { it to StayPoints.distanceM(it.lat, it.lon, c.lat, c.lon) }
                .filter { it.second <= StayPoints.PLACE_RADIUS_M }
                .minByOrNull { it.second }?.first?.name
            groups.getOrPut(if (name.isNullOrBlank()) "\u0000${c.id}" else name) { ArrayList() }.add(c)
        }
        val summaries = groups.entries
            .map { (key, parts) -> summarise(parts.first().id, if (key.startsWith("\u0000")) "" else key, parts, points, zone) }
            .sortedByDescending { it.totalS }

        val waking = points.filter { Instant.ofEpochSecond(it.ts).atZone(zone).hour in 6..21 }
        PlacesModel(
            places = summaries,
            usualHr = waking.mapNotNull { it.meanHr }.takeIf { it.isNotEmpty() }?.average(),
            usualStress = waking.mapNotNull { it.level }.takeIf { it.isNotEmpty() }?.average(),
            lastFix = last,
        )
    }

/** Look up locality names for unnamed places. Returns true when at least one was stored. */
private suspend fun nameUnnamed(context: Context, places: List<PlaceSummary>): Boolean =
    withContext(Dispatchers.IO) {
        var stored = false
        val geocoder = try { Geocoder(context, Locale.getDefault()) } catch (_: Throwable) { return@withContext false }
        for (p in places.filter { it.name.isEmpty() }) {
            for ((lat, lon) in p.members) {
                val name = try {
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                        ?.let { it.subLocality ?: it.locality ?: it.subAdminArea ?: it.adminArea }
                } catch (_: Throwable) {
                    null
                }
                if (!name.isNullOrBlank()) {
                    PlaceStore.get(context).setName(lat, lon, name, custom = false)
                    stored = true
                }
            }
        }
        stored
    }

internal fun placeDuration(seconds: Long): String {
    val m = (seconds / 60L).toInt()
    return if (m >= 60) "${m / 60}h ${(m % 60).toString().padStart(2, '0')}m" else "${m}m"
}

@Composable
private fun placeColor(stress: Double?): Color = if (stress == null) Palette.textSecondary else stressBandColor(stress)

@Composable
internal fun PlacesScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val demo = ScreenshotHook.route != null
    val wide = LocalConfiguration.current.screenWidthDp >= 600

    var days by rememberSaveable { mutableIntStateOf(7) }
    var permTick by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    val hasLocation = remember(permTick) { demo || PlaceTracker.hasLocation(context) }
    val hasBackground = remember(permTick) { demo || PlaceTracker.hasBackground(context) }

    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        PlaceTracker.start(context)
        permTick++
    }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permTick++
    }
    // A grant made in system settings is noticed when the person comes back.
    LaunchedEffect(hasLocation, hasBackground) {
        while (!hasLocation || !hasBackground) {
            delay(2_000L)
            if (PlaceTracker.hasLocation(context) != hasLocation || PlaceTracker.hasBackground(context) != hasBackground) {
                PlaceTracker.start(context)
                permTick++
            }
        }
    }

    var model by remember { mutableStateOf<PlacesModel?>(null) }
    LaunchedEffect(days, reload, hasLocation) {
        if (!hasLocation) return@LaunchedEffect
        while (true) {
            val m = if (demo) demoPlaces() else try {
                loadPlaces(viewModel, context, days)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                PlacesModel(emptyList(), null, null, null)
            }
            model = m
            if (!demo && m.places.any { it.name.isEmpty() } && nameUnnamed(context, m.places)) {
                model = loadPlaces(viewModel, context, days)
            }
            delay(180_000L)
        }
    }

    var openId by rememberSaveable { mutableStateOf<Int?>(if (ScreenshotHook.route == "place_open") 1 else null) }
    val open = model?.places?.firstOrNull { it.id == openId }
    if (open != null) {
        Dialog(onDismissRequest = { openId = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            PlaceDetailScreen(
                place = open,
                model = model ?: PlacesModel(emptyList(), null, null, null),
                rangeLabel = when (days) { 1 -> "Today"; 7 -> "This week"; else -> "This month" },
                onRename = { name ->
                    val store = PlaceStore.get(context)
                    open.members.forEach { (lat, lon) -> store.setName(lat, lon, name, custom = true) }
                    reload++
                },
                onClose = { openId = null },
            )
        }
    }

    if (!hasLocation) {
        PlacesGate {
            val wanted = buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            askLocation.launch(wanted.toTypedArray())
        }
        return
    }

    val places = model?.places.orEmpty()
    val longest = places.maxOfOrNull { it.totalS }?.coerceAtLeast(1L) ?: 1L
    val markers = places.mapIndexed { i, p ->
        MapMarker(
            id = p.id, lat = p.lat, lon = p.lon,
            radiusDp = 9f + 24f * sqrt(p.totalS.toFloat() / longest),
            color = placeColor(p.stress),
            label = p.name.ifEmpty { "Place ${i + 1}" },
        )
    }
    val fallback = model?.lastFix ?: (28.6139 to 77.2090)

    val map: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            TileMap(
                markers = markers, selectedId = openId, onTap = { openId = it },
                fitKey = places.map { it.id } to days, modifier = Modifier.fillMaxSize(), fallback = fallback,
                padTop = 170.dp, padBottom = if (wide) 0.dp else 48.dp,
            )
            Box(
                Modifier.fillMaxWidth().height(170.dp)
                    .background(Brush.verticalGradient(listOf(Palette.surfaceBase, Color.Transparent))),
            )
            Column(
                modifier = Modifier.statusBarsPadding().padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Places", style = NoopType.title1, color = Palette.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RangeChip("Today", days == 1) { days = 1 }
                    RangeChip("Week", days == 7) { days = 7 }
                    RangeChip("Month", days == 30) { days = 30 }
                }
            }
        }
    }
    val list: @Composable (Modifier) -> Unit = { m ->
        Column(
            modifier = m.verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (!hasBackground) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Palette.surfaceInset)
                        .clickable {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Location: allow all the time", style = NoopType.subhead, color = Palette.textPrimary, modifier = Modifier.weight(1f))
                    Text("Allow", style = NoopType.headline, color = Palette.accent)
                }
            }
            when {
                model == null -> PlacesNote("Loading")
                places.isEmpty() -> PlacesNote("Nothing yet")
                else -> places.forEachIndexed { i, p ->
                    PlaceRow(p, p.name.ifEmpty { "Place ${i + 1}" }, selected = p.id == openId) { openId = p.id }
                }
            }
        }
    }

    if (wide) {
        Row(Modifier.fillMaxSize().background(Palette.surfaceBase)) {
            map(Modifier.weight(1f).fillMaxHeight())
            list(Modifier.weight(1.1f).fillMaxHeight().statusBarsPadding().background(Palette.surfaceBase))
        }
    } else {
        Box(Modifier.fillMaxSize().background(Palette.surfaceBase)) {
            map(Modifier.fillMaxWidth().fillMaxHeight(0.58f))
            list(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.46f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(Palette.surfaceRaised),
            )
        }
    }
}

@Composable
private fun PlacesGate(onAllow: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.surfaceBase).padding(28.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Places", style = NoopType.title1, color = Palette.textPrimary)
            Text(
                "Needs location and physical activity.",
                style = NoopType.body, color = Palette.textSecondary, textAlign = TextAlign.Center,
            )
            Box(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .height(60.dp)
                    .clip(RoundedCornerShape(Metrics.cornerPill))
                    .background(Palette.accent)
                    .clickable(onClick = onAllow),
                contentAlignment = Alignment.Center,
            ) {
                Text("Turn on", style = NoopType.headline, color = Palette.surfaceBase)
            }
        }
    }
}

@Composable
private fun PlacesNote(text: String) {
    Text(text, style = NoopType.subhead, color = Palette.textSecondary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp))
}

@Composable
private fun RangeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = NoopType.subhead,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) Palette.surfaceBase else Palette.textPrimary,
        modifier = Modifier
            .clip(RoundedCornerShape(Metrics.cornerPill))
            .background(if (selected) Palette.textPrimary else Palette.surfaceRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun PlaceRow(p: PlaceSummary, name: String, selected: Boolean, onClick: () -> Unit) {
    val color = placeColor(p.stress)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Palette.surfaceInset else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Column(Modifier.weight(1f)) {
            Text(name, style = NoopType.headline, color = Palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                placeDuration(p.totalS) + " · " + if (p.days == 1) "1 day" else "${p.days} days",
                style = NoopType.caption, color = Palette.textSecondary, maxLines = 1,
            )
        }
        RowFigure(p.avgHr?.roundToInt()?.toString() ?: "–", "BPM", Palette.textPrimary)
        RowFigure(p.stress?.let { String.format(Locale.US, "%.1f", it) } ?: "–", "STRESS", color)
    }
}

@Composable
private fun RowFigure(value: String, label: String, color: Color) {
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(52.dp)) {
        Text(value, style = NoopType.number(18f, FontWeight.Bold), color = color, maxLines = 1)
        Text(label, style = NoopType.overline, color = Palette.textTertiary, maxLines = 1, softWrap = false)
    }
}

// ── One area ─────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun PlaceDetailScreen(
    place: PlaceSummary,
    model: PlacesModel,
    rangeLabel: String,
    onRename: (String) -> Unit,
    onClose: () -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    val name = place.name.ifEmpty { "Place" }
    val color = placeColor(place.stress)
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
                Column(Modifier.weight(1f).clickable { renaming = true }) {
                    Text(name, style = NoopType.title1, color = Palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        rangeLabel + " · " + if (place.days == 1) "1 day" else "${place.days} days",
                        style = NoopType.subhead, color = Palette.textSecondary,
                    )
                }
                Text(
                    "Close", style = NoopType.subhead, color = Palette.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(Metrics.cornerPill))
                        .background(Palette.surfaceRaised)
                        .clickable(onClick = onClose)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Ten hours and up as a decimal, so the figure fits its tile.
                DetailTile(
                    "TIME",
                    if (place.totalS >= 36_000L) String.format(Locale.US, "%.1f h", place.totalS / 3600.0) else placeDuration(place.totalS),
                    Palette.textPrimary, null,
                )
                DetailTile(
                    "AVG HR", place.avgHr?.roundToInt()?.toString() ?: "–", Palette.textPrimary,
                    delta(place.avgHr, model.usualHr) { String.format(Locale.US, "%+d vs usual", it.roundToInt()) },
                )
                DetailTile(
                    "STRESS", place.stress?.let { String.format(Locale.US, "%.1f", it) } ?: "–", color,
                    delta(place.stress, model.usualStress) { String.format(Locale.US, "%+.1f vs usual", it) },
                )
            }

            val total = place.low + place.mid + place.high
            if (total > 0) {
                DetailPanel("STRESS HERE") {
                    Row(
                        Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (place.low > 0) Box(Modifier.weight(place.low.toFloat()).fillMaxHeight().background(Palette.accent))
                        if (place.mid > 0) Box(Modifier.weight(place.mid.toFloat()).fillMaxHeight().background(Palette.stressColor))
                        if (place.high > 0) Box(Modifier.weight(place.high.toFloat()).fillMaxHeight().background(Palette.statusCritical))
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Share("Low", place.low, total)
                        Share("Medium", place.mid, total)
                        Share("High", place.high, total)
                    }
                }
            }

            if (place.hourly.size >= 3) {
                val peak = place.hourly.maxByOrNull { it.second }
                DetailPanel("A TYPICAL DAY HERE") {
                    LineChart(
                        values = place.hourly.map { it.second },
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                        color = Palette.stressColor,
                        fill = false,
                        selectionEnabled = true,
                        formatValue = { String.format(Locale.US, "%.1f", it) },
                        selectionLabels = place.hourly.map { hourName(it.first) },
                    )
                    if (peak != null) {
                        Text("Peaks around ${hourName(peak.first)}", style = NoopType.subhead, color = Palette.textSecondary)
                    }
                }
            }

            if (place.visits.isNotEmpty()) {
                val longest = place.visits.maxOf { it.endTs - it.startTs }.coerceAtLeast(1L)
                DetailPanel("VISITS") {
                    place.visits.take(30).forEach { v -> VisitRow(v, longest) }
                }
            }
        }
    }

    if (renaming) {
        var text by remember { mutableStateOf(place.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Name") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val t = text.trim()
                    if (t.isNotEmpty()) onRename(t)
                    renaming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
}

private fun delta(value: Double?, usual: Double?, format: (Double) -> String): String? =
    if (value == null || usual == null) null else format(value - usual)

private fun hourName(hour: Int): String {
    val h = if (hour % 12 == 0) 12 else hour % 12
    return "$h ${if (hour < 12) "am" else "pm"}"
}

@Composable
private fun RowScope.DetailTile(label: String, value: String, color: Color, note: String?) {
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = NoopType.overline, color = Palette.textSecondary, maxLines = 1, softWrap = false)
        Text(value, style = NoopType.number(24f, FontWeight.Bold), color = color, maxLines = 1, softWrap = false)
        if (note != null) Text(note, style = NoopType.caption, color = Palette.textTertiary, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun DetailPanel(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.surfaceRaised)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = NoopType.overline, color = Palette.textSecondary)
        content()
    }
}

@Composable
private fun RowScope.Share(label: String, count: Int, total: Int) {
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        Text("${(count * 100.0 / total).roundToInt()}%", style = NoopType.number(16f, FontWeight.Bold), color = Palette.textPrimary)
        Text(label, style = NoopType.caption, color = Palette.textSecondary)
    }
}

@Composable
private fun VisitRow(v: PlaceVisit, longest: Long) {
    val color = placeColor(v.stress)
    val day = remember(v.startTs) { SimpleDateFormat("EEE d", Locale.getDefault()).format(Date(v.startTs * 1000L)) }
    val span = remember(v.startTs, v.endTs) {
        val f = SimpleDateFormat("h:mm", Locale.getDefault())
        f.format(Date(v.startTs * 1000L)) + " – " + f.format(Date(v.endTs * 1000L))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(day, style = NoopType.caption, color = Palette.textSecondary, maxLines = 1, softWrap = false, modifier = Modifier.width(48.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(span, style = NoopType.caption, color = Palette.textPrimary, maxLines = 1, modifier = Modifier.weight(1f))
                Text(placeDuration(v.endTs - v.startTs), style = NoopType.caption, color = Palette.textSecondary, maxLines = 1)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(Palette.surfaceInset)) {
                Box(
                    Modifier
                        .fillMaxWidth(((v.endTs - v.startTs).toFloat() / longest).coerceIn(0.02f, 1f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(color),
                )
            }
        }
        Text(
            v.avgHr?.roundToInt()?.toString() ?: "–", style = NoopType.number(16f, FontWeight.Bold),
            color = Palette.textPrimary, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(34.dp),
        )
        Text(
            v.stress?.let { String.format(Locale.US, "%.1f", it) } ?: "–", style = NoopType.number(16f, FontWeight.Bold),
            color = color, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(34.dp),
        )
    }
}

// ── Demo data (automated screenshots only) ───────────────────────────────────────────────────────

private fun demoPlaces(): PlacesModel {
    val now = System.currentTimeMillis() / 1000L
    val day = 86_400L
    fun place(id: Int, name: String, lat: Double, lon: Double, hours: Double, days: Int, hr: Double, stress: Double): PlaceSummary {
        val each = (hours * 3600 / days).toLong()
        return PlaceSummary(
            id = id, lat = lat, lon = lon, name = name, members = listOf(lat to lon),
            totalS = (hours * 3600).toLong(), days = days, avgHr = hr, stress = stress,
            low = (30 * (2.4 - stress)).roundToInt().coerceAtLeast(2),
            mid = 40, high = (30 * stress).roundToInt(),
            hourly = (11..19).map { it to (stress - 0.5 + 0.9 * kotlin.math.sin((it - 10) / 3.2)) },
            visits = (0 until days).map { k ->
                PlaceVisit(now - (k + 1) * day, now - (k + 1) * day + each - k * 900L, hr + 2 - k, stress + 0.2 - 0.15 * k)
            },
        )
    }
    return PlacesModel(
        places = listOf(
            place(0, "Home", 28.5672, 77.2100, 71.2, 7, 66.0, 0.8),
            place(1, "Gandhi Nagar", 28.6606, 77.2674, 21.7, 5, 84.0, 1.9),
            place(2, "Chandni Chowk", 28.6562, 77.2301, 3.1, 2, 93.0, 2.3),
            place(3, "Lajpat Nagar", 28.5677, 77.2433, 1.8, 1, 74.0, 1.1),
        ),
        usualHr = 75.0, usualStress = 1.3, lastFix = 28.6139 to 77.2090,
    )
}
