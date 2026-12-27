package com.noop.car

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Process
import android.service.media.MediaBrowserService
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import com.noop.NoopApplication
import com.noop.R
import com.noop.analytics.DaytimeStress
import com.noop.ui.DarkTokens
import com.noop.ui.StressHistory
import com.noop.ui.UnitFormatter
import com.noop.ui.UnitPrefs
import com.noop.ui.logicalDayKeyNow
import com.noop.ui.resolveTodayRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Today's numbers on the car screen.
 *
 * Android Auto only runs a sideloaded app in its media slot, and only lets an app fill fixed
 * templates, so this presents the dashboard the one way that slot allows: the "now playing" card is a
 * picture drawn here (rings, live heart rate, stress, the last half hour) with heart rate and stress as
 * its title, and the browse list is the day's figures. Nothing is played and audio focus is never
 * requested, so music keeps playing.
 *
 * The service answers Android Auto and this app only; any other caller is refused, so no other app on
 * the phone can read these numbers through it.
 */
class CarDashboardService : MediaBrowserService() {

    private data class Snapshot(
        val sleepPct: Double? = null,
        val recovery: Double? = null,
        val strain: Double? = null,
        val hrv: Double? = null,
        val restingHr: Int? = null,
        val stress: Double? = null,
        val spark: List<Double> = emptyList(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private var snapshot = Snapshot()
    private var showing = false
    private var lastPushed: String? = null
    private var lastList: String? = null

    private val app: NoopApplication get() = applicationContext as NoopApplication

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "NoopCar").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = setShowing(true)
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = setShowing(true)
                override fun onPause() = setShowing(false)
                override fun onStop() = setShowing(false)
            })
            isActive = true
        }
        sessionToken = session.sessionToken
        pushState()
        // Live heart rate only streams while something asks for it.
        app.bleIfStarted?.setCarWantsRealtime(true)

        scope.launch {
            while (isActive) {
                try {
                    snapshot = load()
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
                delay(60_000L)
            }
        }
        scope.launch {
            while (isActive) {
                try {
                    push()
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
                delay(5_000L)
            }
        }
    }

    override fun onDestroy() {
        app.bleIfStarted?.setCarWantsRealtime(false)
        scope.cancel()
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): MediaBrowserService.BrowserRoot? {
        val allowed = clientUid == Process.myUid() ||
            (clientPackageName in CAR_HOSTS && packageManager.getPackagesForUid(clientUid)?.contains(clientPackageName) == true)
        return if (allowed) MediaBrowserService.BrowserRoot(ROOT, null) else null
    }

    override fun onLoadChildren(parentId: String, result: MediaBrowserService.Result<MutableList<MediaBrowser.MediaItem>>) {
        result.sendResult(rows().mapIndexed { i, (title, subtitle) ->
            MediaBrowser.MediaItem(
                MediaDescription.Builder().setMediaId("row$i").setTitle(title).setSubtitle(subtitle).build(),
                MediaBrowser.MediaItem.FLAG_PLAYABLE,
            )
        }.toMutableList())
    }

    private fun setShowing(on: Boolean) {
        showing = on
        pushState()
    }

    private fun pushState() {
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_FROM_MEDIA_ID,
                )
                // Speed 0: nothing is playing, so the car should not run a progress bar.
                .setState(
                    if (showing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f,
                )
                .build(),
        )
    }

    /** Heart rate from the strap's live stream, or null when it is not fresh. */
    private fun liveHr(): Int? {
        val ble = app.bleIfStarted ?: return null
        val state = ble.state.value
        if (!state.connected) return null
        if (System.currentTimeMillis() - ble.lastLiveHrAtMillis > 15_000L) return null
        return state.heartRate
    }

    private fun strainText(s: Snapshot): String? =
        s.strain?.let { UnitFormatter.effortDisplay(it, UnitPrefs.effortScale(this)) }

    private fun stressText(s: Snapshot): String? =
        s.stress?.let { String.format(Locale.US, "%.1f", it) + " · " + band(it) }

    private fun rows(): List<Pair<String, String>> {
        val s = snapshot
        fun pct(v: Double?) = v?.let { "${it.roundToInt()}%" } ?: "–"
        return listOf(
            "Heart rate" to (liveHr()?.let { "$it bpm" } ?: "–"),
            "Stress" to (stressText(s) ?: "–"),
            "Recovery" to pct(s.recovery),
            "Strain" to (strainText(s) ?: "–"),
            "Sleep" to pct(s.sleepPct),
            "HRV" to (s.hrv?.let { "${it.roundToInt()} ms" } ?: "–"),
            "Resting heart rate" to (s.restingHr?.let { "$it bpm" } ?: "–"),
        )
    }

    /** Title, subtitle and picture are built from one reading, so they cannot disagree. */
    private suspend fun push() {
        val s = snapshot
        val hr = liveHr()
        val title = hr?.let { "$it bpm" } ?: "No live heart rate"
        val line = stressText(s)?.let { "Stress $it" } ?: "Stress –"
        val day = listOfNotNull(
            s.recovery?.let { "Recovery ${it.roundToInt()}%" },
            strainText(s)?.let { "Strain $it" },
            s.sleepPct?.let { "Sleep ${it.roundToInt()}%" },
        ).joinToString(" · ")
        val key = "$title|$line|$day|${s.spark.size}|${s.spark.lastOrNull()}"
        if (key != lastPushed) {
            val art = withContext(Dispatchers.Default) {
                CarArt.render(this@CarDashboardService, hr, s.stress, s.sleepPct, s.recovery, s.strain, strainText(s), s.spark)
            }
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, line)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, day)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                    .build(),
            )
            lastPushed = key
        }
        val list = rows().joinToString("|") { it.second }
        if (list != lastList) {
            lastList = list
            notifyChildrenChanged(ROOT)
        }
    }

    private suspend fun load(): Snapshot = withContext(Dispatchers.Default) {
        val repo = app.repository
        val strapId = app.sourceCoordinator.activeDeviceId.value ?: app.activeDeviceId
        val days = repo.recentDaysMergedFlow(app.activeDeviceId).first()
        // The same row the Today screen shows.
        val today = resolveTodayRow(days, logicalDayKeyNow(), LocalDate.now().toString())
        val sleepScore = today?.day?.let { key ->
            try {
                repo.resolvedSeries("sleep_performance", "my-whoop", "0000-00-00", "9999-99-99", strapDeviceId = strapId)
                    .values.firstOrNull { it.first == key }?.second
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
        }
        // The same three-minute series the Today card and Stress chart read.
        val stress = try {
            StressHistory.reference(repo, strapId)?.let { ref ->
                StressHistory.day(repo, strapId, LocalDate.now(), ref.first).lastOrNull { it.level != null }?.level
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        val now = System.currentTimeMillis() / 1000L
        val recent = repo.hrSamplesUnion(strapId, now - 1_800L, now, limit = 4_000)
        val spark = recent.groupBy { (it.ts - (now - 1_800L)) / 60L }
            .toSortedMap().values.map { minute -> minute.map { it.bpm }.average() }
        Snapshot(
            sleepPct = sleepScore ?: today?.efficiency?.let { if (it <= 1.0) it * 100.0 else it },
            recovery = today?.recovery,
            strain = today?.strain,
            hrv = today?.avgHrv,
            restingHr = today?.restingHr,
            stress = stress,
            spark = spark,
        )
    }

    companion object {
        private const val ROOT = "noop-car-root"
        /** Android Auto on the phone, and the desktop head unit used to test it. */
        private val CAR_HOSTS = setOf(
            "com.google.android.projection.gearhead",
            "com.google.android.autosimulator",
        )

        internal fun band(level: Double): String = when {
            level >= DaytimeStress.highBandFloor -> "High"
            level >= 1.0 -> "Medium"
            else -> "Low"
        }
    }
}

/** Draws the square picture the car shows: three rings, heart rate, stress, the last half hour. */
internal object CarArt {
    private const val SIZE = 600

    private fun face(context: Context, id: Int, fallback: Typeface): Typeface =
        try { ResourcesCompat.getFont(context, id) ?: fallback } catch (_: Throwable) { fallback }

    fun render(
        context: Context,
        hr: Int?,
        stress: Double?,
        sleepPct: Double?,
        recovery: Double?,
        strainStored: Double?,
        strainText: String?,
        spark: List<Double>,
    ): Bitmap {
        val t = DarkTokens
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        val display = face(context, R.font.space_grotesk_700, Typeface.DEFAULT_BOLD)
        val label = face(context, R.font.inter_600, Typeface.DEFAULT_BOLD)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)

        fill.color = t.surfaceRaised.toArgb()
        c.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), fill)

        fun caption(s: String, x: Float, y: Float, align: Paint.Align) {
            text.typeface = label; text.textSize = 19f; text.letterSpacing = 0.14f
            text.color = t.textTertiary.toArgb(); text.textAlign = align
            c.drawText(s, x, y, text)
            text.letterSpacing = 0f
        }
        fun ring(cx: Float, fraction: Double?, color: Int, value: String, name: String) {
            val cy = 112f
            val r = 62f
            stroke.strokeWidth = 15f
            stroke.color = t.surfaceInset.toArgb()
            c.drawCircle(cx, cy, r, stroke)
            val f = (fraction ?: 0.0).coerceIn(0.0, 1.0).toFloat()
            if (f > 0f) {
                stroke.color = color
                c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * f, false, stroke)
            }
            text.typeface = display; text.textSize = 36f; text.textAlign = Paint.Align.CENTER
            text.color = t.textPrimary.toArgb()
            c.drawText(value, cx, cy + 13f, text)
            caption(name, cx, cy + r + 38f, Paint.Align.CENTER)
        }
        ring(110f, sleepPct?.div(100.0), t.restColor.toArgb(), sleepPct?.let { "${it.roundToInt()}%" } ?: "–", "SLEEP")
        ring(300f, recovery?.div(100.0), t.chargeColor.toArgb(), recovery?.let { "${it.roundToInt()}%" } ?: "–", "RECOVERY")
        ring(490f, strainStored?.div(100.0), t.effortColor.toArgb(), strainText ?: "–", "STRAIN")

        // Heart rate
        text.typeface = display; text.textSize = 176f; text.textAlign = Paint.Align.LEFT
        text.color = if (hr != null) t.textPrimary.toArgb() else t.textTertiary.toArgb()
        val hrText = hr?.toString() ?: "–"
        c.drawText(hrText, 40f, 392f, text)
        val hrWidth = text.measureText(hrText)
        caption("BPM", 40f + hrWidth + 14f, 318f, Paint.Align.LEFT)

        // Stress
        val stressColor = when {
            stress == null -> t.textTertiary.toArgb()
            stress >= DaytimeStress.highBandFloor -> t.statusCritical.toArgb()
            stress >= 1.0 -> t.stressColor.toArgb()
            else -> t.accent.toArgb()
        }
        text.typeface = display; text.textSize = 78f; text.textAlign = Paint.Align.RIGHT
        text.color = stressColor
        c.drawText(stress?.let { String.format(Locale.US, "%.1f", it) } ?: "–", 560f, 346f, text)
        caption(
            if (stress != null) "STRESS · " + CarDashboardService.band(stress).uppercase(Locale.US) else "STRESS",
            560f, 392f, Paint.Align.RIGHT,
        )

        // Last half hour
        caption("LAST 30 MIN", 40f, 452f, Paint.Align.LEFT)
        if (spark.size >= 2) {
            val lo = spark.min()
            val hi = spark.max()
            val span = (hi - lo).coerceAtLeast(8.0)
            val path = Path()
            spark.forEachIndexed { i, v ->
                val x = 40f + 520f * i / (spark.size - 1)
                val y = 562f - 84f * ((v - lo) / span).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            stroke.strokeWidth = 5f
            stroke.strokeJoin = Paint.Join.ROUND
            stroke.color = t.accent.toArgb()
            c.drawPath(path, stroke)
        }
        return bitmap
    }
}
