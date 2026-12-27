package com.noop.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

// A small draggable, pinch-zoomable map drawn from OpenStreetMap tiles, restyled dark.
//
// Written here rather than pulled in as a library: the build locks and verifies every dependency, and
// this needs only a few hundred lines. Tiles are fetched over HTTPS when the map is on screen and kept
// on disk, so a place seen once draws again without the network. Fetching a tile tells the tile
// server which square of the map is being looked at, and nothing else.

internal data class MapMarker(
    val id: Int,
    val lat: Double,
    val lon: Double,
    val radiusDp: Float,
    val color: Color,
    val label: String,
)

/** Web-Mercator: longitude / latitude to a 0..1 square. */
internal object Mercator {
    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
    }
}

private object TileCache {
    private const val HOST = "https://tile.openstreetmap.org"
    private const val AGENT = "woop55-personal/1.0 (github.com/ss5666/woop55)"
    private const val KEEP_MS = 14L * 24 * 3600 * 1000

    private val memory = LruCache<String, ImageBitmap>(160)
    private val inFlight = HashSet<String>()

    fun cached(key: String): ImageBitmap? = memory.get(key)

    /** Load [z]/[x]/[y] from disk or the network, then call [onReady] so the map redraws. */
    fun request(context: Context, scope: CoroutineScope, z: Int, x: Int, y: Int, onReady: () -> Unit) {
        val key = "$z/$x/$y"
        synchronized(inFlight) { if (!inFlight.add(key)) return }
        val dir = File(context.cacheDir, "map-tiles")
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    val file = File(dir, "$z-$x-$y.png")
                    val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < KEEP_MS
                    var bytes: ByteArray? = if (fresh) file.readBytes() else null
                    if (bytes == null) {
                        val c = URL("$HOST/$z/$x/$y.png").openConnection() as HttpURLConnection
                        c.connectTimeout = 8_000
                        c.readTimeout = 8_000
                        c.setRequestProperty("User-Agent", AGENT)
                        try {
                            if (c.responseCode == 200) bytes = c.inputStream.use { it.readBytes() }
                        } catch (_: Throwable) {
                        } finally {
                            c.disconnect()
                        }
                        val fetched = bytes
                        if (fetched != null) {
                            dir.mkdirs()
                            file.writeBytes(fetched)
                        } else if (file.exists()) {
                            // Offline: an old copy is better than a blank square.
                            bytes = file.readBytes()
                        }
                    }
                    bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
                } catch (_: Throwable) {
                    null
                }
            }
            if (bitmap != null) memory.put(key, bitmap)
            synchronized(inFlight) { inFlight.remove(key) }
            if (bitmap != null) onReady()
        }
    }
}

/**
 * @param fitKey when this changes (and on first layout) the view is re-framed around the markers.
 * @param fallback where to look when there are no markers yet (lat, lon).
 */
@Composable
internal fun TileMap(
    markers: List<MapMarker>,
    selectedId: Int?,
    onTap: (Int) -> Unit,
    fitKey: Any?,
    modifier: Modifier = Modifier,
    fallback: Pair<Double, Double> = 28.6139 to 77.2090,
    /** Parts of the view covered by other things (a header, a sheet); markers are framed clear of them. */
    padTop: androidx.compose.ui.unit.Dp = 0.dp,
    padBottom: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // Tiles are 256 px; draw them a little larger on dense screens so their labels stay readable.
    val tilePx = 256f * (density.density / 1.6f).coerceAtLeast(1f)

    var cx by remember { mutableStateOf(Mercator.x(fallback.second)) }
    var cy by remember { mutableStateOf(Mercator.y(fallback.first)) }
    var zoom by remember { mutableFloatStateOf(11f) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var tick by remember { mutableIntStateOf(0) }
    val currentMarkers by rememberUpdatedState(markers)
    val currentOnTap by rememberUpdatedState(onTap)

    // Frame the markers.
    LaunchedEffect(fitKey, viewSize, padTop, padBottom) {
        if (viewSize.width == 0 || viewSize.height == 0) return@LaunchedEffect
        val top = with(density) { padTop.toPx() }
        val bottom = with(density) { padBottom.toPx() }
        val usable = (viewSize.height - top - bottom).coerceAtLeast(120f)
        val ms = currentMarkers
        if (ms.isEmpty()) {
            cx = Mercator.x(fallback.second); cy = Mercator.y(fallback.first); zoom = 11f
            return@LaunchedEffect
        }
        val xs = ms.map { Mercator.x(it.lon) }
        val ys = ms.map { Mercator.y(it.lat) }
        cx = (xs.min() + xs.max()) / 2.0
        val spanX = (xs.max() - xs.min()).coerceAtLeast(1e-6)
        val spanY = (ys.max() - ys.min()).coerceAtLeast(1e-6)
        val zx = log2(0.60 * viewSize.width / (tilePx * spanX))
        val zy = log2(0.55 * usable / (tilePx * spanY))
        zoom = minOf(zx, zy).toFloat().coerceIn(3f, 14f)
        // Centre the markers in the uncovered part of the view, not the whole of it.
        val world = tilePx * 2.0.pow(zoom.toDouble())
        cy = (ys.min() + ys.max()) / 2.0 - (top - bottom) / (2.0 * world)
    }

    val labelPaint = remember(density) {
        android.graphics.Paint().apply {
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = with(density) { 12.sp.toPx() }
            isFakeBoldText = true
        }
    }
    val labelColor = Palette.textPrimary
    val haloColor = Palette.surfaceBase
    val background = Palette.surfaceBase
    val dark = remember {
        // Greyscale, inverted and dimmed onto the app's dark surface: paper becomes near-black,
        // black map lettering becomes light.
        val k = 0.62f
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    -0.299f * k, -0.587f * k, -0.114f * k, 0f, 255f * k + 10f,
                    -0.299f * k, -0.587f * k, -0.114f * k, 0f, 255f * k + 14f,
                    -0.299f * k, -0.587f * k, -0.114f * k, 0f, 255f * k + 18f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
    }

    Box(modifier = modifier.clipToBounds()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewSize = it }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        val world = tilePx * 2.0.pow(zoom.toDouble())
                        cx = (cx - pan.x / world).coerceIn(0.0, 1.0)
                        cy = (cy - pan.y / world).coerceIn(0.0, 1.0)
                        if (zoomChange != 1f) zoom = (zoom + log2(zoomChange)).coerceIn(3f, 17f)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        val world = tilePx * 2.0.pow(zoom.toDouble())
                        val hit = currentMarkers
                            .map { m ->
                                val p = Offset(
                                    ((Mercator.x(m.lon) - cx) * world + size.width / 2.0).toFloat(),
                                    ((Mercator.y(m.lat) - cy) * world + size.height / 2.0).toFloat(),
                                )
                                m to ((p - at).getDistance() - (m.radiusDp + 16f) * density.density)
                            }
                            .filter { it.second <= 0f }
                            .minByOrNull { it.second }
                        if (hit != null) currentOnTap(hit.first.id)
                    }
                },
        ) {
            tick // redraw when a tile arrives
            drawRect(background)
            val zi = floor(zoom + 0.5f).toInt().coerceIn(0, 18)
            val n = 1 shl zi
            val world = tilePx * 2.0.pow(zoom.toDouble())
            val tile = world / n
            val left = cx * world - size.width / 2.0
            val top = cy * world - size.height / 2.0
            val x0 = floor(left / tile).toInt().coerceIn(0, n - 1)
            val x1 = floor((left + size.width) / tile).toInt().coerceIn(0, n - 1)
            val y0 = floor(top / tile).toInt().coerceIn(0, n - 1)
            val y1 = floor((top + size.height) / tile).toInt().coerceIn(0, n - 1)
            if ((x1 - x0 + 1) * (y1 - y0 + 1) <= 80) {
                for (tx in x0..x1) for (ty in y0..y1) {
                    val image = TileCache.cached("$zi/$tx/$ty")
                    if (image == null) {
                        TileCache.request(context, scope, zi, tx, ty) { tick++ }
                        continue
                    }
                    val dx = (tx * tile - left).roundToInt()
                    val dy = (ty * tile - top).roundToInt()
                    val edge = ((tx + 1) * tile - left).roundToInt() - dx
                    val edgeY = ((ty + 1) * tile - top).roundToInt() - dy
                    drawImage(
                        image = image,
                        dstOffset = IntOffset(dx, dy),
                        dstSize = IntSize(edge, edgeY),
                        colorFilter = dark,
                        filterQuality = FilterQuality.Medium,
                    )
                }
            }

            // Markers: a soft halo, a solid disc, a ring on the selected one, the name underneath.
            val d = density.density
            for (m in currentMarkers) {
                val p = Offset(
                    ((Mercator.x(m.lon) - cx) * world + size.width / 2.0).toFloat(),
                    ((Mercator.y(m.lat) - cy) * world + size.height / 2.0).toFloat(),
                )
                val r = m.radiusDp * d
                drawCircle(m.color.copy(alpha = 0.18f), radius = r + 14f * d, center = p)
                drawCircle(m.color.copy(alpha = 0.94f), radius = r, center = p)
                if (m.id == selectedId) {
                    drawCircle(labelColor, radius = r + 6f * d, center = p, style = Stroke(width = 2f * d))
                }
                if (m.label.isNotEmpty()) {
                    val y = p.y + r + 20f * d
                    labelPaint.style = android.graphics.Paint.Style.STROKE
                    labelPaint.strokeWidth = 4f * d
                    labelPaint.color = haloColor.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(m.label, p.x, y, labelPaint)
                    labelPaint.style = android.graphics.Paint.Style.FILL
                    labelPaint.color = labelColor.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(m.label, p.x, y, labelPaint)
                }
            }
        }
        Text(
            "© OpenStreetMap",
            style = NoopType.caption,
            color = Palette.textTertiary,
            modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = padBottom).padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}
