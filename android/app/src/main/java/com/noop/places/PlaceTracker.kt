package com.noop.places

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.noop.analytics.lab.StayPoints
import java.util.concurrent.Executors

/**
 * Records where the phone is, coarsely, every few minutes, for the Places screen.
 *
 * Network-based location (cell and Wi-Fi) rather than GPS: area-level is all Places needs and it
 * costs little battery. Each fix is stored with the phone's step counter, which is what later tells
 * a visit from a traffic jam. Does nothing until the person has granted location.
 */
object PlaceTracker {
    private const val INTERVAL_MS = 180_000L
    /** Fixes closer together than this are skipped (the passive feed can be chatty). */
    private const val MIN_GAP_S = 120L

    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var started = false
    @Volatile private var lastStoredTs = 0L
    @Volatile private var steps: Long? = null
    private var stepListener: SensorEventListener? = null

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasLocation(context: Context): Boolean =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** "Allow all the time". Before Android 10 there is no separate background grant. */
    fun hasBackground(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    fun isRunning(): Boolean = started

    /** Safe to call repeatedly: starts once location is granted, and picks up steps once that is. */
    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        val app = context.applicationContext
        if (!hasLocation(app)) return
        startSteps(app)
        if (started) return
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = onFix(app, location)
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        val providers = try { lm.allProviders } catch (_: Throwable) { emptyList<String>() }
        val main = when {
            LocationManager.NETWORK_PROVIDER in providers -> LocationManager.NETWORK_PROVIDER
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in providers ->
                LocationManager.FUSED_PROVIDER
            LocationManager.GPS_PROVIDER in providers -> LocationManager.GPS_PROVIDER
            else -> return
        }
        try {
            lm.requestLocationUpdates(main, INTERVAL_MS, 0f, listener, Looper.getMainLooper())
            // Free fixes other apps asked for; costs nothing extra.
            if (LocationManager.PASSIVE_PROVIDER in providers) {
                lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, INTERVAL_MS, 0f, listener, Looper.getMainLooper())
            }
            started = true
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun onFix(app: Context, location: Location) {
        val ts = location.time / 1000L
        if (ts <= 0L || ts - lastStoredTs < MIN_GAP_S) return
        lastStoredTs = ts
        val fix = StayPoints.Fix(
            ts = ts,
            lat = location.latitude,
            lon = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else 500.0,
            steps = steps,
        )
        io.execute {
            try { PlaceStore.get(app).addFix(fix) } catch (_: Throwable) { }
        }
    }

    /** The phone's own step counter (a running total since boot). Needs the physical-activity grant. */
    private fun startSteps(app: Context) {
        if (stepListener != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            !granted(app, Manifest.permission.ACTIVITY_RECOGNITION)
        ) return
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                steps = event.values.firstOrNull()?.toLong()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        // Batched: the counter is cumulative, so a delayed delivery loses nothing.
        if (sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)) stepListener = l
    }
}
