package io.redpotify.app.data.youtube.potoken

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

class PoTokenException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class BadWebViewException(message: String) : RuntimeException(message)

/**
 * Pure-Kotlin port of NewPipe's `JavaScriptUtil.kt` (GPL-3.0) using `kotlinx.serialization.json`
 * and `okio.ByteString` for BotGuard challenge descrambling, integrity token parsing, and
 * Uint8Array <-> URL-safe Base64 PO Token encoding.
 */
object PoTokenJsUtil {

    private val json = Json { ignoreUnknownKeys = true }

    fun parseChallengeData(rawChallengeData: String): String {
        val scrambled = json.parseToJsonElement(rawChallengeData).jsonArray
        val challengeData: JsonArray = if (scrambled.size > 1 && scrambled[1] is JsonPrimitive && scrambled[1].jsonPrimitive.isString) {
            val descrambled = descramble(scrambled[1].jsonPrimitive.content)
            json.parseToJsonElement(descrambled).jsonArray
        } else {
            scrambled[0].jsonArray
        }

        val messageId = challengeData.getOrNull(0)?.jsonPrimitive?.contentOrNull
        val interpreterHash = challengeData.getOrNull(3)?.jsonPrimitive?.contentOrNull
        val program = challengeData.getOrNull(4)?.jsonPrimitive?.contentOrNull
        val globalName = challengeData.getOrNull(5)?.jsonPrimitive?.contentOrNull
        val clientExperimentsStateBlob = challengeData.getOrNull(7)?.jsonPrimitive?.contentOrNull

        val safeScript = (challengeData.getOrNull(1) as? JsonArray)
            ?.firstOrNull { it is JsonPrimitive && it.isString }
            ?.jsonPrimitive?.contentOrNull
        val trustedResourceUrl = (challengeData.getOrNull(2) as? JsonArray)
            ?.firstOrNull { it is JsonPrimitive && it.isString }
            ?.jsonPrimitive?.contentOrNull

        val obj = buildJsonObject {
            put("messageId", messageId)
            put("interpreterJavascript", buildJsonObject {
                put("privateDoNotAccessOrElseSafeScriptWrappedValue", safeScript)
                put("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", trustedResourceUrl)
            })
            put("interpreterHash", interpreterHash)
            put("program", program)
            put("globalName", globalName)
            put("clientExperimentsStateBlob", clientExperimentsStateBlob)
        }
        return obj.toString()
    }

    fun parseIntegrityTokenData(rawIntegrityTokenData: String): Pair<String, Long> {
        val arr = json.parseToJsonElement(rawIntegrityTokenData).jsonArray
        val tokenB64 = arr.getOrNull(0)?.jsonPrimitive?.contentOrNull
            ?: throw PoTokenException("Missing integrity token in GenerateIT response")
        val ttlSec = arr.getOrNull(1)?.jsonPrimitive?.longOrNull ?: 3600L
        return base64ToU8(tokenB64) to ttlSec
    }

    fun stringToU8(identifier: String): String =
        newUint8Array(identifier.toByteArray(Charsets.UTF_8))

    fun u8ToBase64(poTokenU8: String): String {
        val bytes = poTokenU8.split(",")
            .map { it.trim().toUByte().toByte() }
            .toByteArray()
        return bytes.toByteString()
            .base64()
            .replace("+", "-")
            .replace("/", "_")
    }

    internal fun descramble(scrambledChallenge: String): String {
        return base64ToByteArray(scrambledChallenge)
            .map { (it + 97).toByte() }
            .toByteArray()
            .decodeToString()
    }

    private fun base64ToU8(base64: String): String =
        newUint8Array(base64ToByteArray(base64))

    private fun newUint8Array(contents: ByteArray): String =
        "new Uint8Array([" + contents.joinToString(",") { it.toUByte().toString() } + "])"

    private fun base64ToByteArray(base64: String): ByteArray {
        val normalized = base64
            .replace('-', '+')
            .replace('_', '/')
            .replace('.', '=')
        return (normalized.decodeBase64() ?: throw PoTokenException("Cannot base64 decode BotGuard payload"))
            .toByteArray()
    }
}
