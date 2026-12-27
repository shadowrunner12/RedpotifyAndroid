package io.redpotify.app.data.youtube

import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.SpotifyTrack
import kotlin.math.abs

/**
 * Scores YouTube / YouTube Music audio candidates against a Spotify track using:
 * - Unicode-safe title & artist similarity (including Persian/Arabic normalization)
 * - Duration accuracy
 * - ISRC match boost when available
 * - Official audio / Topic channel preference
 * - Heavy penalties for live/remix/cover/slowed/karaoke/reverb/8d unless the Spotify track itself is one
 */
object TrackMatcher {

    private val STRIP_PATTERNS = listOf(
        "(official audio)",
        "(official video)",
        "(official music video)",
        "(official lyric video)",
        "(lyric video)",
        "[official audio]",
        "[official video]",
        "[official music video]",
        "(remastered)",
        "(explicit)",
        "(audio)",
        "official audio",
        "official video",
        "official music video",
        "feat.",
        "ft."
    )

    private val UNWANTED_VARIANT_KEYWORDS = listOf(
        "live",
        "remix",
        "karaoke",
        "slowed",
        "reverb",
        "cover",
        "instrumental",
        "8d",
        "sped up",
        "nightcore",
        "acoustic",
        "mashup"
    )

    fun isValidYouTubeVideoId(id: String?): Boolean =
        id != null && id.length == 11 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    fun normalizeText(raw: String): String {
        var s = raw.lowercase()
        for (pat in STRIP_PATTERNS) {
            s = s.replace(pat, " ")
        }
        // Normalize Arabic Yeh/Kaf to Persian Yeh/Kaf and ZWNJ to space
        s = s.replace('\u064A', '\u06CC')
            .replace('\u0643', '\u06A9')
            .replace('\u200C', ' ')
        val cleaned = buildString(s.length) {
            for (ch in s) {
                if (ch.isLetterOrDigit() || ch.isWhitespace()) append(ch) else append(' ')
            }
        }
        return cleaned.trim().replace(Regex("\\s+"), " ")
    }

    fun scoreCandidate(
        track: SpotifyTrack,
        candidate: AudioCandidate,
        matchedViaIsrc: Boolean = false
    ): Int {
        val normTargetTitle = normalizeText(track.name)
        val normCandTitle = normalizeText(candidate.title)
        val normCandUploader = normalizeText(candidate.uploader)
        val normCandFull = normalizeText("${candidate.uploader} ${candidate.title}")

        if (normTargetTitle.isEmpty() || normCandFull.isEmpty()) return -1000

        var score = 0
        if (matchedViaIsrc) score += 60

        // Duration scoring
        val targetDurSecs = track.durationMs / 1000L
        if (targetDurSecs > 30L && candidate.durationSecs > 0L) {
            val diff = abs(targetDurSecs - candidate.durationSecs)
            if (diff > 25L) return -1000
            score += when {
                diff <= 3L -> 55
                diff <= 6L -> 40
                else -> (22 - diff).toInt()
            }
        }

        // Title matching
        val titleWords = normTargetTitle.split(' ').filter { it.length >= 2 }
        when {
            normCandTitle == normTargetTitle -> score += 95
            normCandFull.contains(normTargetTitle) -> score += 68
            titleWords.isNotEmpty() -> {
                val hits = titleWords.count { normCandFull.contains(it) }
                if (hits * 2 < titleWords.size) return -1000
                score += hits * 20
            }
        }

        // Artist matching
        var artistMatched = false
        for (artist in track.artists) {
            val normA = normalizeText(artist)
            if (normA.isEmpty()) continue
            if (normCandFull.contains(normA)) {
                score += 48
                artistMatched = true
            } else {
                val aWords = normA.split(' ').filter { it.length >= 2 }
                val hits = aWords.count { normCandFull.contains(it) }
                if (hits > 0) {
                    score += hits * 16
                    artistMatched = true
                }
            }
        }
        if (track.artists.isNotEmpty() && !artistMatched) {
            score -= 45
        }

        // Prefer YouTube Music / Topic / Official Audio releases
        if (candidate.provider.equals("ytmusic", ignoreCase = true)) score += 25
        val rawLowerTitle = candidate.title.lowercase()
        val rawLowerUploader = candidate.uploader.lowercase()
        if (rawLowerUploader.endsWith("- topic") || rawLowerUploader.contains("vevo")) score += 22
        if (rawLowerTitle.contains("official audio") || rawLowerTitle.contains("audio")) score += 12

        // Penalize live/remix/cover/slowed/karaoke unless target track itself contains the word
        for (bad in UNWANTED_VARIANT_KEYWORDS) {
            if (!normTargetTitle.contains(bad) &&
                (normCandTitle.contains(bad) || normCandUploader.contains(bad))
            ) {
                score -= 55
            }
        }

        return score
    }

    fun rankCandidates(
        track: SpotifyTrack,
        candidates: List<AudioCandidate>,
        isrcMatchedIds: Set<String> = emptySet()
    ): List<Pair<AudioCandidate, Int>> {
        return candidates
            .filter { isValidYouTubeVideoId(it.videoId) }
            .distinctBy { it.videoId }
            .map { cand -> cand to scoreCandidate(track, cand, cand.videoId in isrcMatchedIds) }
            .sortedByDescending { it.second }
    }

    fun pickBestCandidate(
        track: SpotifyTrack,
        candidates: List<AudioCandidate>,
        isrcMatchedIds: Set<String> = emptySet()
    ): AudioCandidate? {
        val ranked = rankCandidates(track, candidates, isrcMatchedIds)
        return ranked.firstOrNull { it.second >= 25 }?.first ?: ranked.firstOrNull { it.second > -500 }?.first
    }
}
