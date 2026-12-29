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

    @Test
    fun matches_decorated_letters() {
        assertEquals("hrt hd", searchText("HRT ᴴᴰ"))
        assertEquals("istanbul", searchText("İstanbul"))
        assertEquals("οδοσ", searchText("ΟΔΟΣ"))
    }
}
