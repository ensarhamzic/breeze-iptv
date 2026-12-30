package io.github.ensarhamzic.breeze.data

import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Watch

/** Season 0 is where specials are put, and nobody begins with those. */
private fun seasonOrder(season: Int) = if (season == 0) Int.MAX_VALUE else season

/** Episodes with the same number stay in the order they are in. */
fun inOrder(episodes: List<Episode>): List<Episode> =
    episodes.sortedWith(compareBy({ seasonOrder(it.season) }, { it.number }))

/** The seasons in order, each with its episodes in order. */
fun bySeason(episodes: List<Episode>): Map<Int, List<Episode>> = inOrder(episodes).groupBy { it.season }

/** What comes after the episode with [key]. Another version of that same one is passed over. */
fun episodeAfter(episodes: List<Episode>, key: String): Episode? = following(inOrder(episodes), key)

/** The same in the other direction. */
fun episodeBefore(episodes: List<Episode>, key: String): Episode? = following(inOrder(episodes).asReversed(), key)

private fun following(ordered: List<Episode>, key: String): Episode? {
    val index = ordered.indexOfFirst { it.key == key }
    if (index < 0) return null
    val current = ordered[index]
    // Without a number nothing says that two are the same.
    return ordered.drop(index + 1).firstOrNull { it.number == 0 || it.season != current.season || it.number != current.number }
}

/** [resumeMs] is 0 to play it from its beginning. */
data class EpisodeToPlay(val episode: Episode, val resumeMs: Long)

/** The one to go on with: that which was watched last, or the next one if that was finished. */
fun episodeToPlay(episodes: List<Episode>, watches: List<Watch>): EpisodeToPlay? {
    val byKey = watches.associateBy { it.episodeKey }
    val last = episodes.mapNotNull { byKey[it.key] }.maxByOrNull { it.watchedAt }
    val episode = when {
        last == null -> null
        last.isFinished -> episodeAfter(episodes, last.episodeKey)
        else -> episodes.first { it.key == last.episodeKey }
    } ?: inOrder(episodes).firstOrNull() ?: return null
    return EpisodeToPlay(episode, byKey[episode.key]?.resumeMs ?: 0)
}

private val episodeMark = Regex("""(?i)(?<![a-z0-9])S\d{1,3}\s?E\d{1,4}(?!\d)""")

/** Servers put the name of the series and the number in front of the title. Null if nothing else is left. */
fun episodeTitle(episode: Episode, seriesName: String): String? {
    val name = episode.name.trim()
    val mark = episodeMark.find(name)
    val title = if (mark == null) name else name.substring(mark.range.last + 1).trim { it.isWhitespace() || it in "-–—:|." }
    return title.takeUnless { it.isEmpty() || it.equals(seriesName.trim(), ignoreCase = true) }
}

private val yearInBrackets = Regex("""[(\[]((?:19|20)\d{2})[)\]]""")

fun yearIn(name: String): String? = yearInBrackets.findAll(name).lastOrNull()?.groupValues?.get(1)
