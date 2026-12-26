package com.noop.ui

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.noop.BuildConfig

/**
 * Lets an automated run open the DEMO app straight on a given screen, so screenshots can be taken
 * without tapping through first-run setup.
 *
 * Works only in the demo flavour (synthetic data, separate app id). In the real app
 * [BuildConfig.ENABLE_DEMO] is false and this does nothing at all, whatever the launch intent says.
 */
internal object ScreenshotHook {
    const val EXTRA_ROUTE = "noop.shot.route"

    /** The route the launch asked for, or null on a normal launch. Read by AppRoot. */
    var route by mutableStateOf<String?>(null)
        private set

    fun apply(context: Context, intent: Intent?) {
        if (!BuildConfig.ENABLE_DEMO) return
        val requested = intent?.getStringExtra(EXTRA_ROUTE) ?: return
        // Mark first-run setup as done so the launch lands in the app itself.
        NoopPrefs.of(context).edit()
            .putBoolean(NoopPrefs.KEY_ONBOARDED, true)
            .putString(NoopPrefs.KEY_ACCEPTED_TERMS_VERSION, Terms.CURRENT_VERSION)
            .putString(NoopPrefs.KEY_ACCEPTED_TERMS_AT, java.time.Instant.now().toString())
            .putString(NoopPrefs.KEY_LAST_SEEN_CHANGELOG, AppChangelog.CURRENT_VERSION)
            .commit()
        route = requested
    }
}
