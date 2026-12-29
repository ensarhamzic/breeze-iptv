package io.github.ensarhamzic.breeze

import android.app.Application

class BreezeApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
