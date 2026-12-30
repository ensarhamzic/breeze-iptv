package io.github.ensarhamzic.breeze.ui.playlist

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LicensesTest {
    private fun text(license: License) = readLicense(RuntimeEnvironment.getApplication().resources, license)

    /** A library that is added must also be named to the person. */
    @Test fun every_library_of_the_app_is_listed() {
        val modules = Regex("""^(\S+) = \{ module = "([^:"]+):""", RegexOption.MULTILINE)
            .findAll(File("../gradle/libs.versions.toml").readText())
            .associate { it.groupValues[1].replace('-', '.') to it.groupValues[2] }
        val used = Regex("""^\s+implementation\((?:platform\()?libs\.([a-z0-9.]+)\)""", RegexOption.MULTILINE)
            .findAll(File("build.gradle.kts").readText()).map { modules.getValue(it.groupValues[1]) }.toSet()
        assertTrue(used.toString(), used.size > 10)

        val missing = used.filterNot { group -> parts.any { part -> part.groups.any { group == it || group.startsWith("$it.") } } }

        assertEquals(emptyList<String>(), missing)
    }

    @Test fun the_texts_are_those_of_the_project() {
        fun file(path: String) = File("../$path").readText().replace("\r\n", "\n")
        assertEquals(file("LICENSE"), text(License.GPL))
        assertEquals(file("licenses/Onest-OFL.txt"), text(License.OFL))
        assertTrue("Apache License" in text(License.APACHE))
        assertTrue("Redistribution and use" in text(License.BSD))
    }

    @Test fun lines_are_joined_to_paragraphs() {
        assertEquals(listOf("One two", "Three"), paragraphs("   One\n   two\n\n \nThree\n"))
    }
}
