package io.github.ensarhamzic.breeze.data

import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.db.Watch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodesTest {
    private fun episode(season: Int, number: Int, key: String = "$season.$number", name: String = "") =
        Episode(1, "s", key, season, number, name, null, null)

    private fun watch(key: String, position: Long, at: Long, duration: Long = 1_000_000) =
        Watch(1, SERIES, "s", key, position, duration, at)

    @Test fun seasons_and_episodes_are_in_order_and_specials_come_last() {
        val mixed = listOf(episode(2, 1), episode(0, 1), episode(1, 10), episode(1, 2), episode(1, 1))

        val seasons = bySeason(mixed)

        assertEquals(listOf(1, 2, 0), seasons.keys.toList())
        assertEquals(listOf(1, 2, 10), seasons.getValue(1).map { it.number })
    }

    @Test fun the_next_one_is_not_the_same_one_in_another_version() {
        val episodes = listOf(episode(1, 1), episode(1, 1, "again"), episode(1, 2))

        assertEquals("1.2", episodeAfter(episodes, "1.1")?.key)
        assertEquals("1.2", episodeAfter(episodes, "again")?.key)
        assertNull(episodeAfter(episodes, "1.2"))
        assertNull(episodeAfter(episodes, "gone"))
        // Without numbers they are all different.
        assertEquals("b", episodeAfter(listOf(episode(1, 0, "a"), episode(1, 0, "b")), "a")?.key)
    }

    @Test fun the_one_before_is_found_in_the_same_way() {
        val episodes = listOf(episode(1, 1), episode(1, 2), episode(1, 2, "again"), episode(2, 1))

        assertEquals("again", episodeBefore(episodes, "2.1")?.key)
        assertEquals("1.1", episodeBefore(episodes, "again")?.key)
        assertNull(episodeBefore(episodes, "1.1"))
    }

    @Test fun the_main_button_plays_the_right_one() {
        val episodes = listOf(episode(0, 1), episode(1, 1), episode(1, 2), episode(2, 1))
        fun choice(vararg watches: Watch) = episodeToPlay(episodes, watches.toList())?.let { it.episode.key to it.resumeMs }

        assertNull(episodeToPlay(emptyList(), emptyList()))
        assertEquals("1.1" to 0L, choice())
        assertEquals("1.2" to 495_000L, choice(watch("1.1", 990_000, 1), watch("1.2", 500_000, 2)))
        assertEquals("The last one that was watched counts", "1.1" to 495_000L, choice(watch("1.2", 500_000, 1), watch("1.1", 500_000, 2)))
        assertEquals("2.1" to 0L, choice(watch("1.2", 990_000, 1)))
        assertEquals("From the start after the end", "1.1" to 0L, choice(watch("0.1", 990_000, 1)))
        assertEquals("One that is gone does not count", "1.1" to 0L, choice(watch("gone", 500_000, 1)))
    }

    @Test fun an_episode_is_called_what_its_title_says() {
        val names = listOf(
            "Harbour S01E03 - The Storm" to "The Storm",
            "Harbour - S01 E03" to null,
            "The Storm" to "The Storm",
            "Harbour" to null,
            "" to null,
            "Harbour s1e3: Low Tide" to "Low Tide",
        )
        for ((name, title) in names) assertEquals(name, title, episodeTitle(episode(1, 3, name = name), "Harbour"))
    }

    @Test fun a_year_in_brackets_is_found_in_a_name() {
        assertEquals("2024", yearIn("Salt Harbour (2024)"))
        assertEquals("1999", yearIn("Paper Moons [1999] HD"))
        assertNull(yearIn("Room 2024"))
        assertNull(yearIn("Dry Season (4K)"))
    }
}
