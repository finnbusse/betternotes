package de.finnbusse.betternotes.feature.settings.backup

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the server password before it is stored. Behind an interface so JVM tests can use a
 * fake; on devices it is [KeystoreCipher].
 */
interface SecretCipher {
    /** Encrypts [plain]; throws when no key is available. */
    fun encrypt(plain: ByteArray): ByteArray

    /** Decrypts [data]; null when it cannot be decrypted (another device, key gone). */
    fun decrypt(data: ByteArray): ByteArray?
}

/**
 * AES-GCM with a key that lives in the Android Keystore and never leaves it. The key is not part
 * of any backup or device transfer, so a password moved to another device cannot be decrypted
 * there and is asked for again.
 */
class KeystoreCipher(private val alias: String = "betternotes_server_password") : SecretCipher {
    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(data: ByteArray): ByteArray? = runCatching {
        if (data.size <= IV_BYTES) return null
        val key = key(create = false) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, IV_BYTES))
        cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
    }.getOrNull()

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/** Address forms for IServ school servers, derived from the school's domain. */
object IServ {
    /** The folder holding a user's own files on IServ. */
    const val FILES = "Files"

    /**
     * Both known WebDAV addresses for [domain] ("schule.de", or a pasted address): the current
     * `https://webdav.<domain>/` and the older `https://<domain>/webdav/`.
     */
    fun candidates(domain: String): List<String> {
        val host = domain.trim()
            .removePrefix("https://").removePrefix("http://")
            .substringBefore('/')
            .removePrefix("webdav.")
            .lowercase()
        if (host.isEmpty() || host.any { it.isWhitespace() }) return emptyList()
        return listOf("https://webdav.$host/", "https://$host/webdav/")
    }
}
