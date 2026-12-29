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
        val streamUrl = server.url("/videoplayback?c=VISIONOS").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/watch")) {
                    return MockResponse().setResponseCode(200).setBody("<html></html>")
                }
                if (path.startsWith("/youtubei/v1/visitor_id")) {
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"responseContext":{"visitorData":"vis-test"}}""")
                }
                if (path.startsWith("/youtubei/v1/player")) {
                    val clientId = request.getHeader("X-Youtube-Client-Name").orEmpty()
                    seenClientIds.add(clientId)
                    return if (clientId == "101") { // VISIONOS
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
        assertEquals("visionos", extractor.lastWorkingClient)
        assertEquals("First resolve should try tv_samsung (7) before visionos (101)", "7", seenClientIds.first())

        seenClientIds.clear()
        val second = extractor.resolveAudioStreams("abcdefghijk", forceRefresh = true)
        assertTrue(second.isSuccess)
        assertEquals("Second resolve must try lastWorkingClient (visionos=101) first", "101", seenClientIds.first())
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

    @Test
    fun `extractClientParam and extractIpParam handle path-based videoplayback URLs and preserve client UA`() {
        val url = server.url("/videoplayback/id/abc123/c/IOS/ip/1.2.3.4/seg.m4s")
        assertEquals("IOS", YouTubePlaybackHttp.extractClientParam(url))
        assertEquals("1.2.3.4", YouTubePlaybackHttp.extractIpParam(url))

        // Generic Firefox fallback must NOT shadow explicit client UA
        YouTubePlaybackHttp.registerStreamUserAgent(url.toString(), OkHttpDownloader.USER_AGENT)
        val resolvedUa = YouTubePlaybackHttp.resolveUserAgent(url.toString())
        assertTrue("Expected iOS UA, got $resolvedUa", resolvedUa.contains("com.google.ios.youtube"))
    }

    @Test
    fun `probeHlsChainCancellable rejects dead 403 chunk and accepts playable chunk`() = runBlocking {
        val masterUrl = server.url("/master.m3u8").toString()
        val variantUrl = server.url("/variant.m3u8").toString()
        val chunkUrl = server.url("/videoplayback/id/abc/itag/234/seg.ts").toString()
        var chunkCode = 403

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path == "/master.m3u8" ->
                        MockResponse().setResponseCode(200).setBody("#EXTM3U\n$variantUrl\n")
                    request.path == "/variant.m3u8" ->
                        MockResponse().setResponseCode(200).setBody("#EXTM3U\n$chunkUrl\n")
                    request.path?.startsWith("/videoplayback") == true ->
                        MockResponse().setResponseCode(chunkCode)
                            .addHeader("Content-Type", "audio/mp4")
                            .setBody(if (chunkCode == 200) "audio-chunk" else "")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = OkHttpClient.Builder().build()
        assertFalse(YouTubePlaybackHttp.probeHlsChainCancellable(client, masterUrl, "test-ua", isGapis = true))

        chunkCode = 200
        assertTrue(YouTubePlaybackHttp.probeHlsChainCancellable(client, masterUrl, "test-ua", isGapis = true))
    }

    @Test
    fun `resolveViaInnerTube does not accept unprobed HLS when chunk returns 403 or poison lastWorkingClient`() = runBlocking {
        val masterUrl = server.url("/api/manifest/hls_playlist/master.m3u8").toString()
        val variantUrl = server.url("/variant.m3u8").toString()
        val deadAudioUrl = server.url("/videoplayback?c=IOS&ip=1.2.3.4").toString()
        val deadChunkUrl = server.url("/videoplayback/id/xyz/seg.ts").toString()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/youtubei/v1/visitor_id") ->
                        MockResponse().setResponseCode(200).setBody("""{"responseContext":{"visitorData":"v"}}""")
                    p.startsWith("/youtubei/v1/player") ->
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "playabilityStatus": {"status": "OK"},
                              "videoDetails": {"title": "T", "author": "A", "lengthSeconds": "100"},
                              "streamingData": {
                                "hlsManifestUrl": "$masterUrl",
                                "adaptiveFormats": [
                                  {"itag": 140, "mimeType": "audio/mp4", "bitrate": 128000, "url": "$deadAudioUrl"}
                                ]
                              }
                            }
                            """.trimIndent()
                        )
                    p.startsWith("/api/manifest/hls_playlist/master.m3u8") ->
                        MockResponse().setResponseCode(200).setBody("#EXTM3U\n$variantUrl\n")
                    p == "/variant.m3u8" ->
                        MockResponse().setResponseCode(200).setBody("#EXTM3U\n$deadChunkUrl\n")
                    else -> MockResponse().setResponseCode(403)
                }
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { Result.failure(IllegalStateException("no fallback")) },
            initNewPipe = false
        )

        val result = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true, totalBudgetMs = 6_000L)
        assertTrue(result.isFailure)
        assertNull("Broken HLS client must NOT be saved as lastWorkingClient", extractor.lastWorkingClient)
    }

    @Test
    fun `fastFailLoadErrorPolicy refuses retries on non-retryable HTTP codes`() {
        for (code in listOf(403, 404, 410, 415, 451)) {
            assertTrue("Expected HTTP $code to be non-retryable", YouTubePlaybackHttp.isNonRetryableHttpCode(code))
        }
        assertFalse(YouTubePlaybackHttp.isNonRetryableHttpCode(500))
        assertFalse(YouTubePlaybackHttp.isNonRetryableHttpCode(503))

        // Generic IOException still delegates to ExoPlayer's default backoff
        val delay = YouTubePlaybackHttp.resolveRetryDelayMs(java.io.IOException("transient")) { 1234L }
        assertEquals(1234L, delay)
    }

    @Test
    fun `signed in resolve sends ytcfg headers and tries tv_downgraded first without blaming cookies for anon LOGIN_REQUIRED`() = runBlocking {
        val seenClientIds = Collections.synchronizedList(mutableListOf<String>())
        val recordedTvHeaders = Collections.synchronizedList(mutableListOf<RecordedRequest>())
        val session = io.redpotify.app.core.security.YouTubeSession(
            cookieHeader = "SID=sid_val; SAPISID=sap_val; __Secure-3PSID=s3_val",
            sapisid = "sap_val"
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                if (p.startsWith("/watch")) {
                    return MockResponse().setResponseCode(200).setBody(
                        """
                        <html><script>ytcfg.set({"VISITOR_DATA":"vis_from_cfg","DATASYNC_ID":"delegated_123||user_456","SESSION_INDEX":2,"INNERTUBE_CLIENT_VERSION":"2.20260901.00.00","STS":20802001,"PLAYER_JS_URL":"/s/player/e03ac44d/player_es6_tcl.vflset/en_US/base.js","LOGGED_IN":true});</script></html>
                        """.trimIndent()
                    )
                }
                if (p.startsWith("/youtubei/v1/visitor_id")) {
                    return MockResponse().setResponseCode(200).setBody("""{"responseContext":{"visitorData":"v"}}""")
                }
                if (p.startsWith("/youtubei/v1/player")) {
                    val clientId = request.getHeader("X-Youtube-Client-Name").orEmpty()
                    seenClientIds.add(clientId)
                    if (clientId == "7" && request.getHeader("Cookie") != null) {
                        recordedTvHeaders.add(request)
                    }
                    return if (request.getHeader("Cookie") != null) {
                        MockResponse().setResponseCode(403)
                    } else {
                        MockResponse().setResponseCode(200).setBody(
                            """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
                        )
                    }
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            ytSessionProvider = { session },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { Result.failure(IllegalStateException("NewPipe audio probe HTTP 403")) },
            initNewPipe = false
        )

        val res = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true, totalBudgetMs = 8_000L)
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as? io.redpotify.app.core.diagnostics.PlaybackExtractionException
        assertNotNull("Expected PlaybackExtractionException", ex)
        val msg = ex!!.message.orEmpty()
        assertEquals("web_safari (clientId=1) must be tried first when signed in", "1", seenClientIds.first())
        assertEquals("tv_downgraded (clientId=7) must be tried second when signed in", "7", seenClientIds[1])
        assertEquals("mweb (clientId=2) must be tried third when signed in", "2", seenClientIds[2])
        assertFalse("Must NOT require sign-in when ytcfg logged_in=true: $msg", ex.verdictResult.requiresYouTubeSignIn)
        assertTrue(ex.verdictResult.verdict != io.redpotify.app.core.diagnostics.PlaybackVerdict.ACCOUNT)
        assertTrue("Error should include tv_downgraded attempt: $msg", msg.contains("tv_downgraded: HTTP 403"))

        val tvReq = recordedTvHeaders.first()
        assertEquals("vis_from_cfg", tvReq.getHeader("X-Goog-Visitor-Id"))
        assertEquals("delegated_123", tvReq.getHeader("X-Goog-PageId"))
        assertEquals("2", tvReq.getHeader("X-Goog-AuthUser"))
        assertEquals("true", tvReq.getHeader("X-Youtube-Bootstrap-Logged-In"))
        assertTrue(tvReq.getHeader("Authorization").orEmpty().contains("_u"))
        assertTrue(tvReq.body.readUtf8().contains("\"signatureTimestamp\":20802001"))
    }

    @Test
    fun `signed in resolve reports cookie rejection when cookie client returns loggedOut true`() = runBlocking {
        val session = io.redpotify.app.core.security.YouTubeSession(
            cookieHeader = "SID=sid_val; SAPISID=sap_val",
            sapisid = "sap_val"
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/watch") -> MockResponse().setResponseCode(200).setBody("<html></html>")
                    p.startsWith("/youtubei/v1/player") -> MockResponse().setResponseCode(200).setBody(
                        """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}},"playabilityStatus":{"status":"UNPLAYABLE","reason":"Reload"}}"""
                    )
                    else -> MockResponse().setResponseCode(200).setBody("""{"responseContext":{"visitorData":"v"}}""")
                }
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            ytSessionProvider = { session },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { Result.failure(IllegalStateException("NewPipe audio probe HTTP 403")) },
            initNewPipe = false
        )

        val res = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true, totalBudgetMs = 6_000L)
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as? io.redpotify.app.core.diagnostics.PlaybackExtractionException
        assertNotNull("Expected PlaybackExtractionException", ex)
        val msg = ex!!.message.orEmpty()
        assertEquals(io.redpotify.app.core.diagnostics.PlaybackVerdict.ACCOUNT, ex.verdictResult.verdict)
        assertTrue("Expected requiresYouTubeSignIn=true when loggedOut=true", ex.verdictResult.requiresYouTubeSignIn)
        assertTrue("Expected [VERDICT=ACCOUNT] in message, got: $msg", msg.contains("[VERDICT=ACCOUNT]"))
        assertTrue("Expected li=0 in summary, got: $msg", msg.contains("li=0"))
    }

    @Test
    fun `extractYtCfg and buildFullAuthHeader parse ytcfg and sign user_session_id with _u`() {
        val html = """
            <script>ytcfg.set({"VISITOR_DATA":"vis123","DATASYNC_ID":"page99||user77","SESSION_INDEX":1,"INNERTUBE_CLIENT_VERSION":"2.20260708.00.00","STS":20802001,"jsUrl":"/s/player/abcd1234/player_es6_tcl.vflset/en_US/base.js","LOGGED_IN":true});</script>
        """.trimIndent()
        val cfg = YouTubeAuthHelper.extractYtCfg(html)
        assertNotNull(cfg)
        assertEquals("vis123", cfg!!.visitorData)
        assertEquals("page99||user77", cfg.dataSyncId)
        assertEquals("page99", cfg.delegatedSessionId)
        assertEquals("user77", cfg.userSessionId)
        assertEquals(1, cfg.sessionIndex)
        assertEquals(20802001, cfg.sts)
        assertEquals("abcd1234", cfg.playerId)
        assertEquals(true, cfg.loggedIn)

        val authWithUser = YouTubeAuthHelper.buildFullAuthHeader(
            cookieHeader = "SID=sid_val; SAPISID=sap_only",
            fallbackSapisid = "sap_only",
            timestampSec = 1700000000L,
            userSessionId = "user77"
        )
        assertTrue(authWithUser.contains("SAPISIDHASH 1700000000_"))
        assertTrue(authWithUser.contains("_u"))
        assertTrue(authWithUser.contains("SAPISID3PHASH 1700000000_"))
    }

    @Test
    fun `PoTokenJsUtil encodes and decodes integrity token and Uint8Array poToken`() {
        val (u8, ttl) = io.redpotify.app.data.youtube.potoken.PoTokenJsUtil.parseIntegrityTokenData("""["AQID", 7200]""")
        assertEquals("new Uint8Array([1,2,3])", u8)
        assertEquals(7200L, ttl)
        assertEquals("new Uint8Array([97,98,99])", io.redpotify.app.data.youtube.potoken.PoTokenJsUtil.stringToU8("abc"))
        assertEquals("YWJj", io.redpotify.app.data.youtube.potoken.PoTokenJsUtil.u8ToBase64("97,98,99"))
    }

    @Test
    fun `probeHlsChainCancellable forwards cookies and visitorData and registers cookies for ExoPlayer`() = runBlocking {
        val masterUrl = server.url("/master.m3u8").toString()
        val variantUrl = server.url("/variant.m3u8").toString()
        val chunkUrl = server.url("/videoplayback/id/abc/seg.ts").toString()
        val recorded = Collections.synchronizedList(mutableListOf<RecordedRequest>())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                return when (request.path) {
                    "/master.m3u8" -> MockResponse().setResponseCode(200).setBody("#EXTM3U\n$variantUrl\n")
                    "/variant.m3u8" -> MockResponse().setResponseCode(200).setBody("#EXTM3U\n$chunkUrl\n")
                    "/videoplayback/id/abc/seg.ts" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "audio/mp4").setBody("ok")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val ok = YouTubePlaybackHttp.probeHlsChainCancellable(
            base = OkHttpClient.Builder().build(),
            hlsUrl = masterUrl,
            userAgent = "SafariTestUA",
            isGapis = false,
            cookieHeader = "SID=abc; SOCS=CAI",
            visitorData = "vis_hls"
        )
        assertTrue(ok)
        assertEquals(3, recorded.size)
        recorded.forEach { r ->
            assertEquals("SID=abc; SOCS=CAI", r.getHeader("Cookie"))
            assertEquals("vis_hls", r.getHeader("X-Goog-Visitor-Id"))
            assertEquals("SafariTestUA", r.getHeader("User-Agent"))
        }
        assertEquals("SID=abc; SOCS=CAI", YouTubePlaybackHttp.resolveStreamCookies(chunkUrl))
    }

    @Test
    fun `manifest n path regex extracts and replaces HLS manifest n challenge`() {
        val url = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/123/n/agfaZCyjNKgMFHbI/source/youtube/file/index.m3u8"
        val match = YouTubeCipherSolver.MANIFEST_N_PATH_REGEX.find(url)
        assertNotNull(match)
        assertEquals("agfaZCyjNKgMFHbI", match!!.groupValues[1])
        val replaced = url.replaceFirst(YouTubeCipherSolver.MANIFEST_N_PATH_REGEX, "/n/SOLVED_TOKEN/")
        assertTrue(replaced.contains("/n/SOLVED_TOKEN/source/"))
        assertFalse(replaced.contains("agfaZCyjNKgMFHbI"))
    }

    @Test
    fun `tv_downgraded OK with SABR-only adaptiveFormats appears in error summary`() = runBlocking {
        val session = io.redpotify.app.core.security.YouTubeSession(
            cookieHeader = "SID=sid_val; SAPISID=sap_val; __Secure-3PSID=s3_val",
            sapisid = "sap_val"
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                if (p.startsWith("/watch")) {
                    return MockResponse().setResponseCode(200).setBody(
                        """<html><script>ytcfg.set({"VISITOR_DATA":"vis","DATASYNC_ID":"d||u","SESSION_INDEX":0,"STS":20802001,"LOGGED_IN":true});</script></html>"""
                    )
                }
                if (p.startsWith("/youtubei/v1/visitor_id")) {
                    return MockResponse().setResponseCode(200).setBody("""{"responseContext":{"visitorData":"v"}}""")
                }
                if (p.startsWith("/youtubei/v1/player")) {
                    val clientId = request.getHeader("X-Youtube-Client-Name").orEmpty()
                    if (clientId == "7" && request.getHeader("Cookie") != null) {
                        return MockResponse().setResponseCode(200).setBody(
                            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\""}]}}"""
                        )
                    }
                    return MockResponse().setResponseCode(403)
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            ytSessionProvider = { session },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { Result.failure(IllegalStateException("np fail")) },
            initNewPipe = false
        )

        val res = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true, totalBudgetMs = 8_000L)
        assertTrue(res.isFailure)
        val msg = res.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "Expected tv_downgraded no streamingData/playable streams in summary, got: $msg",
            msg.contains("tv_downgraded: no streamingData") || msg.contains("tv_downgraded: no playable streams")
        )
        assertFalse("Must not log duplicate empty body on HTTP 403: $msg", msg.contains("empty body"))
    }
}
