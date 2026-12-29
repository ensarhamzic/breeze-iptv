package io.github.ensarhamzic.breeze.data.playlist

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretBox {
    fun seal(text: String): ByteArray

    /** Throws [SecretLostException] if [data] can no longer be read. */
    fun open(data: ByteArray): String
}

/** The key is gone or the data is damaged, so the login has to be entered again. */
class SecretLostException : Exception("The saved login cannot be read")

private const val PROVIDER = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128

/** AES-256-GCM with a key that never leaves the Android Keystore. The IV is stored in front. */
class KeystoreSecretBox(private val alias: String = "breeze.secrets") : SecretBox {
    override fun seal(text: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The keystore picks a new random IV every time.
        cipher.init(Cipher.ENCRYPT_MODE, key() ?: createKey())
        return cipher.iv + cipher.doFinal(text.toByteArray())
    }

    override fun open(data: ByteArray): String {
        if (data.size < IV_BYTES + TAG_BITS / 8) throw SecretLostException()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = GCMParameterSpec(TAG_BITS, data, 0, IV_BYTES)
            cipher.init(Cipher.DECRYPT_MODE, key() ?: throw SecretLostException(), iv)
            String(cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES))
        } catch (e: GeneralSecurityException) {
            throw SecretLostException()
        } catch (e: ProviderException) {
            // How a broken keystore shows on some devices.
            throw SecretLostException()
        } catch (e: IOException) {
            // The keystore could not be loaded.
            throw SecretLostException()
        }
    }

    private fun key(): SecretKey? =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as SecretKey?

    /** Looks again under the lock, so that two first uses cannot replace each other's key. */
    @Synchronized
    private fun createKey(): SecretKey = key() ?: KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        .apply {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }
        .generateKey()
}
