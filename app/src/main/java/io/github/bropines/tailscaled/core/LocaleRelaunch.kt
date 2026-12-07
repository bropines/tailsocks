package io.github.bropines.tailscaled.core

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Rebuilds the app's screens for a new language ourselves, instead of the platform.
 *
 * Every activity declares `configChanges="locale|layoutDirection"` (AndroidManifest.xml). Left
 * to the platform, a language change — Android 13+'s per-app language, set by our picker or in
 * the system's settings, or the device's own — relaunches each screen with a new window: the old
 * one is gone before the new one has drawn, and for some 450 ms the screen was black (the
 * translucent page and the main screen under it both torn down; measured on HyperOS). Activity
 * .recreate() keeps the old window on screen until the new one has drawn: one clean swap.
 *
 * So the platform only reports the change, here, and each live screen whose words are not in the
 * language it should now show is recreated — except the one the language picker already is
 * ([recreate]).
 */
object LocaleRelaunch {
    private const val TAG = "LocaleRelaunch"
    /**
     * Each live screen and the language it was built in. Not its resources' language now: with
     * the change declared, a screen that follows the system has its configuration updated in
     * place, and what it already put together stays in the old words.
     */
    private val live = LinkedHashMap<Activity, Locale>()

    /** The screen [recreate] is rebuilding, left alone when the platform's report follows. */
    private var recreating: WeakReference<Activity>? = null

    /** Recreates [activity] for a language it has just stored; the others follow on the platform's report. */
    fun recreate(activity: Activity) {
        recreating = WeakReference(activity)
        activity.recreate()
    }

    fun watch(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) { live[activity] = activity.resources.configuration.locales[0] }
            override fun onActivityDestroyed(activity: Activity) { live -= activity }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
        app.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = relaunchStale(app, newConfig)
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {}
        })
    }

    private fun relaunchStale(app: Application, newConfig: Configuration) {
        val tag = AppLocale.current(app)
        val wanted = if (tag == AppLanguages.SYSTEM) newConfig.locales[0] else Locale.forLanguageTag(tag)
        for ((activity, shown) in live.toList()) {
            if (activity.isFinishing || activity.isDestroyed || activity.isChangingConfigurations) continue
            if (recreating?.get() === activity) continue
            if (shown.toLanguageTag() == wanted.toLanguageTag()) continue
            Log.d(TAG, "${activity.javaClass.simpleName}: $shown → $wanted, recreating")
            activity.recreate()
        }
    }
}
