package io.github.ensarhamzic.breeze

import android.content.Context
import androidx.room.Room
import io.github.ensarhamzic.breeze.data.db.BreezeDb

/** The one place where the parts of the app are created and connected. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val db: BreezeDb by lazy {
        Room.databaseBuilder(appContext, BreezeDb::class.java, "breeze.db").build()
    }
}
