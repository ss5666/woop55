package com.noop.ui

import com.noop.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import kotlin.math.roundToInt
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.analytics.HrZones
import com.noop.ble.StandardHrSource
import kotlinx.coroutines.delay

/**
 * Live workout mode (#238) — the in-exercise screen: a big live heart rate, the current HR zone,
 * elapsed time, and live effort building, all from the SAME live feed and scorers the rest of the
 * app uses (no invented numbers). Shown full-screen while a manual workout is active, entered from
 * the Start-workout control. End stops the workout and dismisses.
 *
 * Live HR is the smoothed [AppViewModel.bpm]; the zone is derived from the user's HR-max via the
 * shared [HrZones] model; elapsed time ticks from the workout's start; effort is the running
 * [AppViewModel.ActiveWorkout.liveStrain] (StrainScorer over the captured window). Keeps the realtime
 * HR stream on while visible, ref-counted in the ViewModel so it hands off cleanly with Live/Health.
 */
@Composable
fun LiveWorkoutScreen(vm: AppViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val profile = remember { ProfileStore.from(context.applicationContext) }
    // Effort display scale (#268) — routes the live Effort read-out so it matches every other surface.
    val effortScale = UnitPrefs.effortScale(context)
    val unitSystem = UnitPrefs.distanceSystem(context)
    val bpm by vm.bpm.collectAsStateWithLifecycle()
    val activeWorkout by vm.activeWorkout.collectAsStateWithLifecycle()
    // Additive: instantaneous speed/cadence/power from a connected standard fitness sensor (RSC/CSC/CPS),
    // read ALONGSIDE HR by the SourceCoordinator's isolated StandardHrSource. Empty (all-null) when no such
    // sensor is feeding, so the readout below hides entirely — a plain HR-only workout looks unchanged. HR
    // / zone / effort above are untouched.
    val sensor by remember(context) {
        (context.applicationContext as com.noop.NoopApplication).sourceCoordinator.sensorMetrics
    }.collectAsStateWithLifecycle()

    // Keep the live HR stream on for the duration of the workout screen (ref-counted with Live/Health).
    DisposableEffect(Unit) {
        vm.requestRealtimeHr()
        onDispose { vm.releaseRealtimeHr() }
    }

    // Keep the screen awake while recording (#703). Opt-in, default off; the toggle lives in Settings.
    // Read the same pref key the iOS @AppStorage uses ("workoutKeepScreenOn") and flag the view's window
    // only while this screen is up, clearing it on the way out so normal screen-timeout resumes. Mirrors
    // iOS calling ScreenIdle.keepAwake(true) on appear and false on disappear.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val on = NoopPrefs.of(context).getBoolean("workoutKeepScreenOn", false)
        if (on) view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val w = activeWorkout
    // The workout just ended here: show its summary, and close only when Done is tapped.
    val recap = WorkoutSessions.recap
    if (w == null && recap != null) {
        WorkoutSummaryHost(
            recap = recap, vm = vm, bpm = bpm, profile = profile,
            onDone = { WorkoutSessions.recap = null; onClose() },
        )
        return
    }
    // If the workout ended elsewhere (e.g. process restart cleared it), close out.
    LaunchedEffect(w == null) { if (w == null) onClose() }
    if (w == null) return
    // A summary left over from an earlier session must not follow this one.
    if (recap != null && recap.startMs != w.startMs) SideEffect { WorkoutSessions.recap = null }

    val zoneSet = remember(profile.hrMax, profile.hrZoneThresholds) { profile.hrZoneSet }
    val zone = bpm?.let { zoneSet.zoneNumber(it.toDouble()) } ?: 0

    // Guards the destructive End action behind a confirm (#517) — a stray tap on the full-width
    // button used to end the workout instantly with no way back.
    var showEndConfirm by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(w.startMs) {
        while (true) { nowMs = System.currentTimeMillis(); delay(1000) }
    }
    val elapsedS = ActiveWorkoutClock.activeElapsedSeconds(
        startMs = w.startMs, pausedAtMs = w.pausedAtMs,
        pausedDurationMs = w.pausedDurationMs, nowMs = nowMs,
    )

    // Efforts and rests. Rest starts and ends ONLY on the Rest / Go button: heart rate dipping in the
    // middle of an effort never changes the screen. `restTick` redraws after a tap; the one-second
    // clock above redraws the rest.
    val tracker = remember(w.startMs) { WorkoutSessions.tracker(w.startMs) }
    var restTick by remember { mutableStateOf(0) }
    val readyAt = WorkoutMath.readyAt(profile.hrMax)
    LaunchedEffect(nowMs) {
        val b = bpm ?: return@LaunchedEffect
        // One strap buzz when the heart is back down: ready to go again.
        if (tracker.onSample(b, nowMs, readyAt)) vm.buzz(1)
    }

    val frame = remember(w, bpm, nowMs, restTick) {
        val nowS = nowMs / 1000L
        val gps = w.gpsEnabled && w.track.isNotEmpty()
        WorkoutFrame(
            sport = w.sport.name,
            paused = w.pausedAtMs != null,
            bpm = bpm,
            zone = zone,
            zoneFraction = WorkoutMath.zoneFraction(bpm, zoneSet),
            elapsedS = elapsedS,
            avgHr = w.avgHr,
            peakHr = w.peakHr,
            distance = if (gps) UnitFormatter.distanceFromMeters(w.distanceM, unitSystem) else null,
            pace = if (gps) UnitFormatter.paceFromSecPerKm(w.paceSecPerKm, unitSystem) else null,
            strainText = UnitFormatter.effortDisplay(w.liveStrain, effortScale),
            strainFraction = (w.liveStrain / 100.0).toFloat(),
            recent = w.samples.filter { it.ts >= nowS - 300L }.map { it.bpm.toDouble() },
            hrMax = profile.hrMax,
            readyAt = readyAt,
            resting = tracker.resting,
            restPeak = tracker.restPeak,
            restElapsedS = ((nowMs - tracker.restStartMs) / 1000L).coerceAtLeast(0L),
            effortNumber = tracker.efforts.size + 1,
            effortElapsedS = ((nowMs - tracker.effortStartMs) / 1000L).coerceAtLeast(0L),
            efforts = tracker.efforts + listOfNotNull(tracker.open(bpm)),
        )
    }

    WorkoutLiveBody(
        f = frame,
        onRest = { tracker.toggle(bpm, System.currentTimeMillis()); restTick++ },
        onPause = { vm.toggleWorkoutPause() },
        onEnd = { showEndConfirm = true },
        onDiscard = { showDeleteConfirm = true },
        // Additive sensor readout — only renders when a connected standard fitness sensor is feeding.
        extra = { SensorRow(sensor) },
    )

    // Confirm before ending (#517): a stray tap on "End workout" used to stop the session and
    // discard the in-progress recording with no way back.
    if (showEndConfirm) {
        AlertDialog(
            onDismissRequest = { showEndConfirm = false },
            containerColor = Palette.surfaceOverlay,
            title = {
                Text(
                    uiString(R.string.l10n_live_workout_screen_end_this_workout_4869c76a),
                    style = NoopType.title2, color = Palette.textPrimary,
                )
            },
            text = {
                Text(
                    uiString(R.string.l10n_live_workout_screen_this_stops_recording_and_saves_what_3e17a23e),
                    style = NoopType.subhead, color = Palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showEndConfirm = false
                    val endMs = System.currentTimeMillis()
                    // Same floor endWorkout() saves at; anything shorter is dropped, so no summary.
                    val kept = w.samples.size >= 2 &&
                        (endMs - w.startMs) / 1000L >= WorkoutEditing.MIN_MANUAL_SPAN_SECONDS
                    if (kept) {
                        WorkoutSessions.recap = WorkoutRecap(
                            sport = w.sport.name, startMs = w.startMs, endMs = endMs, activeS = elapsedS,
                            ts = w.samples.map { it.ts }, bpm = w.samples.map { it.bpm },
                            avgHr = w.avgHr, peakHr = w.peakHr, liveStrain = w.liveStrain,
                            gps = w.gpsEnabled && w.track.isNotEmpty(),
                            distanceM = w.distanceM, paceSecPerKm = w.paceSecPerKm,
                            efforts = tracker.finish(bpm, endMs), endBpm = bpm,
                        )
                    }
                    // endWorkout() drops a session with no heart rate and no route, or under a minute.
                    // Say so, instead of the screen just closing on a workout that then is not in the list.
                    val noData = w.samples.size < 2 && w.track.size < 2
                    val tooShort = (endMs - w.startMs) / 1000L < WorkoutEditing.MIN_MANUAL_SPAN_SECONDS
                    if (noData || tooShort) {
                        android.widget.Toast.makeText(
                            context,
                            if (noData) "Not saved: no heart rate was recorded" else "Not saved: under 1 minute",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                    vm.endWorkout()
                    if (!kept) onClose()
                }) {
                    Text(
                        uiString(R.string.l10n_live_workout_screen_end_workout_3e8d6238),
                        style = NoopType.body, color = Palette.statusCritical,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showEndConfirm = false }) {
                    Text(
                        uiString(R.string.l10n_live_workout_screen_cancel_77dfd213),
                        style = NoopType.body, color = Palette.textSecondary,
                    )
                }
            },
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = Palette.surfaceOverlay,
            title = { Text(uiString(R.string.workout_delete_title), style = NoopType.title2, color = Palette.textPrimary) },
            text = { Text(uiString(R.string.workout_delete_message), style = NoopType.subhead, color = Palette.textSecondary) },
            confirmButton = {
                TextButton(onClick = { showDeleteConfirm = false; vm.discardWorkout(); onClose() }) {
                    Text(uiString(R.string.workout_action_delete), style = NoopType.body, color = Palette.statusCritical)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(uiString(R.string.l10n_live_workout_screen_cancel_77dfd213), style = NoopType.body, color = Palette.textSecondary)
                }
            },
        )
    }
}

/**
 * Additive readout for a connected standard fitness sensor (a footpod / bike speed-cadence sensor / power
 * meter) feeding RSC/CSC/CPS ALONGSIDE heart rate. Only the fields the sensor actually sent render — each
 * tile is dropped when its value is absent, and the whole row is hidden when nothing is present, so a plain
 * HR-only workout looks exactly as before. Speed follows the exercise-distance preference; cadence stays
 * per-minute and power in watts. Reuses the same metric tile as the HR stats grid; tinted with the Effort
 * world so it reads as part of the hero. Nothing here touches HR / zone / effort.
 */
@Composable
private fun SensorRow(sensor: StandardHrSource.SensorMetrics) {
    val unitSystem = UnitPrefs.distanceSystem(LocalContext.current)
    val speed = UnitFormatter.speedFromKilometersPerHour(sensor.speedKmh, unitSystem)
    val cadence = StandardHrSource.formatCadence(sensor.cadence)
    val power = StandardHrSource.formatPowerWatts(sensor.powerWatts)
    if (speed == null && cadence == null && power == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Overline("Sensor")
        Row(horizontalArrangement = Arrangement.spacedBy(Metrics.gap), modifier = Modifier.fillMaxWidth()) {
            if (speed != null) {
                StatTile(modifier = Modifier.weight(1f), label = uiString(R.string.l10n_live_workout_screen_speed_2d2cb022), value = speed, accent = Palette.effortColor)
            }
            if (cadence != null) {
                StatTile(modifier = Modifier.weight(1f), label = uiString(R.string.l10n_live_workout_screen_cadence_68af11f0), value = "$cadence/min", accent = Palette.effortColor)
            }
            if (power != null) {
                StatTile(modifier = Modifier.weight(1f), label = uiString(R.string.l10n_live_workout_screen_power_7548ab52), value = "$power W", accent = Palette.effortColor)
            }
        }
    }
}

/**
 * The summary shown when a workout ends. Fills in what is only known afterwards: the saved Strain
 * and calories, the heart-rate fall a minute after stopping, and the comparison with the previous
 * session of the same sport.
 */
@Composable
private fun WorkoutSummaryHost(
    recap: WorkoutRecap,
    vm: AppViewModel,
    bpm: Int?,
    profile: ProfileStore,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val effortScale = UnitPrefs.effortScale(context)
    val unitSystem = UnitPrefs.distanceSystem(context)
    val zoneSet = remember(profile.hrMax, profile.hrZoneThresholds) { profile.hrZoneSet }
    val saved by vm.lastWorkout.collectAsStateWithLifecycle()
    val row = saved?.takeIf { it.startTs == recap.startMs / 1000L }

    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(recap.startMs) {
        while (true) { nowMs = System.currentTimeMillis(); delay(1000) }
    }
    // Heart-rate fall one minute after stopping, read once as that minute passes.
    var after1Min by remember(recap.startMs) { mutableStateOf<Int?>(null) }
    LaunchedEffect(nowMs) {
        val sinceEnd = nowMs - recap.endMs
        val end = recap.endBpm
        if (after1Min == null && end != null && bpm != null && sinceEnd in 60_000L..75_000L) {
            after1Min = end - bpm
        }
    }
    val waitS = ((recap.endMs + 60_000L - nowMs) / 1000L).takeIf { it > 0 && recap.endBpm != null }

    val driftPct = remember(recap) {
        if (recap.ts.isEmpty()) null
        else com.noop.analytics.lab.LabMetrics.drift(
            com.noop.analytics.lab.LabMetrics.dense(recap.ts, recap.bpm, recap.ts.first(), recap.ts.last()),
        )?.pct
    }
    var vsLast by remember(recap.startMs) { mutableStateOf<Int?>(null) }
    LaunchedEffect(recap.startMs) {
        val previous = vm.labReports(40)
            .firstOrNull { it.sport == recap.sport && it.startTs < recap.startMs / 1000L - 60L }
        val before = previous?.avgHr
        if (before != null && recap.avgHr > 0) vsLast = recap.avgHr - before.roundToInt()
    }

    val distanceM = row?.distanceM ?: recap.distanceM
    val showDistance = recap.gps && distanceM > 0.0
    WorkoutSummaryBody(
        recap = recap,
        zoneSet = zoneSet,
        hrMax = profile.hrMax,
        stats = WorkoutSummaryStats(
            // The saved score once it exists, so this matches the workout list; the live figure until then.
            strainText = UnitFormatter.effortDisplay(row?.strain ?: recap.liveStrain, effortScale),
            distance = if (showDistance) UnitFormatter.distanceFromMeters(distanceM, unitSystem) else null,
            pace = if (showDistance) UnitFormatter.paceFromSecPerKm(recap.paceSecPerKm, unitSystem) else null,
            kcal = row?.energyKcal?.roundToInt(),
            after1Min = after1Min,
            afterWaitS = if (after1Min == null) waitS else null,
            driftPct = driftPct,
            vsLastBpm = vsLast,
        ),
        onDone = onDone,
    )
}
