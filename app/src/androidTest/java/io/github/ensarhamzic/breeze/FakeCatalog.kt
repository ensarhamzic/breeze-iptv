package io.github.ensarhamzic.breeze

import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.searchText
import kotlin.random.Random

/** Made-up channels that look like a provider's list: the same ones on every run. */
object FakeCatalog {
    const val PLAYLIST_ID = 1L

    private val prefixes = listOf("EX YU: ", "HR: ", "SRB: ", "BIH: ", "UK: ", "DE: ", "US: ", "FR: ", "TR: ", "|AL| ")
    private val brands = listOf(
        "HRT", "Šport Klub", "Arena Sport", "Eurosport", "RTL", "Nova", "Pink", "Hayat", "Face TV",
        "Đakovo TV", "Łódź Info", "Češka Televize", "The History Channel", "The Voice", "Discovery",
        "Nat Geo Wild", "Kino Svijet", "Dječji Program", "Sky Cinema Premiere", "beIN Sports",
    )
    private val qualities = listOf("", " HD", " FHD", " 4K", " SD", " HEVC")
    private val notes = listOf(" (rezervni)", " [samo utakmice]", " MULTI-SUB", " 50fps")
    private const val LONG_NOTE =
        " | prijenos uživo samo za vrijeme utakmica, ostalim danima program nije dostupan na ovom kanalu"

    fun items(count: Int): Sequence<Item> = (0 until count).asSequence().map(::item)

    private fun item(index: Int): Item {
        val random = Random(index)
        val name = buildString {
            append(prefixes.random(random))
            append(brands.random(random))
            append(' ').append(random.nextInt(1, 13))
            append(qualities.random(random))
            if (random.nextInt(3) == 0) append(notes.random(random))
            if (index % 500 == 0) append(LONG_NOTE)
        }
        return Item(
            playlistId = PLAYLIST_ID,
            type = ItemType.LIVE,
            // In mixed order, as in an M3U list. The multiplier is odd, so no two are the same.
            key = "%016x".format(index * -0x61c8864680b583ebL),
            name = name,
            searchName = searchText(name),
            logo = "http://example.test:8080/logo/$index.png",
            categoryKey = (index % 300).toString(),
            position = index,
            epgId = "channel$index.test",
            ext = "ts",
            url = null,
        )
    }
}
