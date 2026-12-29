package io.github.ensarhamzic.breeze.data

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun a_damaged_file_starts_over() = runBlocking {
        val file = File(folder.root, "settings.preferences_pb").apply { writeBytes(ByteArray(64) { -1 }) }
        val job = Job()
        val store = settingsStore(CoroutineScope(Dispatchers.IO + job)) { file }

        assertEquals(Settings(), store.settings.first())
        store.update { it.copy(activePlaylist = 7) }
        assertEquals(Settings(7), store.settings.first())
        job.cancelAndJoin()
    }
}
