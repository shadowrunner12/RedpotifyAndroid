package io.redpotify.app.data.youtube

import io.redpotify.app.player.BufferingWatchdog
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class YouTubePlaybackReliabilityTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `probeStream returns 415 for UMP or HTML and 502 for empty body`() {
        val client = OkHttpClient.Builder().build()
        val url = server.url("/videoplayback?c=ANDROID_VR").toString()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.yt-ump")
                .setBody("ump-bytes")
        )
        assertEquals(415, YouTubePlaybackHttp.probeStream(client, url, "test-ua"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html")
                .setBody("<html></html>")
        )
        assertEquals(415, YouTubePlaybackHttp.probeStream(client, url, "test-ua"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/mp4")
                .setBody(Buffer())
        )
        assertEquals(502, YouTubePlaybackHttp.probeStream(client, url, "test-ua"))
    }

    @Test
    fun `probeStream falls back from clean GET Range to range param rn and POST on 403`() {
        val recorded = Collections.synchronizedList(mutableListOf<RecordedRequest>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                return if (recorded.size == 1) {
                    MockResponse().setResponseCode(403)
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "audio/mp4")
                        .setBody("audio-bytes-ok")
                }
            }
        }

        val client = OkHttpClient.Builder().build()
        val webUrl = server.url("/videoplayback?c=WEB&expire=9999999999").toString()
        val code = YouTubePlaybackHttp.probeStream(client, webUrl, "test-ua")

        assertEquals(206, code) // normalized 200 -> 206 when `&range=` is used
        assertEquals(2, recorded.size)
        assertEquals("GET", recorded[0].method)
        assertEquals("bytes=0-1023", recorded[0].getHeader("Range"))
        assertEquals("POST", recorded[1].method)
        assertTrue(recorded[1].path.orEmpty().contains("range=0-1023"))
        assertTrue(recorded[1].path.orEmpty().contains("rn="))
        val bodyBytes = recorded[1].body.readByteArray()
        assertEquals(2, bodyBytes.size)
        assertEquals(0x78.toByte(), bodyBytes[0])
        assertEquals(0x00.toByte(), bodyBytes[1])
    }

    @Test
    fun `awaitCancellable cancels in-flight OkHttp call on timeout`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("delayed")
                .setBodyDelay(5, TimeUnit.SECONDS)
        )
        val client = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(server.url("/slow")).build()

        val startMs = System.currentTimeMillis()
        val result = withTimeoutOrNull(250L) {
            client.awaitCancellableUse(req) { it.body?.string() }
        }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertNull(result)
        assertTrue("Expected fast cancellation (<1500ms), got ${elapsedMs}ms", elapsedMs < 1500L)
    }

    @Test
    fun `lastWorkingClient is tried first on subsequent InnerTube resolves`() = runBlocking {
        val seenClientIds = Collections.synchronizedList(mutableListOf<String>())
        val streamUrl = server.url("/videoplayback?c=IOS").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/youtubei/v1/visitor_id")) {
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"responseContext":{"visitorData":"vis-test"}}""")
                }
                if (path.startsWith("/youtubei/v1/player")) {
                    val clientId = request.getHeader("X-Youtube-Client-Name").orEmpty()
                    seenClientIds.add(clientId)
                    return if (clientId == "5") { // IOS
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "playabilityStatus": {"status": "OK"},
                              "videoDetails": {"title": "Test", "author": "Artist", "lengthSeconds": "180"},
                              "streamingData": {
                                "adaptiveFormats": [
                                  {"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "url": "$streamUrl"}
                                ]
                              }
                            }
                            """.trimIndent()
                        )
                    } else {
                        MockResponse().setResponseCode(200).setBody(
                            """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"blocked"}}"""
                        )
                    }
                }
                return MockResponse()
                    .setResponseCode(206)
                    .addHeader("Content-Type", "audio/mp4")
                    .setBody("0123456789")
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            initNewPipe = false
        )

        val first = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true)
        assertTrue(first.isSuccess)
        assertEquals("ios", extractor.lastWorkingClient)
        assertTrue("First resolve should try other clients before IOS", seenClientIds.first() != "5")

        seenClientIds.clear()
        val second = extractor.resolveAudioStreams("abcdefghijk", forceRefresh = true)
        assertTrue(second.isSuccess)
        assertEquals("Second resolve must try lastWorkingClient (IOS=5) first", "5", seenClientIds.first())
    }

    @Test
    fun `NewPipe fallback always runs after InnerTube fails inside budget`() = runBlocking {
        val fallbackCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setResponseCode(403)
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { vid ->
                fallbackCalls.incrementAndGet()
                Result.success(
                    ResolvedAudioStreams(
                        videoId = vid,
                        title = "Fallback Track",
                        uploader = "Uploader",
                        durationSecs = 120L,
                        audioStreams = listOf(
                            AudioStreamOption(
                                url = "https://example.com/audio.m4a",
                                bitrateKbps = 128,
                                mimeType = "audio/mp4"
                            )
                        )
                    )
                )
            },
            initNewPipe = false
        )

        val res = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true, totalBudgetMs = 6_000L)
        assertTrue(res.isSuccess)
        assertEquals(1, fallbackCalls.get())
        assertEquals("newpipe", extractor.lastWorkingClient)
        assertNotNull(res.getOrNull()?.audioStreams?.firstOrNull())
        assertNull(res.getOrNull()?.audioStreams?.firstOrNull()?.dashManifestXml)
    }

    @Test
    fun `BufferingWatchdog detects initial and rebuffer stalls and resets on progress`() {
        val watchdog = BufferingWatchdog(initialThresholdTicks = 3, rebufferThresholdTicks = 4)

        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 0L))
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 0L))
        assertTrue(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 0L))

        // Mid-playback stall at 5000ms
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 5000L))
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 5000L))
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 5000L))
        // Progress resets counter
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 6000L))
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 6000L))
        assertFalse(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 6000L))
        assertTrue(watchdog.onTick(isBuffering = true, playWhenReady = true, isPlaying = false, isOffline = false, hasStream = true, hasError = false, currentPositionMs = 6000L))
    }
}
