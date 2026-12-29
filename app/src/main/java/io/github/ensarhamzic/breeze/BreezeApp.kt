package io.github.ensarhamzic.breeze

import android.app.Activity
import android.app.Application
import android.os.Bundle

open class BreezeApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(OpenWatcher(left = { container.appLeft() }) { container.appOpened() })
        container.keepRefreshScheduled()
    }
}

/**
 * Calls [opened] when the app comes to the screen, at first and after it was in the background, and
 * [left] when it goes there. An activity that is created again, as on rotation, does not count.
 */
class OpenWatcher(private val left: () -> Unit = {}, private val opened: () -> Unit) : Application.ActivityLifecycleCallbacks {
    private var started = 0
    private var recreating = false

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0 && !recreating) opened()
        recreating = false
    }

    override fun onActivityStopped(activity: Activity) {
        started--
        recreating = activity.isChangingConfigurations
        if (started == 0 && !recreating) left()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
