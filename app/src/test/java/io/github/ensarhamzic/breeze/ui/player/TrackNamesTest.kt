package io.github.ensarhamzic.breeze.ui.player

import io.github.ensarhamzic.breeze.playback.Track
import io.github.ensarhamzic.breeze.playback.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrackNamesTest {
    private fun names(vararg tracks: Pair<String?, String?>) = trackNames(
        tracks.mapIndexed { i, (language, label) -> Track("0:$i", TrackKind.AUDIO, language, label, false, true) },
    ) { "Track $it" }

    @Test fun languages_are_in_english() =
        assertEquals(listOf("Serbian", "German", "English"), names("sr" to null, "de" to null, "en-GB" to null))

    @Test fun what_names_no_language_is_numbered() = assertEquals(
        listOf("English", "Track 2", "Track 3", "Track 4", "Track 5"),
        names("en" to null, null to null, "und" to null, "xqz" to null, "" to " "),
    )

    @Test fun a_label_helps_without_a_language_and_between_two_of_the_same() {
        assertEquals(listOf("Stadium", "Track 2"), names(null to "Stadium", "mul" to null))
        assertEquals(
            listOf("English (Commentary)", "English (Track 2)", "French"),
            names("en" to "Commentary", "en" to null, "fr" to "Main"),
        )
    }
}
