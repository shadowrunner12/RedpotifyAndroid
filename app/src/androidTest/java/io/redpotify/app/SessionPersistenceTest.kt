package io.redpotify.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.redpotify.app.core.security.EncryptedSessionStore
import io.redpotify.app.core.security.EncryptedYouTubeSessionStore
import io.redpotify.app.core.security.YouTubeSession
import io.redpotify.app.domain.model.SpotifySession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies that both Spotify (`sp_dc`) and YouTube encrypted sessions survive cold reload /
 * app restart using the same Android Keystore aliases and `noBackupFilesDir` encrypted blobs.
 */
@RunWith(AndroidJUnit4::class)
class SessionPersistenceTest {

    @Test
    fun spotifyAndYouTubeEncryptedSessionsSurviveStoreReload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        val spStore1 = EncryptedSessionStore(context)
        val ytStore1 = EncryptedYouTubeSessionStore(context)

        val spSession = SpotifySession(
            spDc = "test_sp_dc_token_value",
            accessToken = "test_access_token",
            expiresAtMs = System.currentTimeMillis() + 3_600_000L,
            userId = "test_user",
            displayName = "Test Listener"
        )
        val ytSession = YouTubeSession(
            cookieHeader = "SID=test_sid; SAPISID=test_sap; __Secure-3PSID=test_3psid",
            sapisid = "test_sap",
            accountName = "Test YT Account",
            accountHandle = "@test"
        )

        try {
            spStore1.saveSession(spSession)
            ytStore1.saveSession(ytSession)

            // Cold re-instantiation (same as process restart / post-APK-upgrade launch)
            val spStore2 = EncryptedSessionStore(context)
            val ytStore2 = EncryptedYouTubeSessionStore(context)

            val loadedSp = spStore2.session.value
            val loadedYt = ytStore2.session.value
            assertNotNull("Spotify session must survive reload", loadedSp)
            assertNotNull("YouTube session must survive reload", loadedYt)
            assertEquals(spSession.spDc, loadedSp!!.spDc)
            assertEquals(spSession.userId, loadedSp.userId)
            assertEquals(ytSession.cookieHeader, loadedYt!!.cookieHeader)
            assertEquals(ytSession.sapisid, loadedYt.sapisid)
            assertEquals(ytSession.accountName, loadedYt.accountName)
        } finally {
            spStore1.signOutAndWipe()
            ytStore1.signOutAndWipe()
        }
    }
}
