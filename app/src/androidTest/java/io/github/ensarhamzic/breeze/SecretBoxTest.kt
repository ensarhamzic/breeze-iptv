package io.github.ensarhamzic.breeze

import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class SecretBoxTest {
    // Its own key, so that the app's saved logins are left alone.
    private val box = KeystoreSecretBox(ALIAS)

    @After fun removeKey() = KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        deleteEntry(ALIAS)
    }

    @Test fun opens_what_it_sealed() {
        for (text in listOf("", "demo secret šđ", "x".repeat(10_000))) {
            assertEquals(text, KeystoreSecretBox(ALIAS).open(box.seal(text)))
        }
    }

    @Test fun each_seal_differs_and_hides_the_text() {
        val first = box.seal("secret")
        val second = box.seal("secret")

        assertFalse(first.contentEquals(second))
        assertFalse("secret" in String(first, Charsets.ISO_8859_1))
    }

    @Test fun damaged_data_is_lost() {
        val sealed = box.seal("secret")
        val changed = sealed.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }

        for (data in listOf(changed, sealed.copyOf(sealed.size - 1), ByteArray(5), ByteArray(0))) {
            assertThrows(SecretLostException::class.java) { box.open(data) }
        }
    }

    @Test fun missing_key_is_lost() {
        val sealed = box.seal("secret")
        removeKey()

        assertThrows(SecretLostException::class.java) { box.open(sealed) }
    }

    private companion object {
        const val ALIAS = "breeze.test"
    }
}
