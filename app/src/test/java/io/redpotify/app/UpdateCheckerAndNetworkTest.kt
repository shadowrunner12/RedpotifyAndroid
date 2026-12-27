package io.redpotify.app

import io.redpotify.app.core.network.NetworkDiagnostics
import io.redpotify.app.core.network.RetryBackoffInterceptor
import io.redpotify.app.data.updater.UpdateChecker
import io.redpotify.app.domain.model.ReleaseAssetInfo
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateCheckerAndNetworkTest {

    @Test
    fun comparesSemverAndSelectsAbiAsset() {
        assertTrue(UpdateChecker.isNewerVersion("0.2.0", "0.1.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.0", "0.9.9"))
        assertFalse(UpdateChecker.isNewerVersion("0.1.0", "0.1.0"))
        assertFalse(UpdateChecker.isNewerVersion("0.1.0", "0.2.0"))

        val assets = listOf(
            ReleaseAssetInfo("Redpotify-v0.2.0-universal.apk", "https://example/uni.apk", 100),
            ReleaseAssetInfo("Redpotify-v0.2.0-arm64-v8a.apk", "https://example/arm64.apk", 90),
            ReleaseAssetInfo("SHA256SUMS.txt", "https://example/SHA256SUMS.txt", 10)
        )
        assertEquals(
            "Redpotify-v0.2.0-arm64-v8a.apk",
            UpdateChecker.selectAssetForAbis(assets, arrayOf("arm64-v8a", "armeabi-v7a"))?.name
        )
        assertEquals(
            "Redpotify-v0.2.0-universal.apk",
            UpdateChecker.selectAssetForAbis(assets, arrayOf("x86_64"))?.name
        )
    }

    @Test
    fun checksGitHubReleaseAndParsesSha256SumsWithMockWebServer() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val sumsUrl = server.url("/SHA256SUMS.txt").toString()
            val apkUrl = server.url("/Redpotify-v0.2.0-arm64-v8a.apk").toString()
            val validHash = "a".repeat(64)

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "tag_name": "v0.2.0",
                          "html_url": "https://github.com/shadowrunner12/RedpotifyAndroid/releases/tag/v0.2.0",
                          "body": "Test changelog",
                          "assets": [
                            {"name": "Redpotify-v0.2.0-arm64-v8a.apk", "browser_download_url": "$apkUrl", "size": 1234},
                            {"name": "SHA256SUMS.txt", "browser_download_url": "$sumsUrl", "size": 90}
                          ]
                        }
                        """.trimIndent()
                    )
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("$validHash  Redpotify-v0.2.0-arm64-v8a.apk\n")
            )

            val checker = UpdateChecker(
                okHttpClientProvider = { OkHttpClient() },
                latestReleaseApiUrl = server.url("/releases/latest").toString(),
                currentVersionProvider = { "0.1.0" },
                supportedAbisProvider = { arrayOf("arm64-v8a") }
            )

            val info = checker.checkForUpdates().getOrThrow()
            assertTrue(info.updateAvailable)
            assertEquals("0.2.0", info.latestVersion)
            assertEquals(validHash, info.expectedSha256)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesTransient503WithBackoff() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

            val waits = mutableListOf<Long>()
            val client = OkHttpClient.Builder()
                .addInterceptor(RetryBackoffInterceptor(maxRetries = 2, initialDelayMs = 100L) { waits.add(it) })
                .build()

            client.newCall(Request.Builder().url(server.url("/ping")).build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ok", resp.body?.string())
            }
            assertEquals(listOf(100L), waits)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun redactsSecretsFromDiagnosticText() {
        val raw = "Failed with sp_dc=AQBsecret1234567890 and Bearer eyJabc.def.ghi and http://user:pass@127.0.0.1:8080"
        val clean = NetworkDiagnostics.redactSecrets(raw)
        assertFalse(clean.contains("AQBsecret"))
        assertFalse(clean.contains("eyJabc"))
        assertFalse(clean.contains("user:pass"))
    }

    @Test
    fun computesFileSha256Deterministically() {
        val tmp = File.createTempFile("redpotify_hash", ".bin")
        try {
            tmp.writeText("redpotify")
            val hash = UpdateChecker.computeFileSha256(tmp)
            assertEquals(64, hash.length)
        } finally {
            tmp.delete()
        }
    }
}
