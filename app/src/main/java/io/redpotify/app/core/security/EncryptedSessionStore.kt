package io.redpotify.app.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.webkit.CookieManager
import android.webkit.WebStorage
import io.redpotify.app.domain.model.SpotifySession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the Spotify web-session (`sp_dc` + short-lived access token) at rest using
 * Android Keystore AES-256-GCM inside `noBackupFilesDir`.
 * Sign-out performs a full cryptographic wipe: deletes the encrypted file, deletes the
 * Keystore key, and clears WebView cookies and storage.
 */
class EncryptedSessionStore(private val context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "redpotify_spotify_session_aes_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val IV_SIZE = 12
        private const val FILE_NAME = "spotify_session.enc"
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val sessionFile: File = File(context.noBackupFilesDir, FILE_NAME)

    private val _session = MutableStateFlow<SpotifySession?>(null)
    val session: StateFlow<SpotifySession?> = _session.asStateFlow()

    init {
        _session.value = loadEncryptedSync()
    }

    suspend fun saveSession(session: SpotifySession) = withContext(Dispatchers.IO) {
        writeEncrypted(session)
        _session.value = session
    }

    suspend fun updateProfile(userId: String?, displayName: String?, avatarUrl: String?) =
        withContext(Dispatchers.IO) {
            val current = _session.value ?: return@withContext
            val updated = current.copy(
                userId = userId ?: current.userId,
                displayName = displayName ?: current.displayName,
                avatarUrl = avatarUrl ?: current.avatarUrl
            )
            writeEncrypted(updated)
            _session.value = updated
        }

    suspend fun signOutAndWipe() = withContext(Dispatchers.IO) {
        _session.value = null
        runCatching {
            if (sessionFile.exists()) {
                // Overwrite bytes before unlinking
                sessionFile.writeBytes(ByteArray(sessionFile.length().toInt().coerceAtMost(4096)))
                sessionFile.delete()
            }
        }
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        }
        withContext(Dispatchers.Main) {
            runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.removeSessionCookies(null)
                cm.flush()
            }
            runCatching {
                WebStorage.getInstance().deleteAllData()
            }
        }
        runCatching {
            File(context.cacheDir, "WebView").deleteRecursively()
        }
    }

    private fun writeEncrypted(session: SpotifySession) {
        val plaintext = json.encodeToString(session).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val payload = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(ciphertext, 0, payload, iv.size, ciphertext.size)
        sessionFile.writeBytes(payload)
    }

    private fun loadEncryptedSync(): SpotifySession? {
        if (!sessionFile.exists()) return null
        return runCatching {
            val payload = sessionFile.readBytes()
            if (payload.size <= IV_SIZE) return null
            val iv = payload.copyOfRange(0, IV_SIZE)
            val ciphertext = payload.copyOfRange(IV_SIZE, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintext = cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
            json.decodeFromString<SpotifySession>(plaintext)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }
}
