package io.redpotify.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    DARK,
    AMOLED,
    LIGHT
}

@Serializable
enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    ENGLISH("en"),
    PERSIAN("fa")
}

@Serializable
enum class ProxyMode {
    SYSTEM,
    DIRECT,
    MANUAL
}

@Serializable
enum class ProxyProtocol {
    HTTP,
    SOCKS5
}

@Serializable
enum class AudioQuality(val targetBitrateKbps: Int) {
    LOW(64),
    NORMAL(128),
    HIGH(160),
    VERY_HIGH(256)
}

@Serializable
data class ProxyConfig(
    val mode: ProxyMode = ProxyMode.SYSTEM,
    val protocol: ProxyProtocol = ProxyProtocol.SOCKS5,
    val host: String = "127.0.0.1",
    val port: Int = 10808,
    val username: String = "",
    val password: String = "",
    val splitRouting: Boolean = false,
    val audioProxyProtocol: ProxyProtocol = ProxyProtocol.SOCKS5,
    val audioProxyHost: String = "",
    val audioProxyPort: Int = 10808,
    val audioProxyDirect: Boolean = false
)

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val proxy: ProxyConfig = ProxyConfig(),
    val wifiQuality: AudioQuality = AudioQuality.VERY_HIGH,
    val mobileQuality: AudioQuality = AudioQuality.NORMAL,
    val dataSaver: Boolean = false,
    val gaplessPlayback: Boolean = true,
    val crossfadeSeconds: Int = 0,
    val loudnessNormalization: Boolean = true,
    val sponsorBlockEnabled: Boolean = true,
    val sponsorBlockCategories: Set<String> = setOf("music_offtopic", "intro", "outro"),
    val autoCheckUpdates: Boolean = true,
    val streamCacheLimitMb: Int = 512,
    val equalizerEnabled: Boolean = false,
    val equalizerBandLevelsMb: List<Int> = emptyList(),
    val market: String = "US",
    val customTotpSecret: String = "",
    val customTotpVersion: Int = 61,
    val customPathfinderHashesJson: String = ""
)

@Serializable
data class SpotifySession(
    val spDc: String,
    val accessToken: String,
    val expiresAtMs: Long,
    val userId: String? = null,
    val displayName: String? = null,
    val avatarUrl: String? = null
)

@Serializable
data class SpotifyTrack(
    val id: String,
    val name: String,
    val artists: List<String>,
    val albumName: String = "",
    val albumId: String? = null,
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val isrc: String? = null,
    val isLiked: Boolean = false
) {
    val artistDisplay: String
        get() = artists.joinToString(", ").ifBlank { "Unknown Artist" }
}

@Serializable
data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val description: String = "",
    val owner: String = "",
    val ownerId: String? = null,
    val trackCount: Int = 0,
    val coverUrl: String? = null,
    val isOwnedByMe: Boolean = false
)

@Serializable
data class SpotifyAlbum(
    val id: String,
    val name: String,
    val artist: String,
    val releaseDate: String = "",
    val coverUrl: String? = null
)

@Serializable
data class SpotifyArtist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val genres: List<String> = emptyList()
)

@Serializable
data class HomeCard(
    val id: String,
    val kind: String, // "track", "playlist", "album", "artist"
    val title: String,
    val subtitle: String,
    val coverUrl: String? = null,
    val badge: String? = null,
    val albumName: String? = null,
    val durationMs: Long? = null
)

@Serializable
data class HomeSection(
    val title: String,
    val eyebrow: String? = null,
    val category: String = "music", // music, mixes, playlists, albums, artists, radio
    val items: List<HomeCard>
)

@Serializable
data class AudioCandidate(
    val provider: String, // "ytmusic" or "youtube"
    val videoId: String,
    val title: String,
    val uploader: String,
    val durationSecs: Long,
    val thumbnailUrl: String? = null
)

@Serializable
data class LyricLine(
    val timeMs: Long,
    val text: String
)

@Serializable
data class LyricsData(
    val trackName: String,
    val artistName: String,
    val synced: Boolean,
    val lines: List<LyricLine>,
    val plainLyrics: String? = null,
    val source: String = "LRCLIB"
)

data class ReleaseAssetInfo(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String? = null
)

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val tagName: String,
    val updateAvailable: Boolean,
    val changelog: String,
    val releaseUrl: String,
    val selectedAsset: ReleaseAssetInfo?,
    val expectedSha256: String?
)
