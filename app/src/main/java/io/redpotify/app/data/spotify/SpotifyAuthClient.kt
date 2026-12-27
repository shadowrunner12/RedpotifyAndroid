package io.redpotify.app.data.spotify

import io.redpotify.app.core.config.SpotifyConfigRegistry
import io.redpotify.app.domain.model.SpotifySession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Serializable
private data class ServerTimeResp(
    val serverTime: Long? = null
)

@Serializable
private data class AccessTokenResp(
    val accessToken: String? = null,
    val accessTokenExpirationTimestampMs: Long? = null,
    val isAnonymous: Boolean? = null
)

/**
 * Port of Redpotify desktop's proven 3-tier Spotify web-session authentication (no Premium required):
 * 1. Auto-fetched latest TOTP secret against `/api/token` (web-player & mobile-web-player).
 * 2. Bundled/user-configured TOTP secret (v61 default) from `SpotifyConfigRegistry`.
 * 3. Direct `open.spotify.com` HTML `<script id="session">` extraction fallback.
 */
class SpotifyAuthClient(
    private val clientProvider: () -> OkHttpClient,
    private val configRegistry: SpotifyConfigRegistry
) {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedTotp: Triple<Long, Int, ByteArray>? = null // fetchedAtSecs, version, secretBytes

    companion object {
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun normalizeSpDc(raw: String): Result<String> {
            val trimmed = raw.trim().trim('"', '\'')
            val value = when {
                trimmed.startsWith("sp_dc=") -> trimmed.removePrefix("sp_dc=").substringBefore(';').trim()
                trimmed.contains("sp_dc=") -> trimmed.substringAfter("sp_dc=").substringBefore(';').trim()
                else -> trimmed
            }
            if (value.length < 16) {
                return Result.failure(
                    IllegalArgumentException("Invalid sp_dc cookie. Please sign in or paste the full sp_dc value.")
                )
            }
            return Result.success(value)
        }

        /** Transforms Spotify's obfuscated cipher byte array into ASCII digit bytes for HMAC-SHA1. */
        fun transformCipherBytes(cipherBytes: List<Int>): ByteArray {
            val sb = StringBuilder()
            cipherBytes.forEachIndexed { idx, b ->
                sb.append((b and 0xFF) xor ((idx % 33) + 9))
            }
            return sb.toString().toByteArray(Charsets.UTF_8)
        }

        /** Accepts either raw transformed digits or comma-separated cipher bytes `[44, 55, ...]`. */
        fun parseManualTotpSecret(raw: String): ByteArray {
            val trimmed = raw.trim().trim('[', ']')
            if (trimmed.contains(',')) {
                val parsed = trimmed.split(',').mapNotNull { it.trim().toIntOrNull() }
                if (parsed.isNotEmpty()) return transformCipherBytes(parsed)
            }
            return trimmed.toByteArray(Charsets.UTF_8)
        }

        /** RFC 6238 6-digit TOTP generator using HMAC-SHA1. */
        fun generateTotp(secretBytes: ByteArray, timestampSecs: Long, period: Long = 30L): String {
            val counter = timestampSecs / period
            val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
            val mac = Mac.getInstance("HmacSHA1").apply {
                init(SecretKeySpec(secretBytes, "HmacSHA1"))
            }
            val hash = mac.doFinal(counterBytes)
            val offset = hash[hash.size - 1].toInt() and 0x0F
            val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)
            return String.format("%06d", binary % 1_000_000)
        }

        /** Extracts `<script id="session" type="application/json">{...}</script>` from open.spotify.com HTML. */
        internal fun parseSessionJsonFromHtml(html: String): String? {
            val marker = "id=\"session\""
            val idx = html.indexOf(marker)
            if (idx < 0) return null
            val tagEnd = html.indexOf('>', idx)
            if (tagEnd < 0) return null
            val closeIdx = html.indexOf("</script>", tagEnd + 1)
            if (closeIdx < 0) return null
            return html.substring(tagEnd + 1, closeIdx).trim()
        }

        fun isTokenExpired(session: SpotifySession, nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs + 120_000L >= session.expiresAtMs
    }

    suspend fun exchangeSpDcForToken(
        rawSpDc: String,
        manualTotpSecret: String = "",
        manualTotpVersion: Int = 0
    ): Result<SpotifySession> = withContext(Dispatchers.IO) {
        val cleanCookie = normalizeSpDc(rawSpDc).getOrElse { return@withContext Result.failure(it) }
        val client = clientProvider()
        val cfg = configRegistry.snapshot

        val serverSecs = fetchServerTime(client, cfg.serverTimeUrl)
        var lastHttp = 0

        // Tier 1: Auto-fetched latest TOTP secret
        fetchLatestTotpSecret(client, cfg.totpSecretSources)?.let { (ver, secret) ->
            for (productType in listOf("web-player", "mobile-web-player")) {
                val res = tryTokenExchange(client, cfg.tokenUrl, cfg.clientVersion, cleanCookie, ver, secret, serverSecs, productType)
                if (res.first != null && !res.first!!.accessToken.isNullOrBlank()) {
                    return@withContext finalizeSession(cleanCookie, res.first!!)
                }
                if (res.second > 0) lastHttp = res.second
            }
        }

        // Tier 2: User-configured or bundled v61 TOTP secret
        val fallbackSecret = if (manualTotpSecret.isNotBlank()) {
            parseManualTotpSecret(manualTotpSecret)
        } else {
            transformCipherBytes(cfg.totpCipherBytes)
        }
        val fallbackVersion = if (manualTotpSecret.isNotBlank() && manualTotpVersion > 0) {
            manualTotpVersion
        } else {
            cfg.totpVersion
        }
        val tier2 = tryTokenExchange(
            client, cfg.tokenUrl, cfg.clientVersion, cleanCookie, fallbackVersion, fallbackSecret, serverSecs, "web-player"
        )
        if (tier2.first != null && !tier2.first!!.accessToken.isNullOrBlank()) {
            return@withContext finalizeSession(cleanCookie, tier2.first!!)
        }
        if (tier2.second > 0) lastHttp = tier2.second

        // Tier 3: Direct open.spotify.com HTML session fallback
        val tier3 = tryHtmlSessionFallback(client, cfg.webPlayerHomeUrl, cleanCookie)
        if (tier3.first != null && !tier3.first!!.accessToken.isNullOrBlank()) {
            return@withContext finalizeSession(cleanCookie, tier3.first!!)
        }
        if (tier3.second > 0) lastHttp = tier3.second

        val msg = when (lastHttp) {
            403 -> "Spotify returned HTTP 403. Your VPN/proxy IP may be blocked — try switching server."
            in 1..599 -> "Spotify token exchange failed (HTTP $lastHttp). Check your VPN/proxy or sign in again."
            else -> "Could not reach Spotify. Check your internet connection or proxy settings."
        }
        Result.failure(IllegalStateException(msg))
    }

    private fun fetchServerTime(client: OkHttpClient, url: String): Long {
        val localSecs = System.currentTimeMillis() / 1000L
        return runCatching {
            val req = Request.Builder().url(url).header("User-Agent", CHROME_UA).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use localSecs
                val parsed = json.decodeFromString<ServerTimeResp>(resp.body?.string().orEmpty())
                parsed.serverTime ?: localSecs
            }
        }.getOrDefault(localSecs)
    }

    private fun fetchLatestTotpSecret(
        client: OkHttpClient,
        sources: List<String>
    ): Pair<Int, ByteArray>? {
        val nowSecs = System.currentTimeMillis() / 1000L
        cachedTotp?.let { (ts, ver, secret) ->
            if (nowSecs - ts < 3600L) return ver to secret
        }
        for (url in sources) {
            val parsed = runCatching {
                val req = Request.Builder().url(url).header("Accept", "application/json").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val dict = json.decodeFromString<Map<String, List<Int>>>(resp.body?.string().orEmpty())
                    dict.entries
                        .mapNotNull { (k, v) -> k.toIntOrNull()?.takeIf { v.isNotEmpty() }?.let { it to v } }
                        .maxByOrNull { it.first }
                }
            }.getOrNull()
            if (parsed != null) {
                val secret = transformCipherBytes(parsed.second)
                cachedTotp = Triple(nowSecs, parsed.first, secret)
                return parsed.first to secret
            }
        }
        return null
    }

    private fun tryTokenExchange(
        client: OkHttpClient,
        tokenEndpoint: String,
        clientVersion: String,
        cleanCookie: String,
        totpVer: Int,
        secretBytes: ByteArray,
        serverSecs: Long,
        productType: String
    ): Pair<AccessTokenResp?, Int> {
        val nowMs = System.currentTimeMillis()
        val nowSecs = nowMs / 1000L
        val clientTotp = generateTotp(secretBytes, nowSecs, 30L)
        val serverTotp = generateTotp(secretBytes, serverSecs, 30L)

        val url = tokenEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("reason", "init")
            .addQueryParameter("productType", productType)
            .addQueryParameter("totp", clientTotp)
            .addQueryParameter("totpServer", serverTotp)
            .addQueryParameter("totpVer", totpVer.toString())
            .addQueryParameter("sTime", serverSecs.toString())
            .addQueryParameter("cTime", nowMs.toString())
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Cookie", "sp_dc=$cleanCookie")
            .header("Accept", "application/json")
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .header("app-platform", "WebPlayer")
            .header("spotify-app-version", clientVersion)
            .header("User-Agent", CHROME_UA)
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null to resp.code
                val body = resp.body?.string().orEmpty()
                json.decodeFromString<AccessTokenResp>(body) to resp.code
            }
        }.getOrDefault(null to 0)
    }

    private fun tryHtmlSessionFallback(
        client: OkHttpClient,
        homeUrl: String,
        cleanCookie: String
    ): Pair<AccessTokenResp?, Int> {
        val req = Request.Builder()
            .url(homeUrl)
            .header("Cookie", "sp_dc=$cleanCookie")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("User-Agent", CHROME_UA)
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null to resp.code
                val html = resp.body?.string().orEmpty()
                val rawJson = parseSessionJsonFromHtml(html) ?: return@use null to resp.code
                json.decodeFromString<AccessTokenResp>(rawJson) to resp.code
            }
        }.getOrDefault(null to 0)
    }

    private fun finalizeSession(cleanCookie: String, body: AccessTokenResp): Result<SpotifySession> {
        if (body.isAnonymous == true) {
            return Result.failure(
                IllegalStateException("Spotify returned an anonymous session. Your sp_dc cookie may be expired — please sign in again.")
            )
        }
        val token = body.accessToken?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Spotify did not return an accessToken."))
        val expiresAt = body.accessTokenExpirationTimestampMs ?: (System.currentTimeMillis() + 3_000_000L)
        return Result.success(
            SpotifySession(
                spDc = cleanCookie,
                accessToken = token,
                expiresAtMs = expiresAt
            )
        )
    }
}
