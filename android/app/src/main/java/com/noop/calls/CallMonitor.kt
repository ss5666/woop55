package com.noop.calls

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.noop.NoopApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** User settings for call tracking. Plain SharedPreferences; all on-device. */
internal object CallPrefs {
    private const val FILE = "noop.calls"
    private const val ENABLED = "enabled"
    private const val WALK_BUZZ = "walkBuzz"
    private const val STILL_MIN = "stillMinutes"
    private const val REPEAT_MIN = "repeatMinutes"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean(ENABLED, true)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(ENABLED, on).apply()

    fun walkBuzz(ctx: Context): Boolean = prefs(ctx).getBoolean(WALK_BUZZ, true)
    fun setWalkBuzz(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(WALK_BUZZ, on).apply()

    /** Minutes of standing/sitting still on a call before the strap buzzes. */
    fun stillMinutes(ctx: Context): Int = prefs(ctx).getInt(STILL_MIN, 2).coerceIn(1, 15)
    fun setStillMinutes(ctx: Context, m: Int) = prefs(ctx).edit().putInt(STILL_MIN, m.coerceIn(1, 15)).apply()

    /** Minutes between repeat buzzes while still not walking. */
    fun repeatMinutes(ctx: Context): Int = prefs(ctx).getInt(REPEAT_MIN, 3).coerceIn(1, 15)
    fun setRepeatMinutes(ctx: Context, m: Int) = prefs(ctx).edit().putInt(REPEAT_MIN, m.coerceIn(1, 15)).apply()
}

/** What the Calls screen shows while a call is in progress. */
internal data class LiveCall(
    val startMs: Long,
    val kind: String,
    val baselineHr: Int?,
    val currentHr: Int?,
    val steps: Int,
    val walking: Boolean,
    val buzzes: Int,
)

/**
 * Call tracking: notices when the phone is in ANY call (carrier, WhatsApp, video — anything that puts
 * the phone's audio into call mode), records the wearer's heart rate before / during / after, counts
 * steps taken on the call, and buzzes the strap when they have been still too long.
 *
 * Privacy: it reads only the system audio MODE (a single number). It never touches the microphone,
 * call audio, numbers, contacts or the call log, and everything it stores stays in a local file.
 *
 * It is deliberately self-contained — it only READS the BLE client's public state and calls its
 * existing `buzz()` — so it cannot disturb pairing, history sync or scoring.
 */
internal object CallMonitor {
    private const val TAG = "CallMonitor"
    private const val IDLE_POLL_MS = 3_000L
    private const val BASELINE_WINDOW_MS = 5 * 60_000L
    private const val BASELINE_SKIP_MS = 20_000L
    private const val MIN_CALL_SAMPLES = 20
    private const val POST_MAX_SEC = 240
    /** A heart rate older than this is the value left behind when the stream stopped, not a reading. */
    private const val HR_FRESH_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    @Volatile private var started = false
    private var rrCollector: Job? = null

    /** Rolling pre-call buffers (timestamp ms → value), trimmed to [BASELINE_WINDOW_MS]. */
    private val hrBuf = ArrayDeque<Pair<Long, Int>>()
    private val rrBuf = ArrayDeque<Pair<Long, Int>>()
    /** Non-null only while a call is being recorded; the R-R collector appends into it. */
    private var callRr: ArrayList<Int>? = null

    private val _live = MutableStateFlow<LiveCall?>(null)
    val live: StateFlow<LiveCall?> = _live.asStateFlow()

    /** Bumped each time a call is saved or the history is cleared, so the screen reloads. */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun start(app: NoopApplication) {
        if (started) return
        started = true
        scope.launch { runLoop(app) }
    }

    fun clearHistory(context: Context) {
        scope.launch(Dispatchers.IO) {
            try {
                CallStore.get(context).deleteAll()
            } catch (t: Throwable) {
                Log.w(TAG, "clear failed: ${t.message}")
            }
            _revision.value = _revision.value + 1
        }
    }

    private fun kindFor(mode: Int): String? = when (mode) {
        AudioManager.MODE_IN_CALL -> "phone"
        AudioManager.MODE_IN_COMMUNICATION -> "voip"
        else -> null
    }

    private suspend fun runLoop(app: NoopApplication) {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        while (true) {
            try {
                if (!CallPrefs.enabled(app)) {
                    delay(10_000L)
                    continue
                }
                ensureRrCollector(app)
                sampleIdleHeartRate(app)
                val kind = kindFor(audio.mode)
                if (kind != null) recordCall(app, audio, kind)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Log.w(TAG, "loop error: ${t.message}")
                _live.value = null
                synchronized(lock) { callRr = null }
            }
            delay(IDLE_POLL_MS)
        }
    }

    /** Latest strap heart rate, or null when nothing is streaming. Never creates the BLE client. */
    private fun currentHr(app: NoopApplication): Int? {
        val ble = app.bleIfStarted ?: return null
        val s = ble.state.value
        if (!s.connected && !s.streamingLiveHR) return null
        // The strap only streams live HR while something asks for it. Outside that, `heartRate` keeps
        // its last value indefinitely, so freshness is checked against the client's own HR clock.
        val fresh = s.streamingLiveHR || System.currentTimeMillis() - ble.lastLiveHrAtMillis <= HR_FRESH_MS
        if (!fresh) return null
        return s.heartRate?.takeIf { it in 30..230 }
    }

    private fun sampleIdleHeartRate(app: NoopApplication) {
        val hr = currentHr(app) ?: return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            hrBuf.addLast(now to hr)
            while (hrBuf.isNotEmpty() && now - hrBuf.first().first > BASELINE_WINDOW_MS) hrBuf.removeFirst()
        }
    }

    /** Start collecting R-R packets once the BLE client exists (it is created by the app, not here). */
    private fun ensureRrCollector(app: NoopApplication) {
        if (rrCollector?.isActive == true) return
        val ble = app.bleIfStarted ?: return
        rrCollector = scope.launch {
            var lastSeq = -1L
            ble.state.collect { s ->
                if (s.rrSeq != lastSeq) {
                    lastSeq = s.rrSeq
                    val now = System.currentTimeMillis()
                    synchronized(lock) {
                        for (rr in s.rr) {
                            rrBuf.addLast(now to rr)
                            callRr?.add(rr)
                        }
                        while (rrBuf.isNotEmpty() && now - rrBuf.first().first > BASELINE_WINDOW_MS) {
                            rrBuf.removeFirst()
                        }
                    }
                }
            }
        }
    }

    private suspend fun recordCall(app: NoopApplication, audio: AudioManager, firstKind: String) {
        val startMs = System.currentTimeMillis()
        // Ask the strap for live heart rate for the length of the call (released in `finally`).
        app.bleIfStarted?.setCallWantsRealtime(true)
        val (preBaselineHr, baselineRmssd) = synchronized(lock) {
            val from = startMs - BASELINE_WINDOW_MS
            val to = startMs - BASELINE_SKIP_MS
            callRr = ArrayList()
            Pair(
                CallMath.median(hrBuf.filter { it.first in from..to }.map { it.second }),
                CallMath.rmssd(rrBuf.filter { it.first in from..to }.map { it.second }),
            )
        }

        val steps = PhoneStepDetector()
        val motion = MotionFeed(app, steps)
        motion.start()

        val hr = ArrayList<Int>()
        val walking = ArrayList<Int>()
        var kind = firstKind
        var misses = 0
        var stillRun = 0
        var stillTotal = 0
        var lastNudgeAt = 0L
        var buzzes = 0
        val post = ArrayList<Int>()
        var stepsAtEnd = 0
        var endMs = startMs

        try {
            // --- During the call: one sample a second. ---
            while (true) {
                val k = kindFor(audio.mode)
                if (k == null) {
                    // Three quiet seconds in a row means the call really ended (a hold or a
                    // hand-over between apps can blip the mode for a moment).
                    misses++
                    if (misses >= 3) break
                } else {
                    misses = 0
                    if (k == "phone") kind = "phone"
                }
                val now = System.currentTimeMillis()
                val bpm = currentHr(app)
                val isWalking = steps.isWalking(now)
                hr.add(bpm ?: 0)
                walking.add(if (isWalking) 1 else 0)
                if (isWalking) {
                    stillRun = 0
                } else {
                    stillRun++
                    stillTotal++
                }
                if (CallPrefs.walkBuzz(app) && CallMath.shouldNudge(
                        stillRunSec = stillRun,
                        stillThresholdSec = CallPrefs.stillMinutes(app) * 60,
                        nowMs = now,
                        lastNudgeAtMs = lastNudgeAt,
                        repeatSec = CallPrefs.repeatMinutes(app) * 60,
                    )
                ) {
                    app.bleIfStarted?.buzz(2)
                    lastNudgeAt = now
                    buzzes++
                }
                _live.value = LiveCall(startMs, kind, preBaselineHr, bpm, steps.totalSteps, isWalking, buzzes)
                delay(1_000L)
            }
            endMs = System.currentTimeMillis() - 3_000L
            stepsAtEnd = steps.totalSteps
            _live.value = null

            if (hr.size < MIN_CALL_SAMPLES) {
                synchronized(lock) { callRr = null }
                return
            }

            // --- After the call: watch the heart settle. With a pre-call baseline this can stop as
            // soon as it is back there; without one the full window is needed to find the settled level.
            for (i in 0 until POST_MAX_SEC) {
                if (kindFor(audio.mode) != null) break // a new call started
                post.add(currentHr(app) ?: 0)
                if (preBaselineHr != null && CallMath.recoverySeconds(post, preBaselineHr) != null) break
                delay(1_000L)
            }
        } finally {
            motion.stop()
            _live.value = null
            app.bleIfStarted?.setCallWantsRealtime(false)
        }

        val rrDuringCall: List<Int> = synchronized(lock) {
            val copy = callRr?.toList() ?: emptyList()
            callRr = null
            copy
        }

        // Walking right after hanging up keeps the heart rate up for a reason that is not the call,
        // so a "recovery time" there would be misleading. Report none rather than a wrong one.
        val walkedAfter = steps.totalSteps - stepsAtEnd > 30
        // Baseline: the minutes before the call when live HR was already streaming; otherwise the
        // settled level after it. Neither is available after a walk-off, and then none is reported.
        val afterBaselineHr = if (preBaselineHr == null && !walkedAfter) CallMath.settledAfter(post) else null
        val baselineHr = preBaselineHr ?: afterBaselineHr
        val baselineSource = when {
            preBaselineHr != null -> "before"
            afterBaselineHr != null -> "after"
            else -> null
        }
        val recovery = if (baselineHr == null || walkedAfter) null else CallMath.recoverySeconds(post, baselineHr)

        val stillHr = hr.filterIndexed { i, _ -> walking.getOrElse(i) { 0 } == 0 }
        val session = CallSession(
            startMs = startMs,
            endMs = endMs,
            kind = kind,
            baselineHr = baselineHr,
            baselineSource = baselineSource,
            baselineRmssd = baselineRmssd,
            avgHr = CallMath.mean(hr),
            avgHrStill = CallMath.mean(stillHr),
            peakHr = hr.filter { it in 30..230 }.maxOrNull(),
            callRmssd = CallMath.rmssd(rrDuringCall),
            recoverySec = recovery,
            steps = stepsAtEnd,
            buzzes = buzzes,
            stillSec = stillTotal,
            hr = hr,
            walking = walking,
            post = post,
        )
        try {
            CallStore.get(app).insert(session)
        } catch (t: Throwable) {
            Log.w(TAG, "save failed: ${t.message}")
        }
        _revision.value = _revision.value + 1
    }

    /** Phone accelerometer → [PhoneStepDetector], on its own thread, only while a call is live. */
    private class MotionFeed(context: Context, private val detector: PhoneStepDetector) : SensorEventListener {
        private val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        private var thread: HandlerThread? = null

        fun start() {
            val m = manager ?: return
            val accel = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            val t = HandlerThread("noop-call-motion").also { it.start() }
            thread = t
            m.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME, Handler(t.looper))
        }

        fun stop() {
            try {
                manager?.unregisterListener(this)
            } catch (_: Throwable) {
            }
            thread?.quitSafely()
            thread = null
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (event.values.size < 3) return
            detector.onAccel(
                event.values[0], event.values[1], event.values[2],
                event.timestamp, System.currentTimeMillis(),
            )
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
}
