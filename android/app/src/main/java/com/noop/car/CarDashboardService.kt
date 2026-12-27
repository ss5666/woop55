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
 * picture drawn here (live heart rate and stress, as large as the square allows) with the day's scores
 * as the text beside it, and the browse list is the day's figures. Nothing is played and audio focus
 * is never requested, so music keeps playing.
 *
 * The car decides how big the picture is, and in split view it is small, so the picture carries two
 * numbers and nothing else.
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
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private var snapshot = Snapshot()
    // "Playing" from the start, so the card is on screen as soon as the app is opened in the car,
    // with no play button to press. The car's pause button still works.
    private var showing = true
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

    /** Text and picture are built from one reading, so they cannot disagree. */
    private suspend fun push() {
        val s = snapshot
        val hr = liveHr()
        // The picture is heart rate and stress; the text beside it is the rest of the day.
        val title = listOf(
            "Sleep " + (s.sleepPct?.let { "${it.roundToInt()}%" } ?: "–"),
            "Recovery " + (s.recovery?.let { "${it.roundToInt()}%" } ?: "–"),
            "Strain " + (strainText(s) ?: "–"),
        ).joinToString(" · ")
        val line = if (hr != null) {
            "Live · " + java.text.SimpleDateFormat("h:mm a", Locale.getDefault()).format(java.util.Date())
        } else {
            "No live heart rate"
        }
        val key = "$hr|${stressText(s)}|$title|$line"
        if (key != lastPushed) {
            val art = withContext(Dispatchers.Default) { CarArt.render(this@CarDashboardService, hr, s.stress) }
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, line)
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
        Snapshot(
            sleepPct = sleepScore ?: today?.efficiency?.let { if (it <= 1.0) it * 100.0 else it },
            recovery = today?.recovery,
            strain = today?.strain,
            hrv = today?.avgHrv,
            restingHr = today?.restingHr,
            stress = stress,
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

/**
 * Draws the square picture the car shows: heart rate on top, stress in a block coloured by its level.
 * Two numbers only, each as large as the square allows, because the car draws this small.
 */
internal object CarArt {
    private const val SIZE = 600

    private fun face(context: Context, id: Int, fallback: Typeface): Typeface =
        try { ResourcesCompat.getFont(context, id) ?: fallback } catch (_: Throwable) { fallback }

    fun render(context: Context, hr: Int?, stress: Double?): Bitmap {
        val t = DarkTokens
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        val display = face(context, R.font.space_grotesk_700, Typeface.DEFAULT_BOLD)
        val label = face(context, R.font.inter_700, Typeface.DEFAULT_BOLD)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG)

        fill.color = t.surfaceRaised.toArgb()
        c.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), fill)

        // Heart rate: as large as fits the width, whether two digits or three.
        val hrText = hr?.toString() ?: "–"
        text.typeface = display
        text.textAlign = Paint.Align.CENTER
        text.textSize = 330f
        val width = text.measureText(hrText)
        if (width > 520f) text.textSize = 330f * 520f / width
        text.color = if (hr != null) t.textPrimary.toArgb() else t.textTertiary.toArgb()
        c.drawText(hrText, SIZE / 2f, 292f, text)
        text.typeface = label; text.textSize = 30f; text.letterSpacing = 0.2f
        text.color = t.textTertiary.toArgb()
        c.drawText("BPM", SIZE / 2f, 350f, text)
        text.letterSpacing = 0f

        // Stress: a block in the level's colour, readable as a colour before it is read as a number.
        val band = when {
            stress == null -> t.surfaceInset.toArgb()
            stress >= DaytimeStress.highBandFloor -> t.statusCritical.toArgb()
            stress >= 1.0 -> t.stressColor.toArgb()
            else -> t.accent.toArgb()
        }
        val ink = if (stress == null) t.textTertiary.toArgb() else t.surfaceBase.toArgb()
        fill.color = band
        c.drawRect(0f, 390f, SIZE.toFloat(), SIZE.toFloat(), fill)
        text.typeface = display; text.textSize = 160f; text.textAlign = Paint.Align.LEFT; text.color = ink
        c.drawText(stress?.let { String.format(Locale.US, "%.1f", it) } ?: "–", 40f, 548f, text)
        text.typeface = label; text.textAlign = Paint.Align.RIGHT
        text.textSize = 32f; text.letterSpacing = 0.16f
        c.drawText("STRESS", 560f, 488f, text)
        text.letterSpacing = 0f
        if (stress != null) {
            text.textSize = 56f
            c.drawText(CarDashboardService.band(stress).uppercase(Locale.US), 560f, 548f, text)
        }
        return bitmap
    }
}
