package io.redpotify.app.data.youtube

import android.content.Context
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.network.NetworkFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class PlayerJsVariant(val jsPath: String, val cachePrefix: String) {
    MAIN("player_ias.vflset/en_US/base.js", "main"),
    TCL("player_ias_tcl.vflset/en_US/base.js", "tcl")
}

data class CipherBatchResult(
    val urls: List<String?>,
    val solvedSigCount: Int = 0,
    val solvedNCount: Int = 0,
    val error: String? = null,
    val durationMs: Long = 0L
)

/**
 * YouTube signature (`s`) & throttle (`n`) challenge solver backed by the maintained `yt-dlp/ejs`
 * (v0.9.0) AST solver running in a network-isolated hidden WebView ([WebViewEjsEngine]).
 *
 * Key invariants:
 * - Always solves using the EXACT same player variant (`TCL` vs `MAIN`) that produced the URL.
 *   Never falls back from `TCL` to `MAIN` (their `n`/`sig` functions differ and cause HTTP 403).
 * - Batches all distinct `s` and `n` challenges from a `/player` response into a single EJS job.
 * - Caches both raw `base.js` and EJS `preprocessed_player` on disk (6h TTL) and keeps the
 *   preprocessed player warm in V8 memory for fast (~150-250ms) subsequent solves.
 */
class YouTubeCipherSolver(
    private val clientProvider: () -> OkHttpClient,
    private val cacheRootDir: File,
    appContext: Context? = null,
    engineOverride: EjsJsEngine? = null
) {
    companion object {
        private const val IFRAME_API_URL = "https://www.youtube.com/iframe_api"
        private const val PLAYER_JS_TEMPLATE = "https://www.youtube.com/s/player/%s/%s"
        private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        private val PLAYER_HASH_REGEX = Regex("""\\?/s\\?/player\\?/([a-zA-Z0-9_-]{8,16})\\?/""")
        private val STS_REGEX = Regex("""(?:signatureTimestamp|sts)\s*[:=]\s*(\d{5,9})""")
        private val N_PARAM_REGEX = Regex("""([?&])n=([^&]+)""")
        internal val MANIFEST_N_PATH_REGEX = Regex("""/n/([^/]+)/""")
    }

    internal data class CachedPlayerInfo(
        val hash: String,
        val sts: Int?,
        val playerJs: String,
        val preprocessedPlayer: String? = null
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val engine: EjsJsEngine? = engineOverride ?: appContext?.let { WebViewEjsEngine(it) }
    private val fetchMutex = Mutex()
    private val playerCache = ConcurrentHashMap<PlayerJsVariant, CachedPlayerInfo>()
    private val solvedSigCache = ConcurrentHashMap<String, String>()
    private val solvedNCache = ConcurrentHashMap<String, String>()

    private val cipherCacheDir: File
        get() = File(cacheRootDir, "cipher_cache")

    suspend fun getSignatureTimestamp(
        variant: PlayerJsVariant = PlayerJsVariant.MAIN,
        preferredPlayerId: String? = null
    ): Int? {
        val info = ensurePlayer(variant = variant, forceRefresh = false, preferredPlayerId = preferredPlayerId)
            ?: return null
        return info.sts
    }

    fun invalidate() {
        playerCache.clear()
        solvedSigCache.clear()
        solvedNCache.clear()
        engine?.clearCache()
    }

    /**
     * Resolves all format URLs (`signatureCipher`/`cipher` + `?n=` query param) using the exact
     * [variant] player that produced the `/player` response.
     */
    suspend fun resolveFormatUrlsDetailed(
        formats: List<JsonObject>,
        variant: PlayerJsVariant = PlayerJsVariant.MAIN,
        preferredPlayerId: String? = null,
        clientLabel: String = ""
    ): CipherBatchResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        if (formats.isEmpty()) return@withContext CipherBatchResult(emptyList())

        val parsedEntries = formats.map { obj ->
            val directUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (directUrl != null) {
                Triple<String?, String?, String>(directUrl, null, "signature")
            } else {
                val cipher = (obj["signatureCipher"] ?: obj["cipher"])?.jsonPrimitive?.contentOrNull
                if (cipher.isNullOrBlank()) {
                    Triple(null, null, "signature")
                } else {
                    val params = parseFormParams(cipher)
                    val base = params["url"]?.takeIf { it.isNotBlank() }
                    val sig = params["s"]?.takeIf { it.isNotBlank() }
                    val sp = params["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
                    Triple(base, sig, sp)
                }
            }
        }

        val neededSigs = LinkedHashSet<String>()
        val neededNs = LinkedHashSet<String>()
        for ((baseUrl, sig, _) in parsedEntries) {
            if (baseUrl == null) continue
            if (sig != null) neededSigs.add(sig)
            val nMatch = N_PARAM_REGEX.find(baseUrl)
            if (nMatch != null) {
                val rawN = decodeQueryComponent(nMatch.groupValues[2])
                if (rawN.isNotBlank()) neededNs.add(rawN)
            }
        }

        if (neededSigs.isEmpty() && neededNs.isEmpty()) {
            return@withContext CipherBatchResult(
                urls = parsedEntries.map { (base, sig, _) -> if (sig == null) base else null },
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val info = ensurePlayer(variant = variant, forceRefresh = false, preferredPlayerId = preferredPlayerId)
        if (info == null) {
            val err = "Failed to fetch ${variant.cachePrefix} player JS"
            PlaybackDiagnosticsLog.log("CIPHER_ERR", err, client = clientLabel.ifBlank { variant.cachePrefix })
            return@withContext CipherBatchResult(
                urls = List(formats.size) { null },
                error = err,
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val (sigMap, nMap, solveErr) = solveChallengesWithEjs(
            info = info,
            variant = variant,
            sigs = neededSigs.toList(),
            ns = neededNs.toList(),
            clientLabel = clientLabel
        )

        val results = ArrayList<String?>(formats.size)
        for ((baseUrl, sig, sp) in parsedEntries) {
            if (baseUrl == null) {
                results.add(null)
                continue
            }
            var workingUrl = baseUrl
            if (sig != null) {
                val solvedSig = sigMap[sig]
                if (solvedSig.isNullOrBlank()) {
                    results.add(null)
                    continue
                }
                val sep = if (workingUrl.contains("?")) "&" else "?"
                workingUrl = "$workingUrl$sep$sp=${encodeQueryComponent(solvedSig)}"
            }
            val nMatch = N_PARAM_REGEX.find(workingUrl)
            if (nMatch != null) {
                val rawN = decodeQueryComponent(nMatch.groupValues[2])
                val solvedN = nMap[rawN]
                if (!solvedN.isNullOrBlank()) {
                    workingUrl = workingUrl.replaceFirst(
                        N_PARAM_REGEX,
                        "${nMatch.groupValues[1]}n=${encodeQueryComponent(solvedN)}"
                    )
                }
            }
            results.add(workingUrl)
        }

        CipherBatchResult(
            urls = results,
            solvedSigCount = sigMap.size,
            solvedNCount = nMap.size,
            error = solveErr,
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    suspend fun resolveFormatUrls(
        formats: List<JsonObject>,
        variant: PlayerJsVariant = PlayerJsVariant.MAIN,
        preferredPlayerId: String? = null
    ): List<String?> = resolveFormatUrlsDetailed(formats, variant, preferredPlayerId).urls

    /**
     * Solves `/n/<challenge>/` path segments inside YouTube HLS/DASH manifest URLs (matching yt-dlp `_video.py`)
     * using the exact [variant] player that produced the manifest URL.
     * Returns `(updatedUrl, status, errorDetail)` where status is `"none"`, `"solved"`, or `"failed"`.
     */
    suspend fun resolveManifestNChallenge(
        manifestUrl: String,
        variant: PlayerJsVariant = PlayerJsVariant.MAIN,
        preferredPlayerId: String? = null,
        clientLabel: String = ""
    ): Triple<String, String, String?> = withContext(Dispatchers.Default) {
        val match = MANIFEST_N_PATH_REGEX.find(manifestUrl) ?: return@withContext Triple(manifestUrl, "none", null)
        val rawN = match.groupValues[1]
        if (rawN.isBlank()) return@withContext Triple(manifestUrl, "none", null)

        val info = ensurePlayer(variant = variant, forceRefresh = false, preferredPlayerId = preferredPlayerId)
            ?: return@withContext Triple(manifestUrl, "failed", "Failed to fetch ${variant.cachePrefix} player JS")

        val (_, nMap, err) = solveChallengesWithEjs(
            info = info,
            variant = variant,
            sigs = emptyList(),
            ns = listOf(rawN),
            clientLabel = clientLabel
        )
        val solvedN = nMap[rawN]
        if (solvedN.isNullOrBlank()) {
            return@withContext Triple(manifestUrl, "failed", err ?: "EJS returned no solved n for manifest")
        }
        val updated = manifestUrl.replaceFirst(MANIFEST_N_PATH_REGEX, "/n/$solvedN/")
        Triple(updated, "solved", null)
    }

    internal suspend fun solveChallengesWithEjs(
        info: CachedPlayerInfo,
        variant: PlayerJsVariant,
        sigs: List<String>,
        ns: List<String>,
        clientLabel: String
    ): Triple<Map<String, String>, Map<String, String>, String?> {
        val cacheKey = "${variant.cachePrefix}_${info.hash}"
        val resolvedSigs = mutableMapOf<String, String>()
        val resolvedNs = mutableMapOf<String, String>()
        val missingSigs = mutableListOf<String>()
        val missingNs = mutableListOf<String>()

        for (s in sigs) {
            val cached = solvedSigCache["$cacheKey:s:$s"]
            if (cached != null) resolvedSigs[s] = cached else missingSigs.add(s)
        }
        for (n in ns) {
            val cached = solvedNCache["$cacheKey:n:$n"]
            if (cached != null) resolvedNs[n] = cached else missingNs.add(n)
        }
        if (missingSigs.isEmpty() && missingNs.isEmpty()) {
            return Triple(resolvedSigs, resolvedNs, null)
        }

        val jsEngine = engine ?: return Triple(
            resolvedSigs,
            resolvedNs,
            "EJS solver engine unavailable (no Android context)"
        )

        val solveStartMs = System.currentTimeMillis()
        var hasWarm = jsEngine.hasCachedPreprocessed(cacheKey)
        var parsed: EjsParsedOutput? = null

        for (attempt in 0..1) {
            val diskPreproc = if (!hasWarm) info.preprocessedPlayer ?: readPreprocessedFromDisk(variant, info.hash) else null
            val wantReturnPreproc = !hasWarm && diskPreproc == null

            val requestPayload = buildEjsJobJson(
                cacheKey = cacheKey,
                hasWarmInEngine = hasWarm,
                preprocessedPlayer = diskPreproc,
                rawPlayerJs = if (!hasWarm && diskPreproc == null) info.playerJs else null,
                returnPreprocessed = wantReturnPreproc,
                sigs = missingSigs,
                ns = missingNs
            )

            val rawOutput = try {
                jsEngine.executeJob(requestPayload, timeoutMs = 15_000L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val err = "${t.javaClass.simpleName}: ${t.message.orEmpty().take(180)}"
                PlaybackDiagnosticsLog.log(
                    "CIPHER_ERR",
                    "EJS solve failed variant=${variant.cachePrefix} hash=${info.hash}: $err",
                    client = clientLabel.ifBlank { variant.cachePrefix },
                    durationMs = System.currentTimeMillis() - solveStartMs
                )
                return Triple(resolvedSigs, resolvedNs, err)
            }

            val candidate = parseEjsOutput(rawOutput)
            if (candidate.cacheMiss && hasWarm && attempt == 0) {
                if (jsEngine is WebViewEjsEngine) {
                    jsEngine.evictWarmKey(cacheKey)
                }
                hasWarm = false
                PlaybackDiagnosticsLog.log(
                    "CIPHER_EJS_RELOAD",
                    "Warm cache miss for $cacheKey; resending preprocessed/raw player",
                    client = clientLabel.ifBlank { variant.cachePrefix }
                )
                continue
            }
            parsed = candidate
            break
        }

        val finalParsed = parsed ?: EjsParsedOutput(topError = "EJS returned no result")
        if (finalParsed.topError != null) {
            PlaybackDiagnosticsLog.log(
                "CIPHER_ERR",
                "EJS output error variant=${variant.cachePrefix} hash=${info.hash}: ${finalParsed.topError.take(180)}",
                client = clientLabel.ifBlank { variant.cachePrefix },
                durationMs = System.currentTimeMillis() - solveStartMs
            )
            return Triple(resolvedSigs, resolvedNs, finalParsed.topError)
        }

        if (jsEngine is WebViewEjsEngine) {
            jsEngine.markPreprocessedWarm(cacheKey)
        }
        if (!finalParsed.preprocessedPlayer.isNullOrBlank()) {
            playerCache[variant] = info.copy(preprocessedPlayer = finalParsed.preprocessedPlayer)
            writePreprocessedToDisk(variant, info.hash, finalParsed.preprocessedPlayer)
        }

        val requestOrder = buildList {
            if (missingNs.isNotEmpty()) add("n")
            if (missingSigs.isNotEmpty()) add("sig")
        }
        var firstRespError: String? = null
        requestOrder.forEachIndexed { idx, reqType ->
            val resp = finalParsed.responses.getOrNull(idx)
            if (resp == null) {
                firstRespError = firstRespError ?: "Missing EJS response for $reqType"
            } else if (resp.error != null) {
                firstRespError = firstRespError ?: "EJS $reqType error: ${resp.error.take(160)}"
            } else {
                if (reqType == "n") {
                    resp.data.forEach { (k, v) ->
                        if (v.isNotBlank() && v != k) {
                            resolvedNs[k] = v
                            solvedNCache["$cacheKey:n:$k"] = v
                        }
                    }
                } else {
                    resp.data.forEach { (k, v) ->
                        if (v.isNotBlank() && v != k) {
                            resolvedSigs[k] = v
                            solvedSigCache["$cacheKey:s:$k"] = v
                        }
                    }
                }
            }
        }

        PlaybackDiagnosticsLog.log(
            "CIPHER_EJS",
            "variant=${variant.cachePrefix} hash=${info.hash} warm=$hasWarm n=${resolvedNs.size}/${ns.size} sig=${resolvedSigs.size}/${sigs.size}" +
                (firstRespError?.let { " err=$it" } ?: ""),
            client = clientLabel.ifBlank { variant.cachePrefix },
            durationMs = System.currentTimeMillis() - solveStartMs
        )
        return Triple(resolvedSigs, resolvedNs, firstRespError)
    }

    internal data class EjsResponseEntry(
        val data: Map<String, String> = emptyMap(),
        val error: String? = null
    )

    internal data class EjsParsedOutput(
        val responses: List<EjsResponseEntry> = emptyList(),
        val preprocessedPlayer: String? = null,
        val topError: String? = null,
        val cacheMiss: Boolean = false
    )

    internal fun buildEjsJobJson(
        cacheKey: String,
        hasWarmInEngine: Boolean,
        preprocessedPlayer: String?,
        rawPlayerJs: String?,
        returnPreprocessed: Boolean,
        sigs: List<String>,
        ns: List<String>
    ): String {
        val obj = buildJsonObject {
            put("cache_key", cacheKey)
            put("return_preprocessed", returnPreprocessed)
            when {
                hasWarmInEngine -> put("type", "warm")
                !preprocessedPlayer.isNullOrBlank() -> {
                    put("type", "preprocessed")
                    put("preprocessed_player", preprocessedPlayer)
                }
                else -> {
                    put("type", "player")
                    put("player", rawPlayerJs.orEmpty())
                }
            }
            put("requests", buildJsonArray {
                if (ns.isNotEmpty()) {
                    add(buildJsonObject {
                        put("type", "n")
                        put("challenges", buildJsonArray { ns.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    })
                }
                if (sigs.isNotEmpty()) {
                    add(buildJsonObject {
                        put("type", "sig")
                        put("challenges", buildJsonArray { sigs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    })
                }
            })
        }
        return json.encodeToString(obj)
    }

    internal fun parseEjsOutput(rawOutput: String): EjsParsedOutput {
        val root = runCatching { json.parseToJsonElement(rawOutput) as? JsonObject }.getOrNull()
            ?: return EjsParsedOutput(topError = "Malformed EJS JSON output")
        val type = root["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (type == "cache_miss") {
            return EjsParsedOutput(cacheMiss = true)
        }
        if (type == "error") {
            return EjsParsedOutput(topError = root["error"]?.jsonPrimitive?.contentOrNull ?: "Unknown EJS error")
        }
        val preproc = root["preprocessed_player"]?.jsonPrimitive?.contentOrNull
        val arr = (root["responses"] as? JsonArray).orEmpty()
        val entries = arr.map { elem ->
            val o = elem as? JsonObject
            val rType = o?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (rType == "error") {
                EjsResponseEntry(error = o?.get("error")?.jsonPrimitive?.contentOrNull ?: "Challenge error")
            } else {
                val dataObj = o?.get("data") as? JsonObject
                val map = mutableMapOf<String, String>()
                dataObj?.forEach { (k, v) ->
                    v.jsonPrimitive.contentOrNull?.let { map[k] = it }
                }
                EjsResponseEntry(data = map)
            }
        }
        return EjsParsedOutput(responses = entries, preprocessedPlayer = preproc)
    }

    private fun fastClient(): OkHttpClient = NetworkFactory.stripRetryInterceptor(clientProvider())
        .newBuilder()
        .connectTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(8000, TimeUnit.MILLISECONDS)
        .callTimeout(10000, TimeUnit.MILLISECONDS)
        .build()

    private suspend fun ensurePlayer(
        variant: PlayerJsVariant,
        forceRefresh: Boolean,
        preferredPlayerId: String?
    ): CachedPlayerInfo? {
        if (!forceRefresh) {
            playerCache[variant]?.takeIf {
                preferredPlayerId.isNullOrBlank() || it.hash == preferredPlayerId
            }?.let { return it }
        }
        return fetchMutex.withLock {
            if (!forceRefresh) {
                playerCache[variant]?.takeIf {
                    preferredPlayerId.isNullOrBlank() || it.hash == preferredPlayerId
                }?.let { return@withLock it }
            }
            val (playerJs, hash) = fetchOrReadPlayerJs(variant, forceRefresh, preferredPlayerId)
                ?: return@withLock null
            val sts = STS_REGEX.find(playerJs)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val preproc = readPreprocessedFromDisk(variant, hash)
            val info = CachedPlayerInfo(hash = hash, sts = sts, playerJs = playerJs, preprocessedPlayer = preproc)
            playerCache[variant] = info
            PlaybackDiagnosticsLog.log(
                "CIPHER_READY",
                "variant=${variant.cachePrefix} hash=$hash sts=$sts preprocCached=${preproc != null}"
            )
            info
        }
    }

    private suspend fun readPreprocessedFromDisk(variant: PlayerJsVariant, hash: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(cipherCacheDir, "ejs_preproc_${variant.cachePrefix}_$hash.js")
                if (file.exists() && (System.currentTimeMillis() - file.lastModified()) < CACHE_TTL_MS) {
                    file.readText().takeIf { it.length > 50_000 }
                } else {
                    null
                }
            }.getOrNull()
        }

    private suspend fun writePreprocessedToDisk(variant: PlayerJsVariant, hash: String, preproc: String) =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = cipherCacheDir
                dir.mkdirs()
                File(dir, "ejs_preproc_${variant.cachePrefix}_$hash.js").writeText(preproc)
            }
        }

    private suspend fun fetchOrReadPlayerJs(
        variant: PlayerJsVariant,
        forceRefresh: Boolean,
        preferredPlayerId: String?
    ): Pair<String, String>? {
        val dir = cipherCacheDir
        val prefix = variant.cachePrefix
        val metaFile = File(dir, "current_hash_$prefix.txt")
        if (!forceRefresh && metaFile.exists()) {
            val cached = withContext(Dispatchers.IO) {
                runCatching {
                    val lines = metaFile.readLines()
                    if (lines.size >= 2) {
                        val hash = lines[0].trim()
                        val ts = lines[1].trim().toLongOrNull() ?: 0L
                        val matchesPreferred = preferredPlayerId.isNullOrBlank() || hash == preferredPlayerId
                        val jsFile = File(dir, "player_${prefix}_$hash.js")
                        if (hash.isNotEmpty() && matchesPreferred &&
                            (System.currentTimeMillis() - ts) < CACHE_TTL_MS && jsFile.exists()
                        ) {
                            val text = jsFile.readText()
                            if (text.length > 100_000) return@runCatching Pair(text, hash)
                        }
                    }
                    null
                }.getOrNull()
            }
            if (cached != null) return cached
        }

        val startMs = System.currentTimeMillis()
        val client = fastClient()
        val hash = preferredPlayerId?.takeIf { it.length in 8..16 } ?: try {
            val iframeReq = Request.Builder()
                .url(IFRAME_API_URL)
                .header("User-Agent", OkHttpDownloader.USER_AGENT)
                .build()
            client.awaitCancellableUse(iframeReq) { resp ->
                if (!resp.isSuccessful) return@awaitCancellableUse null
                val body = resp.body?.string().orEmpty()
                PLAYER_HASH_REGEX.find(body)?.groupValues?.getOrNull(1)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("CIPHER_IFRAME_ERR", t)
            null
        } ?: return null

        val jsUrl = String.format(PLAYER_JS_TEMPLATE, hash, variant.jsPath)
        val playerJs = try {
            val jsReq = Request.Builder()
                .url(jsUrl)
                .header("User-Agent", OkHttpDownloader.USER_AGENT)
                .build()
            client.awaitCancellableUse(jsReq) { resp ->
                if (!resp.isSuccessful) return@awaitCancellableUse null
                resp.body?.string()?.takeIf { it.length > 100_000 }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("CIPHER_JS_ERR", t)
            null
        } ?: return null

        withContext(Dispatchers.IO) {
            runCatching {
                dir.mkdirs()
                File(dir, "player_${prefix}_$hash.js").writeText(playerJs)
                metaFile.writeText("$hash\n${System.currentTimeMillis()}")
            }
        }
        PlaybackDiagnosticsLog.log(
            "CIPHER_OK",
            "Fetched $prefix player $hash",
            durationMs = System.currentTimeMillis() - startMs
        )
        return Pair(playerJs, hash)
    }

    private fun parseFormParams(query: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in query.split("&")) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = decodeQueryComponent(pair.substring(0, eq))
            val v = decodeQueryComponent(pair.substring(eq + 1))
            map[k] = v
        }
        return map
    }

    private fun decodeQueryComponent(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun encodeQueryComponent(s: String): String =
        runCatching { URLEncoder.encode(s, "UTF-8").replace("+", "%20") }.getOrDefault(s)
}
