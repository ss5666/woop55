package com.noop.illness

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.noop.NoopApplication
import com.noop.R
import com.noop.ui.appLaunchIntent
import com.noop.ui.logicalDayKeyNow
import com.noop.ui.resolveTodayRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Checks, a few times an hour, whether this morning looks like the run-up to a logged illness, and
 * says so once. Does nothing until at least one illness has been logged.
 */
object IllnessMonitor {
    private const val CHANNEL_ID = "noop_illness_pattern"
    private const val NOTIF_ID = 4212
    private const val PREFS = "noop.illness"
    private const val KEY_NOTIFIED_DAY = "notifiedDay"
    private const val INTERVAL_MS = 30L * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var started = false

    fun start(app: NoopApplication) {
        if (started) return
        started = true
        scope.launch {
            delay(60_000L)
            while (true) {
                try {
                    check(app)
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
                delay(INTERVAL_MS)
            }
        }
    }

    private suspend fun check(app: NoopApplication) {
        if (IllnessStore.get(app).episodes().isEmpty()) return
        val history = app.repository.daysMerged(app.activeDeviceId)
        // The same day the Today screen shows.
        val todayRow = resolveTodayRow(history, logicalDayKeyNow(), LocalDate.now().toString())
        val state = IllnessState.build(app, history, todayRow?.day)
        if (!state.showPersonalSign) return
        IllnessStore.get(app).recordSign(state.today, "personal")
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_NOTIFIED_DAY, Long.MIN_VALUE) == state.today) return
        if (notify(app, state)) prefs.edit().putLong(KEY_NOTIFIED_DAY, state.today).apply()
    }

    @SuppressLint("MissingPermission") // guarded by areNotificationsEnabled() + try/catch
    private fun notify(context: Context, state: IllnessState): Boolean {
        val match = state.match ?: return false
        return try {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                    mgr.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "Illness pattern", NotificationManager.IMPORTANCE_DEFAULT),
                    )
                }
            }
            val open = PendingIntent.getActivity(
                context, 12, appLaunchIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_heart)
                .setContentTitle("Early sign")
                .setContentText(
                    "This morning looks like the run-up to ${match.matched.size} of your ${match.comparable} logged illnesses.",
                )
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "This morning looks like the run-up to ${match.matched.size} of your ${match.comparable} " +
                            "logged illnesses. A comparison with your own history, not a diagnosis.",
                    ),
                )
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIF_ID, n)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
