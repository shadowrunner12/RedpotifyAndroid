package io.redpotify.app.core.diagnostics

import io.redpotify.app.core.network.FamilyMode
import io.redpotify.app.core.network.IpFamily
import io.redpotify.app.core.network.NetDiag
import io.redpotify.app.core.network.RedpotifyDns
import io.redpotify.app.core.security.YouTubeSession
import io.redpotify.app.data.youtube.EjsJsEngine
import io.redpotify.app.data.youtube.PlayerJsVariant
import io.redpotify.app.data.youtube.YouTubeAudioExtractor
import io.redpotify.app.data.youtube.YouTubeCipherSolver
import io.redpotify.app.data.youtube.YouTubePlaybackHttp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class PlaybackVerdictAndDiagnosticsTest {

    private lateinit var server: MockWebServer
    private lateinit var tempCacheDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempCacheDir = Files.createTempDirectory("redpotify_ejs_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempCacheDir.deleteRecursively()
        NetDiag.clear()
    }

    // -------------------------------------------------------------------------
    // 1. Real SM-G986B device log classification tests (all 8 VERDICT categories)
    // -------------------------------------------------------------------------

    @Test
    fun `classifyFromLogLines detects APP_BUG from real SM-G986B NetworkOnMainThreadException log`() {
        val lines = listOf(
            "19:37:59.780 [APP] Started v1.1.7 (extractor v0.27.2)",
            "19:38:13.492 [LOAD_START] track=5cRUynBqirf8KsPm6bcZLl name=my tea's gone cold force=false",
            "19:38:28.321 [PLAYER_NET_ERR] NetworkOnMainThreadException: "
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.APP_BUG, verdict.verdict)
        assertFalse(verdict.requiresYouTubeSignIn)
        assertFalse(verdict.stackTrace.isNullOrBlank())
        assertTrue(verdict.persianMessage.isNotBlank())
    }

    @Test
    fun `classifyFromLogLines detects IP_MISMATCH when urlIp is IPv6 while DNS is IPv4 only`() {
        val lines = listOf(
            "19:13:25.937 [YTCFG] [2116ms] logged_in=true hasVisitor=true hasDataSync=true authUser=0 sts=20802001 pid=e03ac44d",
            "14:42:57.260 [VIDEO_HTTP] [http=403] HTTP 403 c=null urlIp=2a05:d014:1b3a:200::4 dns=IPv4 only/doh 74.125.154.210"
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.IP_MISMATCH, verdict.verdict)
        assertFalse(verdict.requiresYouTubeSignIn)
        assertTrue(verdict.persianMessage.contains("IPv4"))
    }

    @Test
    fun `classifyFromLogLines detects CIPHER_TOKEN from real SM-G986B tv_downgraded landmark failure and never blames cookies`() {
        val lines = listOf(
            "19:13:23.816 [EXTRACT_START] videoId=DH9Rf46dP6M budget=17851ms (it=12495ms np=5356ms) lastClient=none cookies=true",
            "19:13:25.937 [YTCFG] [2116ms] logged_in=true hasVisitor=true hasDataSync=true authUser=0 sts=20802001 pid=e03ac44d",
            "19:13:27.246 [CIPHER_COMPILE_ERR] u2: Missing or ambiguous signature/n landmarks; supply PlayerHints",
            "19:13:27.265 [CIPHER_READY] variant=tcl hash=e03ac44d sts=20802001 compiled=false",
            "19:13:35.509 [IT_HLS] [client=web_safari 4002ms] hls probe fail logged_in=1",
            "19:13:35.510 [IT_BUDGET] [client=mweb] Stopping client loop (802ms left)",
            "19:13:37.438 [NP_ERR] [client=newpipe] SignInConfirmNotBotException: YouTube probably temporarily blocked anonymous watch access with this IP , got error LOGIN_REQUIRED: \"Sign in to confirm that you're not a bot\""
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.CIPHER_TOKEN, verdict.verdict)
        assertFalse("Valid cookies (logged_in=true) must never trigger sign-in prompt", verdict.requiresYouTubeSignIn)
    }

    @Test
    fun `classifyFromLogLines detects TIMEOUT from 4004ms web_safari HLS probe timeout and never blames cookies`() {
        val lines = listOf(
            "19:13:23.816 [EXTRACT_START] videoId=DH9Rf46dP6M cookies=true",
            "19:13:25.937 [YTCFG] [1070ms] logged_in=true hasVisitor=true hasDataSync=true authUser=0 sts=20802001 pid=e03ac44d",
            "17:08:41.348 [IT_HLS] [client=web_safari 4004ms] hls probe fail logged_in=1",
            "17:08:46.088 [NP_ERR] [client=newpipe] SignInConfirmNotBotException: YouTube probably temporarily blocked anonymous watch access with this IP , got error LOGIN_REQUIRED"
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.TIMEOUT, verdict.verdict)
        assertFalse(verdict.requiresYouTubeSignIn)
    }

    @Test
    fun `classifyFromLogLines detects NETWORK from real SM-G986B DNS and socket abort log`() {
        val lines = listOf(
            "17:32:12.356 [IT_PLAYER_ERR] [client=web_safari_auth 1347ms] ConnectException: Failed to connect to www.youtube.com/142.251.154.4:443",
            "17:32:12.553 [IT_PLAYER_ERR] [client=visionos 186ms] UnknownHostException: youtubei.googleapis.com",
            "17:32:12.708 [NP_ERR] [client=newpipe] ConnectException: Failed to connect to www.youtube.com/142.251.154.4:443"
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.NETWORK, verdict.verdict)
        assertFalse(verdict.requiresYouTubeSignIn)
    }

    @Test
    fun `classifyFromLogLines detects IP_BLOCKED when logged_in=true and anonymous clients get bot-checked`() {
        val lines = listOf(
            "19:14:10.417 [EXTRACT_START] videoId=DH9Rf46dP6M cookies=true",
            "19:14:11.489 [YTCFG] [1070ms] logged_in=true hasVisitor=true hasDataSync=true authUser=0 sts=20802001 pid=e03ac44d",
            "19:14:16.219 [HLS_CHUNK] [http=403] Chunk HTTP 403 urlIp=IPv4 conn=IPv4",
            "19:14:16.222 [IT_HLS] [client=web_safari 2740ms] hls probe fail logged_in=1",
            "19:14:17.292 [IT_PLAYABILITY] [client=tv_samsung http=200 242ms] LOGIN_REQUIRED logged_in=? Sign in to confirm you’re not a bot",
            "19:14:17.756 [IT_PLAYABILITY] [client=visionos http=200 462ms] LOGIN_REQUIRED logged_in=? Sign in to confirm you’re not a bot",
            "19:14:18.264 [NP_ERR] [client=newpipe] SignInConfirmNotBotException: YouTube probably temporarily blocked anonymous watch access with this IP , got error LOGIN_REQUIRED"
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.IP_BLOCKED, verdict.verdict)
        assertFalse("Valid cookies must never trigger sign-in CTA on VPN IP block", verdict.requiresYouTubeSignIn)
    }

    @Test
    fun `classifyFromLogLines detects IP_BLOCKED with requiresYouTubeSignIn=true when user has NO cookies`() {
        val lines = listOf(
            "19:14:10.417 [EXTRACT_START] videoId=DH9Rf46dP6M cookies=false",
            "19:14:17.292 [IT_PLAYABILITY] [client=tv_samsung http=200 242ms] LOGIN_REQUIRED logged_in=? Sign in to confirm you're not a bot",
            "19:14:18.264 [NP_ERR] [client=newpipe] SignInConfirmNotBotException: LOGIN_REQUIRED"
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = false)
        assertEquals(PlaybackVerdict.IP_BLOCKED, verdict.verdict)
        assertTrue("Anonymous user hitting IP bot check should be offered sign-in", verdict.requiresYouTubeSignIn)
    }

    @Test
    fun `classifyFromLogLines detects ACCOUNT only when cookie client returns logged_in=0`() {
        val lines = listOf(
            "19:14:10.417 [EXTRACT_START] videoId=DH9Rf46dP6M cookies=true",
            "19:14:11.489 [YTCFG] [1070ms] logged_in=false hasVisitor=true hasDataSync=false authUser=0",
            "19:14:12.100 [IT_PLAYABILITY] [client=web_safari http=200 320ms] LOGIN_REQUIRED logged_in=0 Sign in to confirm you're not a bot"
        )
        val verdict = PlaybackVerdictClassifier.classifyFromLogLines(lines, hasCookies = true)
        assertEquals(PlaybackVerdict.ACCOUNT, verdict.verdict)
        assertTrue(verdict.requiresYouTubeSignIn)
    }

    @Test
    fun `classify returns UNKNOWN when no known failure category matches`() {
        val verdict = PlaybackVerdictClassifier.classify(
            attempts = listOf(
                AttemptRecord(
                    client = "web_safari",
                    stage = DiagnosticStage.PLAYER,
                    cookiesSent = true,
                    loggedIn = true,
                    httpCode = 200,
                    ok = false,
                    detail = "OK but 0 playable streams"
                )
            ),
            hasCookies = true,
            ytcfgLoggedIn = true
        )
        assertEquals(PlaybackVerdict.UNKNOWN, verdict.verdict)
        assertFalse(verdict.requiresYouTubeSignIn)
    }

    // -------------------------------------------------------------------------
    // 2. False "please sign in" regression (NewPipe bot check + valid cookies)
    // -------------------------------------------------------------------------

    @Test
    fun `NewPipe anonymous SignInConfirmNotBotException never sets ACCOUNT when saved session is logged_in=true`() = runBlocking {
        val session = YouTubeSession(
            cookieHeader = "SID=valid_sid; SAPISID=valid_sap; __Secure-3PSID=valid_s3",
            sapisid = "valid_sap"
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/watch") -> MockResponse().setResponseCode(200).setBody(
                        """<html><script>ytcfg.set({"VISITOR_DATA":"v","DATASYNC_ID":"d||u","SESSION_INDEX":0,"STS":20802001,"LOGGED_IN":true});</script></html>"""
                    )
                    p.startsWith("/youtubei/v1/player") -> {
                        if (request.getHeader("Cookie") != null) {
                            MockResponse().setResponseCode(403)
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"responseContext":{"visitorData":"v"}}""")
                }
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            ytSessionProvider = { session },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = {
                Result.failure(
                    IllegalStateException(
                        "YouTube probably temporarily blocked anonymous watch access with this IP , got error LOGIN_REQUIRED: \"Sign in to confirm that you're not a bot\""
                    )
                )
            },
            initNewPipe = false
        )

        val res = extractor.resolveAudioStreams("DH9Rf46dP6M", forceRefresh = true, totalBudgetMs = 8_000L)
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as? PlaybackExtractionException
        assertNotNull(ex)
        assertEquals(PlaybackVerdict.IP_BLOCKED, ex!!.verdictResult.verdict)
        assertFalse("Valid cookies must NEVER ask the user to sign in again", ex.verdictResult.requiresYouTubeSignIn)
    }

    // -------------------------------------------------------------------------
    // 3. IP family detection, per-host pinning, and opposite-family player retry
    // -------------------------------------------------------------------------

    @Test
    fun `NetDiag detectIpFamily handles IPv4, raw IPv6, and percent-encoded HLS IPv6`() {
        assertEquals(IpFamily.IPV4, NetDiag.detectIpFamily("74.125.154.210"))
        assertEquals(IpFamily.IPV6, NetDiag.detectIpFamily("2a05:d014:1b3a:200::4"))
        assertEquals(IpFamily.IPV6, NetDiag.detectIpFamily("fda3%3Ae722%3Aac3%3A10%3A294%3A8161%3Aa00%3A56c"))
        assertEquals(IpFamily.UNKNOWN, NetDiag.detectIpFamily("?"))
        assertEquals(IpFamily.UNKNOWN, NetDiag.detectIpFamily(null))
    }

    @Test
    fun `RedpotifyDns pins googlevideo host to URL IPv6 family even when global mode is IPv4 only`() {
        val v4 = InetAddress.getByName("142.251.154.4")
        val v6 = InetAddress.getByName("2a00:1450:4001:800::200e")
        val dns = RedpotifyDns(
            systemDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(v4)
            },
            dohFetcher = { _, ipv6 -> if (ipv6) listOf(v6) else listOf(v4) }
        )
        assertEquals(FamilyMode.IPV4_ONLY, dns.mode)
        val host = "rr3---sn-test.googlevideo.com"
        // Default IPv4 only resolves IPv4
        assertTrue(dns.lookup(host).first() is Inet4Address)
        // Pin host to IPv6 (from URL ip=2a05:...) -> lookup now returns IPv6!
        dns.pinHostFamily(host, IpFamily.IPV6)
        assertTrue(dns.lookup(host).first() is Inet6Address)
        // Explicit forFamily(IPV4_ONLY) overrides without changing global mode
        assertTrue(dns.forFamily(FamilyMode.IPV4_ONLY).lookup(host).first() is Inet4Address)
        assertEquals(FamilyMode.IPV4_ONLY, dns.mode)
    }

    @Test
    fun `YouTubeAudioExtractor retries player over opposite IP family on media 403 and succeeds`() = runBlocking {
        val v4 = InetAddress.getByName("127.0.0.1")
        val requestedFamilies = Collections.synchronizedList(mutableListOf<Boolean>())
        val playerCalls = AtomicInteger(0)

        val streamUrlV6 = server.url("/videoplayback?c=WEB&ip=2a05%3Ad014%3A%3A1&itag=251").toString()
        val streamUrlV4 = server.url("/videoplayback?c=WEB&ip=74.125.154.210&itag=251").toString()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/watch") -> MockResponse().setResponseCode(200).setBody(
                        """<html><script>ytcfg.set({"VISITOR_DATA":"v","DATASYNC_ID":"d||u","SESSION_INDEX":0,"STS":20802,"LOGGED_IN":true});</script></html>"""
                    )
                    p.startsWith("/youtubei/v1/player") -> {
                        val n = playerCalls.incrementAndGet()
                        val url = if (n == 1) streamUrlV6 else streamUrlV4
                        MockResponse().setResponseCode(200).setBody(
                            """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":false}},"playabilityStatus":{"status":"OK"},"videoDetails":{"title":"T","author":"A","lengthSeconds":"180"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","bitrate":128000,"url":"$url"}]}}"""
                        )
                    }
                    p.startsWith("/videoplayback") && p.contains("2a05") ->
                        MockResponse().setResponseCode(403)
                    p.startsWith("/videoplayback") && p.contains("74.125.154.210") ->
                        MockResponse().setResponseCode(206).addHeader("Content-Type", "audio/webm").setBody("0123456789abcdef")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val testDns = RedpotifyDns(
            systemDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(v4)
            },
            dohFetcher = { _, ipv6 ->
                requestedFamilies.add(ipv6)
                listOf(v4)
            }
        )
        val client = OkHttpClient.Builder().dns(testDns).build()
        val session = YouTubeSession(cookieHeader = "SID=s; SAPISID=p", sapisid = "p")
        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { client },
            ytSessionProvider = { session },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { Result.failure(IllegalStateException("unused")) },
            initNewPipe = false
        )

        val res = extractor.resolveAudioStreams("dQw4w9WgXcQ", forceRefresh = true, totalBudgetMs = 10_000L)
        assertTrue("Expected opposite-family retry to succeed, got ${res.exceptionOrNull()}", res.isSuccess)
        assertEquals("Expected 2 player calls (initial + opposite-family retry)", 2, playerCalls.get())
        assertEquals("web_safari", extractor.lastWorkingClient)
    }

    // -------------------------------------------------------------------------
    // 4. yt-dlp/ejs cipher solver integration (exact TCL player, batched, cached)
    // -------------------------------------------------------------------------

    @Test
    fun `YouTubeCipherSolver uses yt-dlp ejs with exact TCL variant, caches preprocessed player, and solves HLS n`() = runBlocking {
        // Seed disk-cached TCL base.js so test stays 100% offline
        val cacheDir = File(tempCacheDir, "cipher_cache").apply { mkdirs() }
        val dummyBaseJs = "var _yt_player={};signatureTimestamp:20802001;" + "a".repeat(110_000)
        File(cacheDir, "player_tcl_e03ac44d.js").writeText(dummyBaseJs)
        File(cacheDir, "current_hash_tcl.txt").writeText("e03ac44d\n${System.currentTimeMillis()}")

        val receivedJobs = mutableListOf<JsonObject>()
        val warmKeys = mutableSetOf<String>()
        val fakeEngine = object : EjsJsEngine {
            override fun hasCachedPreprocessed(cacheKey: String): Boolean = warmKeys.contains(cacheKey)
            override suspend fun executeJob(payloadJson: String, timeoutMs: Long): String {
                val job = Json.parseToJsonElement(payloadJson) as JsonObject
                receivedJobs.add(job)
                val cacheKey = job["cache_key"]!!.jsonPrimitive.content
                warmKeys.add(cacheKey)
                val requests = job["requests"] as JsonArray
                val responsesJson = requests.joinToString(",") { reqElem ->
                    val reqObj = reqElem as JsonObject
                    val t = reqObj["type"]!!.jsonPrimitive.content
                    val chals = (reqObj["challenges"] as JsonArray).map { it.jsonPrimitive.content }
                    val entries = chals.joinToString(",") { c -> "\"$c\":\"${t}_solved_${c.reversed()}\"" }
                    """{"type":"result","data":{$entries}}"""
                }
                val preprocField = if (job["return_preprocessed"]?.jsonPrimitive?.contentOrNull == "true") {
                    ""","preprocessed_player":"${"p".repeat(60_000)}""""
                } else {
                    ""
                }
                return """{"type":"result","responses":[$responsesJson]$preprocField}"""
            }
            override fun clearCache() { warmKeys.clear() }
        }

        val solver = YouTubeCipherSolver(
            clientProvider = { OkHttpClient.Builder().build() },
            cacheRootDir = tempCacheDir,
            engineOverride = fakeEngine
        )

        val fmt = buildJsonObject {
            put("itag", 251)
            put("mimeType", "audio/webm")
            put("signatureCipher", "s=RAW_SIG_123&sp=sig&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback%3Fn%3DRAW_N_ABC%26itag%3D251")
        }
        val batch1 = solver.resolveFormatUrlsDetailed(
            formats = listOf(fmt),
            variant = PlayerJsVariant.TCL,
            preferredPlayerId = "e03ac44d",
            clientLabel = "tv_downgraded"
        )
        assertEquals(null, batch1.error)
        val url1 = batch1.urls.first()
        assertNotNull(url1)
        assertTrue("Expected solved sig in URL: $url1", url1!!.contains("sig=sig_solved_321_GIS_WAR"))
        assertTrue("Expected solved n in URL: $url1", url1.contains("n=n_solved_CBA_N_WAR"))
        assertEquals("tcl_e03ac44d", receivedJobs[0]["cache_key"]?.jsonPrimitive?.content)
        assertEquals("player", receivedJobs[0]["type"]?.jsonPrimitive?.content)
        assertTrue(File(cacheDir, "ejs_preproc_tcl_e03ac44d.js").exists())

        // Second call (HLS manifest /n/) must hit warm V8 cache (no player JS re-sent)
        val manifest = "https://manifest.googlevideo.com/api/manifest/hls_variant/n/HLS_N_XYZ/source/youtube/index.m3u8"
        val (solvedManifest, status, err) = solver.resolveManifestNChallenge(
            manifestUrl = manifest,
            variant = PlayerJsVariant.TCL,
            preferredPlayerId = "e03ac44d",
            clientLabel = "tv_downgraded"
        )
        assertEquals("solved", status)
        assertEquals(null, err)
        assertTrue(solvedManifest.contains("/n/n_solved_ZYX_N_SLH/"))
        assertEquals("warm", receivedJobs[1]["type"]?.jsonPrimitive?.content)
    }

    // -------------------------------------------------------------------------
    // 5. "Test playback" full-client report test (no secrets leaked)
    // -------------------------------------------------------------------------

    @Test
    fun `runPlaybackDiagnosticTest exercises all clients and returns copyable redacted report`() = runBlocking {
        val secretCookie = "SID=SUPER_SECRET_SID_999; SAPISID=SUPER_SECRET_SAP_888"
        val audioUrl = server.url("/videoplayback?c=WEB&ip=74.125.154.210&itag=251").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/watch") -> MockResponse().setResponseCode(200).setBody(
                        """<html><script>ytcfg.set({"VISITOR_DATA":"vis_secret","DATASYNC_ID":"d||u","SESSION_INDEX":0,"STS":20802,"LOGGED_IN":true});</script></html>"""
                    )
                    p.startsWith("/youtubei/v1/player") -> {
                        val cid = request.getHeader("X-Youtube-Client-Name")
                        if (cid == "1" && request.getHeader("User-Agent").orEmpty().contains("Safari")) {
                            MockResponse().setResponseCode(200).setBody(
                                """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":false}},"playabilityStatus":{"status":"OK"},"videoDetails":{"title":"T","author":"A","lengthSeconds":"100"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm","bitrate":128000,"url":"$audioUrl"}]}}"""
                            )
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
                            )
                        }
                    }
                    p.startsWith("/videoplayback") ->
                        MockResponse().setResponseCode(206).addHeader("Content-Type", "audio/webm").setBody("MEDIA_BYTES_123456")
                    else -> MockResponse().setResponseCode(200).setBody("""{"responseContext":{"visitorData":"v"}}""")
                }
            }
        }

        val extractor = YouTubeAudioExtractor(
            audioClientProvider = { OkHttpClient.Builder().build() },
            ytSessionProvider = { YouTubeSession(cookieHeader = secretCookie, sapisid = "SUPER_SECRET_SAP_888") },
            originOverride = server.url("/").toString().trimEnd('/'),
            gapisPlayerUrlOverride = server.url("/youtubei/v1/player?prettyPrint=false").toString(),
            newPipeFallbackOverride = { Result.failure(IllegalStateException("LOGIN_REQUIRED")) },
            initNewPipe = false
        )

        val report = extractor.runPlaybackDiagnosticTest(
            videoId = "dQw4w9WgXcQ",
            dnsModeLabel = "IPv4 only",
            vpnActive = true
        )
        assertTrue("Expected web_safari to pass in diagnostic test", report.anySucceeded)
        val labels = report.clientSummaries.map { it.client }
        assertTrue("Must run ALL clients including web_safari, tv_downgraded, visionos, newpipe: $labels",
            labels.containsAll(listOf("web_safari", "tv_downgraded", "mweb", "web", "tv_samsung", "visionos", "newpipe")))
        val webSafari = report.clientSummaries.first { it.client == "web_safari" }
        assertTrue(webSafari.ok)
        assertTrue("Must fetch real media bytes", webSafari.bytesRead > 0)

        val text = report.toShareableText()
        assertFalse("Report must NEVER leak cookie secret", text.contains("SUPER_SECRET"))
        assertTrue(text.contains("RESULT: PASS"))
        assertTrue(text.contains("[PASS] web_safari"))
        assertTrue(text.contains("[FAIL] newpipe"))
    }

    // -------------------------------------------------------------------------
    // 6. v1.1.10 regressions: EJS warm cache_miss recovery, nested DNS unwrap, verdict priority
    // -------------------------------------------------------------------------

    @Test
    fun `YouTubeCipherSolver recovers automatically when warm EJS engine reports cache_miss`() = runBlocking {
        val cacheDir = File(tempCacheDir, "cipher_cache").apply { mkdirs() }
        val dummyBaseJs = "var _yt_player={};signatureTimestamp:20802001;" + "a".repeat(110_000)
        File(cacheDir, "player_tcl_e03ac44d.js").writeText(dummyBaseJs)
        File(cacheDir, "current_hash_tcl.txt").writeText("e03ac44d\n${System.currentTimeMillis()}")
        File(cacheDir, "ejs_preproc_tcl_e03ac44d.js").writeText("p".repeat(60_000))

        val seenTypes = mutableListOf<String>()
        val fakeEngine = object : EjsJsEngine {
            private var warm = true
            override fun hasCachedPreprocessed(cacheKey: String): Boolean = warm
            override suspend fun executeJob(payloadJson: String, timeoutMs: Long): String {
                val job = Json.parseToJsonElement(payloadJson) as JsonObject
                val t = job["type"]!!.jsonPrimitive.content
                seenTypes.add(t)
                if (t == "warm") {
                    warm = false
                    return """{"type":"cache_miss","cache_key":"tcl_e03ac44d"}"""
                }
                return """{"type":"result","responses":[{"type":"result","data":{"RAW_N":"SOLVED_N"}},{"type":"result","data":{"RAW_S":"SOLVED_S"}}]}"""
            }
            override fun clearCache() { warm = false }
        }

        val solver = YouTubeCipherSolver(
            clientProvider = { OkHttpClient.Builder().build() },
            cacheRootDir = tempCacheDir,
            engineOverride = fakeEngine
        )
        val fmt = buildJsonObject {
            put("itag", 251)
            put("mimeType", "audio/webm")
            put("signatureCipher", "s=RAW_S&sp=sig&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback%3Fn%3DRAW_N")
        }
        val batch = solver.resolveFormatUrlsDetailed(
            formats = listOf(fmt),
            variant = PlayerJsVariant.TCL,
            preferredPlayerId = "e03ac44d",
            clientLabel = "tv_downgraded"
        )
        assertEquals(null, batch.error)
        assertEquals(listOf("warm", "preprocessed"), seenTypes)
        assertTrue(batch.urls.first().orEmpty().contains("sig=SOLVED_S"))
        assertTrue(batch.urls.first().orEmpty().contains("n=SOLVED_N"))
    }

    @Test
    fun `NetworkFactory withIpFamily unwraps FamilyOverrideDns so IPv4 URL does not connect over IPv6`() {
        val v4 = InetAddress.getByName("142.251.154.4")
        val v6 = InetAddress.getByName("2a00:1450:4001:800::200e")
        val dns = RedpotifyDns(
            systemDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(v4)
            },
            dohFetcher = { _, ipv6 -> if (ipv6) listOf(v6) else listOf(v4) }
        )
        val base = OkHttpClient.Builder().dns(dns).build()
        val v6Client = io.redpotify.app.core.network.NetworkFactory.withFamilyMode(base, FamilyMode.IPV6_ONLY)
        val v4Overridden = io.redpotify.app.core.network.NetworkFactory.withIpFamily(v6Client, IpFamily.IPV4)
        assertTrue(v6Client.dns.lookup("rr1---sn-test.googlevideo.com").first() is Inet6Address)
        assertTrue(v4Overridden.dns.lookup("rr1---sn-test.googlevideo.com").first() is Inet4Address)
    }

    @Test
    fun `classify returns CIPHER_TOKEN rather than IP_MISMATCH when primary cipher failed and retry mismatched`() {
        val attempts = listOf(
            AttemptRecord(
                client = "tv_downgraded",
                stage = DiagnosticStage.CIPHER,
                cookiesSent = true,
                ok = false,
                detail = "EJS solve failed"
            ),
            AttemptRecord(
                client = "web_safari",
                stage = DiagnosticStage.CIPHER,
                cookiesSent = true,
                loggedIn = true,
                ok = false,
                detail = "HLS /n/ solve failed"
            ),
            AttemptRecord(
                client = "web_safari",
                stage = DiagnosticStage.PROBE,
                cookiesSent = true,
                loggedIn = true,
                httpCode = 403,
                urlIpFamily = IpFamily.IPV4,
                connectedFamily = IpFamily.IPV4,
                ok = false
            ),
            AttemptRecord(
                client = "web_safari[IPv6 only]",
                stage = DiagnosticStage.PROBE,
                cookiesSent = true,
                loggedIn = true,
                httpCode = 403,
                urlIpFamily = IpFamily.IPV4,
                connectedFamily = IpFamily.IPV6,
                ok = false
            )
        )
        val verdict = PlaybackVerdictClassifier.classify(attempts, hasCookies = true, ytcfgLoggedIn = true)
        assertEquals(PlaybackVerdict.CIPHER_TOKEN, verdict.verdict)
        assertFalse(verdict.requiresYouTubeSignIn)
    }
}
