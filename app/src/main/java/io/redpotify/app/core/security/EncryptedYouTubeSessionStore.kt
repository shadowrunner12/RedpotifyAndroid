package io.redpotify.app.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class YouTubeSession(
    val cookieHeader: String,
    val sapisid: String,
    val accountName: String? = null,
    val accountHandle: String? = null,
    val savedAtMs: Long = System.currentTimeMillis()
)

/**
 * Stores the user's YouTube cookies encrypted at rest using Android Keystore AES-256-GCM
 * in `noBackupFilesDir`, completely isolated from the Spotify session store.
 * Signing out overwrites and deletes the encrypted file.
 */
class EncryptedYouTubeSessionStore(context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "redpotify_yt_session_aes_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_LENGTH_BITS = 128
        private const val FILE_NAME = "yt_session.enc"
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val sessionFile = File(context.noBackupFilesDir, FILE_NAME)

    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<YouTubeSession?> = _session.asStateFlow()

    val isSignedIn: Boolean
        get() = _session.value?.cookieHeader?.isNotBlank() == true

    fun saveSession(session: YouTubeSession) {
        val bytes = json.encodeToString(session).toByteArray(Charsets.UTF_8)
        val encrypted = encrypt(bytes)
        sessionFile.parentFile?.mkdirs()
        val tmp = File(sessionFile.parentFile, "$FILE_NAME.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(sessionFile)) {
            sessionFile.writeBytes(encrypted)
            tmp.delete()
        }
        _session.value = session
    }

    fun updateProfile(accountName: String?, accountHandle: String?) {
        val current = _session.value ?: return
        saveSession(
            current.copy(
                accountName = accountName ?: current.accountName,
                accountHandle = accountHandle ?: current.accountHandle
            )
        )
    }

    fun signOutAndWipe() {
        _session.value = null
        runCatching {
            if (sessionFile.exists()) {
                val len = sessionFile.length().toInt().coerceIn(0, 131_072)
                if (len > 0) sessionFile.writeBytes(ByteArray(len))
                sessionFile.delete()
            }
        }
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        }
    }

    private fun loadSession(): YouTubeSession? {
        if (!sessionFile.exists()) return null
        return runCatching {
            val raw = sessionFile.readBytes()
            val decrypted = decrypt(raw)
            json.decodeFromString<YouTubeSession>(decrypted.toString(Charsets.UTF_8))
                .takeIf { it.cookieHeader.isNotBlank() }
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER).apply {
            init(spec)
        }.generateKey()
    }

    private fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        return ByteArray(iv.size + ciphertext.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(ciphertext, 0, this, iv.size, ciphertext.size)
        }
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > IV_LENGTH) { "Corrupt YouTube session blob" }
        val iv = blob.copyOfRange(0, IV_LENGTH)
        val ciphertext = blob.copyOfRange(IV_LENGTH, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        return cipher.doFinal(ciphertext)
    }
}
