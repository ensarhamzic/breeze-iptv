package io.github.ensarhamzic.breeze

import android.content.Context

/** The one place where the parts of the app are created and connected. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
}
