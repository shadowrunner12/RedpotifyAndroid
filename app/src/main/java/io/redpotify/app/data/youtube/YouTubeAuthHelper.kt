package io.redpotify.app.data.youtube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest

data class ParsedYouTubeCookies(
    val cookieHeader: String,
    val sapisid: String,
    val cookieCount: Int
)

/**
 * YouTube cookie parser and SAPISIDHASH authenticator ported from RedTube.
 * Supports:
 * 1. Netscape / curl `cookies.txt` exports (including `Get cookies.txt LOCALLY` Chrome extension,
 *    both tab-delimited AND space-delimited after mobile copy-paste, UTF-8 BOM, CRLF, `#HttpOnly_`)
 * 2. Browser extension JSON exports (Cookie-Editor array of `{name, value, domain}`)
 * 3. Raw HTTP `Cookie:` headers (`SAPISID=...; SID=...; __Secure-3PAPISID=...`)
 */
object YouTubeAuthHelper {
    const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private val ALLOWED_DOMAINS = listOf("youtube.com", "google.com", "youtu.be", "googlevideo.com")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val AUTH_COOKIE_NAMES = setOf(
        "SAPISID",
        "__Secure-3PAPISID",
        "__Secure-1PAPISID",
        "SID",
        "__Secure-1PSID",
        "__Secure-3PSID",
        "HSID",
        "SSID",
        "APISID",
        "LOGIN_INFO"
    )

    fun extractCookieValue(cookieHeader: String, name: String): String? {
        return cookieHeader.split(";")
            .asSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter("=")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun extractSapisid(cookieHeader: String): String? {
        return extractCookieValue(cookieHeader, "SAPISID")
            ?: extractCookieValue(cookieHeader, "__Secure-3PAPISID")
            ?: extractCookieValue(cookieHeader, "__Secure-1PAPISID")
    }

    /**
     * Parses raw cookie input (Netscape `cookies.txt`, JSON array, or `k=v; k2=v2` header)
     * into a normalized HTTP `Cookie` header and extracts the SAPISID token if present.
     */
    fun parseCookieInput(rawInput: String): Result<ParsedYouTubeCookies> {
        val cleaned = rawInput
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("Please paste your YouTube cookies or import a cookies.txt file."))
        }

        val ytPairs = LinkedHashMap<String, String>()
        val otherGooglePairs = LinkedHashMap<String, String>()

        when {
            cleaned.startsWith("[") && cleaned.endsWith("]") -> {
                val parsed = runCatching { Json.parseToJsonElement(cleaned) as? JsonArray }.getOrNull()
                    ?: return Result.failure(IllegalArgumentException("Invalid JSON cookie format."))
                for (el in parsed) {
                    val obj = el as? JsonObject ?: continue
                    val domain = obj["domain"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                    if (domain.isNotBlank() && ALLOWED_DOMAINS.none { domain.contains(it) }) continue
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val value = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (name.isNotEmpty() && value.isNotEmpty() && !name.contains("\n") && !value.contains("\n")) {
                        if (domain.contains("youtube.com")) ytPairs[name] = value else otherGooglePairs[name] = value
                    }
                }
            }

            looksLikeNetscapeCookies(cleaned) -> {
                for (rawLine in cleaned.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) continue
                    val isHttpOnlyPrefix = line.startsWith("#HttpOnly_", ignoreCase = true)
                    if (line.startsWith("#") && !isHttpOnlyPrefix) continue

                    val body = if (isHttpOnlyPrefix) line.substring(10).trimStart() else line
                    val cols = if (body.contains('\t')) {
                        body.split('\t', limit = 7)
                    } else {
                        body.split(WHITESPACE_REGEX, limit = 7)
                    }
                    if (cols.size < 7) continue

                    val domain = cols[0].trim().lowercase()
                    if (ALLOWED_DOMAINS.none { domain.contains(it) }) continue
                    val name = cols[5].trim()
                    val value = cols[6].trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        if (domain.contains("youtube.com")) ytPairs[name] = value else otherGooglePairs[name] = value
                    }
                }
            }

            else -> {
                val singleLine = cleaned
                    .removePrefix("Cookie:")
                    .removePrefix("cookie:")
                    .replace("\n", "; ")
                for (part in singleLine.split(";")) {
                    val item = part.trim()
                    val eq = item.indexOf('=')
                    if (eq <= 0) continue
                    val name = item.substring(0, eq).trim()
                    val value = item.substring(eq + 1).trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        ytPairs[name] = value
                    }
                }
            }
        }

        // Merge with youtube.com cookies taking precedence over generic google.com cookies
        val merged = LinkedHashMap<String, String>(otherGooglePairs.size + ytPairs.size)
        merged.putAll(otherGooglePairs)
        merged.putAll(ytPairs)

        if (merged.isEmpty()) {
            return Result.failure(
                IllegalArgumentException(
                    "No valid YouTube cookies found. Import a cookies.txt file from youtube.com, or paste a Cookie header / Cookie-Editor JSON."
                )
            )
        }

        val hasAuth = merged.keys.any { it in AUTH_COOKIE_NAMES }
        val normalizedHeader = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val sapisid = extractSapisid(normalizedHeader).orEmpty()

        if (!hasAuth) {
            return Result.failure(
                IllegalArgumentException(
                    "Found ${merged.size} cookies, but no YouTube login cookies (SID / SAPISID / LOGIN_INFO). " +
                        "Make sure you are signed in to youtube.com before exporting."
                )
            )
        }

        return Result.success(
            ParsedYouTubeCookies(
                cookieHeader = normalizedHeader,
                sapisid = sapisid,
                cookieCount = merged.size
            )
        )
    }

    private fun looksLikeNetscapeCookies(text: String): Boolean {
        if (text.contains("Netscape HTTP Cookie File", ignoreCase = true) ||
            text.contains("HTTP Cookie File", ignoreCase = true)
        ) {
            return true
        }
        return text.lineSequence().any { rawLine ->
            val l = rawLine.trim()
            if (l.isEmpty()) return@any false
            val isHttpOnly = l.startsWith("#HttpOnly_", ignoreCase = true)
            if (l.startsWith("#") && !isHttpOnly) return@any false
            val body = if (isHttpOnly) l.substring(10).trimStart() else l
            if (body.count { it == '\t' } >= 6) return@any true
            val cols = body.split(WHITESPACE_REGEX, limit = 7)
            cols.size >= 7 &&
                (cols[1].equals("TRUE", ignoreCase = true) || cols[1].equals("FALSE", ignoreCase = true)) &&
                (cols[3].equals("TRUE", ignoreCase = true) || cols[3].equals("FALSE", ignoreCase = true))
        }
    }

    fun parseDataSyncId(dataSyncId: String?): Pair<String?, String?> {
        if (dataSyncId.isNullOrBlank()) return null to null
        val sep = dataSyncId.indexOf("||")
        if (sep < 0) return null to dataSyncId.trim().takeIf { it.isNotEmpty() }
        val first = dataSyncId.substring(0, sep).trim().takeIf { it.isNotEmpty() }
        val second = dataSyncId.substring(sep + 2).trim().takeIf { it.isNotEmpty() }
        return if (second != null) first to second else null to first
    }

    private val YTCFG_SET_REGEX = Regex("""ytcfg\.set\s*\(\s*(\{.+?\})\s*\)\s*;""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val PLAYER_ID_IN_URL_REGEX = Regex("""/s/player/([a-zA-Z0-9_-]{8,16})/""")
    private val jsonParser = Json { ignoreUnknownKeys = true }

    fun extractYtCfg(html: String): YouTubePageConfig? {
        if (html.isBlank()) return null
        var visitorData: String? = null
        var dataSyncId: String? = null
        var delegatedSessionId: String? = null
        var userSessionId: String? = null
        var sessionIndex: Int? = null
        var clientVersion: String? = null
        var sts: Int? = null
        var playerId: String? = null
        var loggedIn: Boolean? = null

        for (match in YTCFG_SET_REGEX.findAll(html)) {
            val obj = runCatching { jsonParser.parseToJsonElement(match.groupValues[1]) as? JsonObject }.getOrNull()
                ?: continue
            val ctxClient = (obj["INNERTUBE_CONTEXT"] as? JsonObject)?.get("client") as? JsonObject
            if (visitorData == null) {
                visitorData = obj["VISITOR_DATA"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: ctxClient?.get("visitorData")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            if (dataSyncId == null) {
                dataSyncId = obj["DATASYNC_ID"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            if (delegatedSessionId == null) {
                delegatedSessionId = obj["DELEGATED_SESSION_ID"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            if (userSessionId == null) {
                userSessionId = obj["USER_SESSION_ID"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            if (sessionIndex == null) {
                sessionIndex = obj["SESSION_INDEX"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            }
            if (clientVersion == null) {
                clientVersion = obj["INNERTUBE_CLIENT_VERSION"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: ctxClient?.get("clientVersion")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            if (sts == null) {
                sts = obj["STS"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            }
            if (playerId == null) {
                val jsUrl = obj["PLAYER_JS_URL"]?.jsonPrimitive?.contentOrNull
                    ?: obj["jsUrl"]?.jsonPrimitive?.contentOrNull
                if (!jsUrl.isNullOrBlank()) {
                    playerId = PLAYER_ID_IN_URL_REGEX.find(jsUrl)?.groupValues?.getOrNull(1)
                }
            }
            if (loggedIn == null) {
                val li = obj["LOGGED_IN"]?.jsonPrimitive?.contentOrNull
                if (li != null) {
                    loggedIn = li.equals("true", ignoreCase = true)
                }
            }
        }

        if (playerId == null) {
            playerId = PLAYER_ID_IN_URL_REGEX.find(html)?.groupValues?.getOrNull(1)
        }
        val (parsedDelegated, parsedUser) = parseDataSyncId(dataSyncId)
        val finalDelegated = delegatedSessionId ?: parsedDelegated
        val finalUser = userSessionId ?: parsedUser

        if (visitorData == null && dataSyncId == null && clientVersion == null && sts == null && playerId == null && loggedIn == null) {
            return null
        }
        return YouTubePageConfig(
            visitorData = visitorData,
            dataSyncId = dataSyncId,
            delegatedSessionId = finalDelegated,
            userSessionId = finalUser,
            sessionIndex = sessionIndex,
            clientVersion = clientVersion,
            sts = sts,
            playerId = playerId,
            loggedIn = loggedIn
        )
    }

    fun buildSapisidHash(
        sapisid: String,
        origin: String = YOUTUBE_ORIGIN,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        userSessionId: String? = null
    ): String {
        val hashInput = if (!userSessionId.isNullOrBlank()) {
            "$userSessionId $timestampSec $sapisid $origin"
        } else {
            "$timestampSec $sapisid $origin"
        }
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(hashInput.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return if (!userSessionId.isNullOrBlank()) {
            "${timestampSec}_${hex}_u"
        } else {
            "${timestampSec}_$hex"
        }
    }

    fun buildFullAuthHeader(
        cookieHeader: String,
        fallbackSapisid: String,
        origin: String = YOUTUBE_ORIGIN,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        userSessionId: String? = null
    ): String {
        val parts = mutableListOf<String>()
        val sapisid = extractCookieValue(cookieHeader, "SAPISID")
            ?: extractCookieValue(cookieHeader, "__Secure-3PAPISID")
            ?: fallbackSapisid
        if (sapisid.isNotBlank()) {
            parts += "SAPISIDHASH ${buildSapisidHash(sapisid, origin, timestampSec, userSessionId)}"
        }
        val p1 = extractCookieValue(cookieHeader, "__Secure-1PAPISID")
        if (!p1.isNullOrBlank()) {
            parts += "SAPISID1PHASH ${buildSapisidHash(p1, origin, timestampSec, userSessionId)}"
        }
        val p3 = extractCookieValue(cookieHeader, "__Secure-3PAPISID") ?: sapisid
        if (p3.isNotBlank()) {
            parts += "SAPISID3PHASH ${buildSapisidHash(p3, origin, timestampSec, userSessionId)}"
        }
        return parts.joinToString(" ")
    }

    fun isSignInRequiredError(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val l = message.lowercase()
        return l.contains("sign in") ||
            l.contains("login_required") ||
            l.contains("confirm you're not a bot") ||
            l.contains("confirm you’re not a bot") ||
            l.contains("youtube cookies") ||
            l.contains("age-restricted") ||
            l.contains("not a bot")
    }
}

data class YouTubePageConfig(
    val visitorData: String? = null,
    val dataSyncId: String? = null,
    val delegatedSessionId: String? = null,
    val userSessionId: String? = null,
    val sessionIndex: Int? = null,
    val clientVersion: String? = null,
    val sts: Int? = null,
    val playerId: String? = null,
    val loggedIn: Boolean? = null,
    val fetchedAtMs: Long = System.currentTimeMillis()
)
