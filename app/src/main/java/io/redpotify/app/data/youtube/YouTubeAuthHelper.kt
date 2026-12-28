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

    fun buildSapisidHash(
        sapisid: String,
        origin: String = YOUTUBE_ORIGIN,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest("$timestampSec $sapisid $origin".toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "${timestampSec}_$hex"
    }

    fun buildFullAuthHeader(
        cookieHeader: String,
        fallbackSapisid: String,
        origin: String = YOUTUBE_ORIGIN,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val parts = mutableListOf<String>()
        val sapisid = extractCookieValue(cookieHeader, "SAPISID") ?: fallbackSapisid
        if (sapisid.isNotBlank()) {
            parts += "SAPISIDHASH ${buildSapisidHash(sapisid, origin, timestampSec)}"
        }
        val p1 = extractCookieValue(cookieHeader, "__Secure-1PAPISID")
        if (!p1.isNullOrBlank()) {
            parts += "SAPISID1PHASH ${buildSapisidHash(p1, origin, timestampSec)}"
        }
        val p3 = extractCookieValue(cookieHeader, "__Secure-3PAPISID") ?: sapisid
        if (p3.isNotBlank()) {
            parts += "SAPISID3PHASH ${buildSapisidHash(p3, origin, timestampSec)}"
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
