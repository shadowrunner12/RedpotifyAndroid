package io.redpotify.app.data.sponsorblock

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest

@Serializable
data class SponsorSegment(
    val uuid: String = "",
    val category: String,
    val segment: List<Double>,
    val actionType: String = "skip"
) {
    val startMs: Long get() = ((segment.getOrNull(0) ?: 0.0) * 1000.0).toLong()
    val endMs: Long get() = ((segment.getOrNull(1) ?: 0.0) * 1000.0).toLong()
}

@Serializable
private data class HashPrefixEntry(
    val videoID: String,
    val segments: List<SponsorSegment> = emptyList()
)

data class SkipAction(
    val segment: SponsorSegment,
    val fromPositionMs: Long,
    val toPositionMs: Long
)

/**
 * Privacy-preserving SponsorBlock client (4-hex SHA-256 prefix) for skipping non-music sections
 * (`music_offtopic`, `intro`, `outro`) in music videos.
 */
class SponsorBlockClient(
    private val clientProvider: () -> OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getSegments(videoId: String, categories: Set<String>): List<SponsorSegment> =
        withContext(Dispatchers.IO) {
            if (videoId.isBlank() || categories.isEmpty()) return@withContext emptyList()
            val prefix = sha256Prefix(videoId)
            val categoriesJson = categories.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
            val url = "https://sponsor.ajay.app/api/skipSegments/$prefix".toHttpUrl()
                .newBuilder()
                .addQueryParameter("categories", categoriesJson)
                .build()

            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .build()

            runCatching {
                clientProvider().newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use emptyList()
                    val entries = json.decodeFromString<List<HashPrefixEntry>>(body)
                    entries.firstOrNull { it.videoID == videoId }
                        ?.segments
                        ?.filter { it.actionType == "skip" && it.endMs > it.startMs }
                        ?.sortedBy { it.startMs }
                        .orEmpty()
                }
            }.getOrDefault(emptyList())
        }

    companion object {
        fun sha256Prefix(videoId: String, hexChars: Int = 4): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(hexChars)
        }
    }
}

class SponsorBlockHandler {
    private var segments: List<SponsorSegment> = emptyList()
    private var enabledCategories: Set<String> = emptySet()
    private val skippedKeys = mutableSetOf<String>()
    private var lastSkip: SkipAction? = null

    fun setSegments(newSegments: List<SponsorSegment>, categories: Set<String>) {
        segments = newSegments.sortedBy { it.startMs }
        enabledCategories = categories
        skippedKeys.clear()
        lastSkip = null
    }

    fun updateCategories(categories: Set<String>) {
        enabledCategories = categories
    }

    fun clear() {
        segments = emptyList()
        skippedKeys.clear()
        lastSkip = null
    }

    fun checkPosition(positionMs: Long): SkipAction? {
        if (segments.isEmpty() || enabledCategories.isEmpty()) return null
        val match = segments.firstOrNull { seg ->
            seg.category in enabledCategories &&
                positionMs >= seg.startMs &&
                positionMs < seg.endMs - 300L &&
                keyOf(seg) !in skippedKeys
        } ?: return null

        skippedKeys.add(keyOf(match))
        val action = SkipAction(match, positionMs, match.endMs)
        lastSkip = action
        return action
    }

    fun undoLastSkip(): Long? {
        val action = lastSkip ?: return null
        lastSkip = null
        return action.fromPositionMs
    }

    private fun keyOf(seg: SponsorSegment): String =
        seg.uuid.ifBlank { "${seg.category}:${seg.startMs}-${seg.endMs}" }
}
