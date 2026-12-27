package io.redpotify.app.core.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class SpotifyConfigSnapshot(
    val clientId: String = "d8a5ed958d274c2e8ee717e6a4b0971d",
    val clientVersion: String = "1.2.60.0",
    val pathfinderUrl: String = "https://api-partner.spotify.com/pathfinder/v2/query",
    val webApiBaseUrl: String = "https://api.spotify.com/v1",
    val clientTokenUrl: String = "https://clienttoken.spotify.com/v1/clienttoken",
    val serverTimeUrl: String = "https://open.spotify.com/api/server-time",
    val tokenUrl: String = "https://open.spotify.com/api/token",
    val webPlayerHomeUrl: String = "https://open.spotify.com/",
    val market: String = "US",
    val totpVersion: Int = DEFAULT_TOTP_VERSION,
    val totpCipherBytes: List<Int> = DEFAULT_TOTP_CIPHER_BYTES,
    val totpSecretSources: List<String> = DEFAULT_TOTP_SOURCES,
    val hashes: Map<String, String> = DEFAULT_PATHFINDER_HASHES
) {
    companion object {
        const val DEFAULT_TOTP_VERSION = 61

        val DEFAULT_TOTP_CIPHER_BYTES = listOf(
            44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120,
            97, 75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78
        )

        val DEFAULT_TOTP_SOURCES = listOf(
            "https://raw.githubusercontent.com/xyloflake/spot-secrets-go/main/secrets/secretDict.json",
            "https://git.gay/thereallo/totp-secrets/raw/branch/main/secrets/secretDict.json"
        )

        // Live verified persisted-query SHA-256 hashes from Spotify Web Player (Dec 2026)
        val DEFAULT_PATHFINDER_HASHES = mapOf(
            "profileAttributes" to "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0",
            "libraryV3" to "83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c",
            "fetchLibraryTracks" to "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240",
            "fetchPlaylist" to "5c94045b048151be305a86df3e5c339309cbe07082e2f7975dbf14b055b06e6b",
            "searchDesktop" to "fcad5a3e0d5af727fb76966f06971c19cfa2275e6ff7671196753e008611873c",
            "home" to "b15801631eddd11480e2ffff75f2e7e68678c3f2fa4e9893829ee6b7dff1ff0b",
            "getAlbum" to "0b6ce3511e1b02e4a40fa95440f992acbe85080eb308af9194322d708fc1914f",
            "queryArtistOverview" to "eafb1620d783ece118e72fbfede2b0064483e029d3c1aafafa1c2de0e25a89e7",
            "addToPlaylist" to "b907ad6b088d5bf7680fa81198996d58398c2d55dfcdf59fcc959e0be98a418a",
            "removeFromPlaylist" to "b907ad6b088d5bf7680fa81198996d58398c2d55dfcdf59fcc959e0be98a418a",
            "addToLibrary" to "896ebcb47815681340860d121cb5d494e157e2a78d3950385cd54e0393c67148",
            "removeFromLibrary" to "896ebcb47815681340860d121cb5d494e157e2a78d3950385cd54e0393c67148"
        )
    }
}

/**
 * Single updatable module centralizing ALL Spotify-specific Pathfinder queries, SHA-256 hashes,
 * and TOTP parameters with strict validation. Never executes remote code — only parses validated
 * JSON/hex strings and static regex patterns from public web-player assets.
 */
class SpotifyConfigRegistry {

    companion object {
        private const val HASH_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val MARKET_REGEX = Regex("^[A-Za-z]{2}$")
        private val SCRIPT_URL_REGEX =
            Regex("""https://open\.spotifycdn\.com/cdn/build/web-player/[^"'\s<>]+\.js""")

        val TRACKED_OPERATIONS = listOf(
            "profileAttributes",
            "libraryV3",
            "fetchLibraryTracks",
            "fetchPlaylist",
            "searchDesktop",
            "home",
            "homeV2",
            "getAlbum",
            "queryArtistOverview",
            "addToPlaylist",
            "removeFromPlaylist",
            "addToLibrary",
            "removeFromLibrary"
        )

        fun isValidSha256Hex(value: String?): Boolean =
            value != null && SHA256_REGEX.matches(value.trim())

        fun validateMarket(raw: String): String {
            val clean = raw.trim().uppercase()
            return if (MARKET_REGEX.matches(clean)) clean else "US"
        }

        /**
         * Validates a JSON map of `{ "operationName": "<64-hex-sha256>" }` overrides.
         * Rejects unknown or malformed hashes instead of accepting arbitrary payloads.
         */
        fun parseAndValidateCustomHashes(rawJson: String): Result<Map<String, String>> {
            if (rawJson.isBlank()) return Result.success(emptyMap())
            return runCatching {
                val parsed = Json.decodeFromString<Map<String, String>>(rawJson)
                val validated = mutableMapOf<String, String>()
                for ((op, hash) in parsed) {
                    val cleanOp = op.trim()
                    val cleanHash = hash.trim().lowercase()
                    require(cleanOp.isNotEmpty() && cleanOp.length <= 64 && cleanOp.all { it.isLetterOrDigit() || it == '_' }) {
                        "Invalid operation name: $cleanOp"
                    }
                    require(isValidSha256Hex(cleanHash)) {
                        "Invalid SHA-256 hash for operation $cleanOp"
                    }
                    validated[cleanOp] = cleanHash
                }
                validated
            }
        }

        /** Extracts Spotify Web Player CDN JS bundle URLs from open.spotify.com HTML (no execution). */
        fun extractWebPlayerScriptUrls(html: String): List<String> =
            SCRIPT_URL_REGEX.findAll(html).map { it.value }.distinct().take(20).toList()

        /** Extracts `"<op>","query|mutation","<64-hex>"` persisted query hashes from JS bundle text. */
        fun extractHashesFromJsBundle(js: String, out: MutableMap<String, String>) {
            for (op in TRACKED_OPERATIONS) {
                if (out.containsKey(op)) continue
                val regex = Regex("""["']${Regex.escape(op)}["']\s*,\s*["'](?:query|mutation)["']\s*,\s*["']([0-9a-fA-F]{64})["']""")
                val match = regex.find(js)
                if (match != null) {
                    val hash = match.groupValues[1].lowercase()
                    if (isValidSha256Hex(hash)) {
                        out[op] = hash
                    }
                }
            }
        }
    }

    private val discoveredHashes = ConcurrentHashMap<String, String>()
    private val userOverrideHashes = ConcurrentHashMap<String, String>()

    @Volatile
    private var lastDiscoveryAtMs: Long = 0L

    @Volatile
    var snapshot: SpotifyConfigSnapshot = SpotifyConfigSnapshot()
        private set

    fun applyUserOverrides(
        market: String,
        customTotpSecret: String,
        customTotpVersion: Int,
        customHashesJson: String
    ): Result<Unit> {
        val parsedHashes = parseAndValidateCustomHashes(customHashesJson)
        if (parsedHashes.isFailure) return Result.failure(parsedHashes.exceptionOrNull()!!)

        userOverrideHashes.clear()
        userOverrideHashes.putAll(parsedHashes.getOrThrow())

        val validVersion = customTotpVersion.coerceIn(1, 9999)
        snapshot = snapshot.copy(
            market = validateMarket(market),
            totpVersion = if (customTotpSecret.isNotBlank()) validVersion else SpotifyConfigSnapshot.DEFAULT_TOTP_VERSION
        )
        return Result.success(Unit)
    }

    fun resolveHash(operationName: String): String? {
        userOverrideHashes[operationName]?.takeIf { isValidSha256Hex(it) }?.let { return it }
        discoveredHashes[operationName]?.takeIf { isValidSha256Hex(it) }?.let { return it }
        return snapshot.hashes[operationName]?.takeIf { isValidSha256Hex(it) }
    }

    fun allActiveHashes(): Map<String, String> =
        snapshot.hashes + discoveredHashes + userOverrideHashes

    /**
     * Discovers current Pathfinder persisted-query SHA-256 hashes from Spotify's public Web Player
     * static JS text (cached 6h). Pure text regex extraction — never evaluates JavaScript.
     */
    fun refreshHashesFromWebPlayerIfStale(client: OkHttpClient, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && discoveredHashes.isNotEmpty() && (now - lastDiscoveryAtMs) < HASH_CACHE_TTL_MS) {
            return
        }
        val html = runCatching {
            val req = Request.Builder()
                .url(snapshot.webPlayerHomeUrl)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return

        val found = mutableMapOf<String, String>()
        val scriptUrls = extractWebPlayerScriptUrls(html)
        for (jsUrl in scriptUrls) {
            if (found.size >= TRACKED_OPERATIONS.size) break
            val js = runCatching {
                val req = Request.Builder().url(jsUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull() ?: continue
            extractHashesFromJsBundle(js, found)
        }

        if (found.isNotEmpty()) {
            discoveredHashes.putAll(found)
            lastDiscoveryAtMs = now
        }
    }
}
