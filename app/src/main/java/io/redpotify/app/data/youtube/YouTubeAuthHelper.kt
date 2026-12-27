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
 * 1. Raw HTTP `Cookie:` headers (`SAPISID=...; SID=...; __Secure-3PAPISID=...`)
 * 2. Netscape / curl `cookies.txt` exports (tab-separated 7-column format)
 * 3. Browser extension JSON exports (Cookie-Editor array of `{name, value, domain}`)
 */
object YouTubeAuthHelper {
    const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private val ALLOWED_DOMAINS = listOf("youtube.com", "google.com")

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
     * Parses raw pasted cookie input (Netscape `cookies.txt`, JSON array, or `k=v; k2=v2` header)
     * into a normalized HTTP `Cookie` header and extracts the SAPISID token.
     */
    fun parseCookieInput(rawInput: String): Result<ParsedYouTubeCookies> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Please paste your YouTube cookies."))
        }

        val pairs = LinkedHashMap<String, String>()

        when {
            trimmed.startsWith("[") && trimmed.endsWith("]") -> {
                val parsed = runCatching { Json.parseToJsonElement(trimmed) as? JsonArray }.getOrNull()
                    ?: return Result.failure(IllegalArgumentException("Invalid JSON cookie format."))
                for (el in parsed) {
                    val obj = el as? JsonObject ?: continue
                    val domain = obj["domain"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                    if (domain.isNotBlank() && ALLOWED_DOMAINS.none { domain.contains(it) }) continue
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val value = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (name.isNotEmpty() && value.isNotEmpty() && !name.contains("\n") && !value.contains("\n")) {
                        pairs[name] = value
                    }
                }
            }

            looksLikeNetscapeCookies(trimmed) -> {
                for (rawLine in trimmed.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) continue
                    if (line.startsWith("#") && !line.startsWith("#HttpOnly_")) continue
                    val clean = line.removePrefix("#HttpOnly_")
                    val cols = clean.split('\t')
                    if (cols.size < 7) continue
                    val domain = cols[0].lowercase()
                    if (ALLOWED_DOMAINS.none { domain.contains(it) }) continue
                    val name = cols[5].trim()
                    val value = cols[6].trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        pairs[name] = value
                    }
                }
            }

            else -> {
                val singleLine = trimmed
                    .removePrefix("Cookie:")
                    .removePrefix("cookie:")
                    .replace("\r", "")
                    .replace("\n", "; ")
                for (part in singleLine.split(";")) {
                    val item = part.trim()
                    val eq = item.indexOf('=')
                    if (eq <= 0) continue
                    val name = item.substring(0, eq).trim()
                    val value = item.substring(eq + 1).trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        pairs[name] = value
                    }
                }
            }
        }

        if (pairs.isEmpty()) {
            return Result.failure(
                IllegalArgumentException("No valid YouTube cookies found. Paste a Cookie header, cookies.txt, or Cookie-Editor JSON.")
            )
        }

        val hasAuth = pairs.keys.any { it in AUTH_COOKIE_NAMES }
        val normalizedHeader = pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val sapisid = extractSapisid(normalizedHeader).orEmpty()

        if (!hasAuth || sapisid.isBlank()) {
            return Result.failure(
                IllegalArgumentException(
                    "Missing YouTube login cookies (SAPISID / __Secure-3PAPISID). Make sure you are signed in to youtube.com before exporting cookies."
                )
            )
        }

        return Result.success(
            ParsedYouTubeCookies(
                cookieHeader = normalizedHeader,
                sapisid = sapisid,
                cookieCount = pairs.size
            )
        )
    }

    private fun looksLikeNetscapeCookies(text: String): Boolean {
        if (text.contains("# Netscape HTTP Cookie File", ignoreCase = true)) return true
        return text.lineSequence().any { line ->
            val l = line.trim().removePrefix("#HttpOnly_")
            !l.startsWith("#") && l.count { it == '\t' } >= 6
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
        val p3 = extractCookieValue(cookieHeader, "__Secure-3PAPISID")
        if (!p3.isNullOrBlank()) {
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
