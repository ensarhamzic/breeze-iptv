package io.github.ensarhamzic.breeze.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTextTest {
    @Test
    fun strips_marks() {
        assertEquals("sport", searchText("Šport"))
        assertEquals("dakovo", searchText("Đakovo"))
        assertEquals("lodz", searchText("Łódź"))
    }

    @Test
    fun lowercases_and_replaces_letters_that_do_not_decompose() {
        assertEquals("ex yu: cevapi zurnal tv 2 o", searchText("EX YU: Ćevapi ŽURNAL TV 2 Ø"))
    }

    private fun found(name: String, query: String) = foundIn(name, searchWords(query)).map { name.substring(it) }

    @Test
    fun what_was_found_is_marked_in_the_name_as_it_is_written() {
        assertEquals(listOf("Šport"), found("Šport Klub", "sport"))
        assertEquals(listOf("Šport"), found("EX YU: Šport Klub", "ŠPORT"))
        assertEquals("Accents of their own", listOf("S\u030Cport"), found("S\u030Cport Klub", "sport"))
        assertEquals("The last letter has one", listOf("Noc\u0301"), found("Noc\u0301 TV", "noc"))
        assertEquals("One sign for two letters", listOf("ᴴᴰ"), found("HRT ᴴᴰ", "hd"))
        assertEquals("Two signs for one letter", listOf("\uD835\uDC12"), found("\uD83D\uDCFA \uD835\uDC12", "s"))
    }

    @Test
    fun every_word_is_marked_where_it_is_first() {
        assertEquals(listOf("Klub", "2"), found("Šport Klub 2 Klub", "2 klub"))
        assertEquals("They overlap", listOf("Sport"), found("Sport", "spo port"))
        assertEquals(emptyList<String>(), found("Sport", "x"))
        assertEquals(emptyList<String>(), found("Sport", "  "))
        assertEquals(emptyList<String>(), found("", "a"))
    }

    @Test
    fun matches_decorated_letters() {
        assertEquals("hrt hd", searchText("HRT ᴴᴰ"))
        assertEquals("istanbul", searchText("İstanbul"))
        assertEquals("οδοσ", searchText("ΟΔΟΣ"))
    }
}
