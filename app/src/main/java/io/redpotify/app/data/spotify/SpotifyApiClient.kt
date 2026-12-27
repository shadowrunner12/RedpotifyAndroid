package io.redpotify.app.data.spotify

import io.redpotify.app.core.config.SpotifyConfigRegistry
import io.redpotify.app.domain.model.HomeCard
import io.redpotify.app.domain.model.HomeSection
import io.redpotify.app.domain.model.SpotifyAlbum
import io.redpotify.app.domain.model.SpotifyArtist
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.time.LocalTime
import java.time.Year

data class SpotifyProfile(
    val userId: String?,
    val displayName: String?,
    val avatarUrl: String?
)

data class SearchCatalogResults(
    val tracks: List<SpotifyTrack> = emptyList(),
    val playlists: List<SpotifyPlaylist> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    val artists: List<SpotifyArtist> = emptyList()
)

data class ArtistOverview(
    val artist: SpotifyArtist,
    val topTracks: List<SpotifyTrack>,
    val albums: List<SpotifyAlbum>,
    val relatedArtists: List<SpotifyArtist>
)

data class HomeBlendInput(
    val displayName: String? = null,
    val localRecentTracks: List<SpotifyTrack> = emptyList(),
    val localTopArtists: List<String> = emptyList(),
    val rotationSeed: Int = 0,
    val localHour: Int = LocalTime.now().hour
)

/**
 * Full Spotify Web Player Pathfinder v2 GraphQL + Web API client.
 * - Uses `SpotifyConfigRegistry` for all persisted-query hashes (zero hardcoded scattered hashes).
 * - Never fakes write success: all mutations verify HTTP 2xx / GraphQL non-error responses.
 */
class SpotifyApiClient(
    private val clientProvider: () -> OkHttpClient,
    private val configRegistry: SpotifyConfigRegistry
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var cachedClientToken: Pair<String, Long>? = null // token, expiresAtMs

    companion object {
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun idFromUri(uri: String?): String = uri?.substringAfterLast(':').orEmpty()

        fun stripHtmlTags(raw: String): String {
            return raw.replace(Regex("<[^>]*>"), " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#x27;", "'")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        internal fun JsonElement?.obj(key: String): JsonObject? =
            (this as? JsonObject)?.get(key) as? JsonObject

        internal fun JsonElement?.arr(key: String): JsonArray? =
            (this as? JsonObject)?.get(key) as? JsonArray

        internal fun JsonElement?.str(key: String): String? =
            ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull

        internal fun JsonElement?.long(key: String): Long? =
            ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.longOrNull

        internal fun JsonElement?.int(key: String): Int? =
            ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.intOrNull

        fun parsePathfinderTrack(data: JsonObject, isLiked: Boolean = false): SpotifyTrack? {
            val uri = data.str("uri") ?: return null
            if (!uri.contains(":track:")) return null
            val id = idFromUri(uri)
            if (id.isBlank()) return null
            val name = data.str("name") ?: return null

            val artists = data.obj("artists")?.arr("items")?.mapNotNull { item ->
                item.obj("profile")?.str("name") ?: item.str("name")
            }.orEmpty()

            val albumObj = data.obj("albumOfTrack")
            val albumName = albumObj?.str("name").orEmpty()
            val albumId = albumObj?.str("uri")?.let { idFromUri(it) }?.takeIf { it.isNotBlank() }
            val coverUrl = albumObj?.obj("coverArt")?.arr("sources")?.firstOrNull()?.str("url")
            val durationMs = data.obj("trackDuration")?.long("totalMilliseconds")
                ?: data.obj("duration")?.long("totalMilliseconds")
                ?: 0L

            return SpotifyTrack(
                id = id,
                name = name,
                artists = artists,
                albumName = albumName,
                albumId = albumId,
                durationMs = durationMs,
                coverUrl = coverUrl,
                isLiked = isLiked
            )
        }

        fun parseWebApiTrack(obj: JsonObject, isLiked: Boolean = false): SpotifyTrack? {
            val id = obj.str("id") ?: return null
            val name = obj.str("name") ?: return null
            val artists = obj.arr("artists")?.mapNotNull { it.str("name") }.orEmpty()
            val album = obj.obj("album")
            val albumName = album?.str("name").orEmpty()
            val albumId = album?.str("id")
            val coverUrl = album?.arr("images")?.firstOrNull()?.str("url")
            val durationMs = obj.long("duration_ms") ?: 0L
            val isrc = obj.obj("external_ids")?.str("isrc")
            return SpotifyTrack(
                id = id,
                name = name,
                artists = artists,
                albumName = albumName,
                albumId = albumId,
                durationMs = durationMs,
                coverUrl = coverUrl,
                isrc = isrc,
                isLiked = isLiked
            )
        }

        fun parsePathfinderPlaylist(data: JsonObject, myUserId: String? = null): SpotifyPlaylist? {
            val uri = data.str("uri") ?: return null
            if (!uri.contains(":playlist:")) return null
            val id = idFromUri(uri)
            if (id.isBlank()) return null
            val name = data.str("name") ?: return null
            val description = stripHtmlTags(data.str("description").orEmpty())
            val ownerObj = data.obj("ownerV2")?.obj("data")
            val owner = ownerObj?.str("name") ?: ownerObj?.str("username") ?: "Spotify"
            val ownerId = ownerObj?.str("username") ?: ownerObj?.str("uri")?.let { idFromUri(it) }
            val trackCount = data.obj("content")?.int("totalCount") ?: data.int("totalCount") ?: 0
            val coverUrl = data.obj("images")?.arr("items")?.firstOrNull()
                ?.arr("sources")?.firstOrNull()?.str("url")
                ?: data.obj("coverArt")?.arr("sources")?.firstOrNull()?.str("url")
            return SpotifyPlaylist(
                id = id,
                name = name,
                description = description,
                owner = owner,
                ownerId = ownerId,
                trackCount = trackCount,
                coverUrl = coverUrl,
                isOwnedByMe = myUserId != null && ownerId != null && ownerId.equals(myUserId, ignoreCase = true)
            )
        }

        fun parseWebApiPlaylist(obj: JsonObject, myUserId: String? = null): SpotifyPlaylist? {
            val id = obj.str("id") ?: return null
            val name = obj.str("name") ?: return null
            val description = stripHtmlTags(obj.str("description").orEmpty())
            val ownerObj = obj.obj("owner")
            val owner = ownerObj?.str("display_name") ?: ownerObj?.str("id") ?: "Spotify"
            val ownerId = ownerObj?.str("id")
            val trackCount = obj.obj("tracks")?.int("total") ?: 0
            val coverUrl = obj.arr("images")?.firstOrNull()?.str("url")
            return SpotifyPlaylist(
                id = id,
                name = name,
                description = description,
                owner = owner,
                ownerId = ownerId,
                trackCount = trackCount,
                coverUrl = coverUrl,
                isOwnedByMe = myUserId != null && ownerId != null && ownerId.equals(myUserId, ignoreCase = true)
            )
        }

        fun parsePathfinderAlbum(data: JsonObject): SpotifyAlbum? {
            val uri = data.str("uri") ?: return null
            if (!uri.contains(":album:")) return null
            val id = idFromUri(uri)
            if (id.isBlank()) return null
            val name = data.str("name") ?: return null
            val artist = data.obj("artists")?.arr("items")?.firstOrNull()
                ?.let { it.obj("profile")?.str("name") ?: it.str("name") }
                ?: "Album"
            val releaseDate = data.obj("date")?.int("year")?.toString()
                ?: data.obj("date")?.str("isoString")?.take(10)
                ?: ""
            val coverUrl = data.obj("coverArt")?.arr("sources")?.firstOrNull()?.str("url")
            return SpotifyAlbum(id = id, name = name, artist = artist, releaseDate = releaseDate, coverUrl = coverUrl)
        }

        fun parsePathfinderArtist(data: JsonObject): SpotifyArtist? {
            val uri = data.str("uri") ?: return null
            if (!uri.contains(":artist:")) return null
            val id = idFromUri(uri)
            if (id.isBlank()) return null
            val name = data.obj("profile")?.str("name") ?: data.str("name") ?: return null
            val coverUrl = data.obj("visuals")?.obj("avatarImage")?.arr("sources")?.firstOrNull()?.str("url")
            return SpotifyArtist(id = id, name = name, coverUrl = coverUrl)
        }

        fun parsePathfinderHomeSections(root: JsonObject): List<HomeSection> {
            val rawSections = root.obj("data")?.obj("home")?.obj("sectionContainer")?.obj("sections")?.arr("items")
                ?: root.obj("data")?.obj("homeV2")?.obj("sectionContainer")?.obj("sections")?.arr("items")
                ?: return emptyList()

            val sections = mutableListOf<HomeSection>()
            for (el in rawSections) {
                val sec = el as? JsonObject ?: continue
                val title = sec.obj("data")?.obj("title")?.str("text")
                    ?: sec.obj("data")?.obj("title")?.str("transformedLabel")
                    ?: "Made For You"
                val lower = title.lowercase()
                if (lower.contains("podcast") || lower.contains("audiobook") || lower.contains("episode")) continue

                val cards = mutableListOf<HomeCard>()
                val items = sec.obj("sectionItems")?.arr("items").orEmpty()
                for (itemEl in items) {
                    val item = itemEl as? JsonObject ?: continue
                    val d = item.obj("content")?.obj("data") ?: item.obj("content") ?: continue
                    val uri = d.str("uri") ?: item.str("uri") ?: continue
                    val id = idFromUri(uri)
                    if (id.isBlank() || uri.contains(":episode:") || uri.contains(":show:") ||
                        uri.contains(":audiobook:") || uri.contains(":chapter:")
                    ) continue

                    val kind = when {
                        uri.contains(":playlist:") -> "playlist"
                        uri.contains(":album:") -> "album"
                        uri.contains(":artist:") -> "artist"
                        else -> "track"
                    }
                    val cardTitle = d.str("name") ?: d.obj("profile")?.str("name") ?: "Untitled"
                    val rawSub = if (kind == "artist") {
                        "Artist"
                    } else {
                        d.str("description")?.takeIf { it.isNotBlank() }
                            ?: d.obj("artists")?.arr("items")?.firstOrNull()?.obj("profile")?.str("name")
                            ?: d.obj("ownerV2")?.obj("data")?.str("name")
                            ?: "Spotify"
                    }
                    val coverUrl = d.obj("images")?.arr("items")?.firstOrNull()?.arr("sources")?.firstOrNull()?.str("url")
                        ?: d.obj("coverArt")?.arr("sources")?.firstOrNull()?.str("url")
                        ?: d.obj("visuals")?.obj("avatarImage")?.arr("sources")?.firstOrNull()?.str("url")
                        ?: d.obj("albumOfTrack")?.obj("coverArt")?.arr("sources")?.firstOrNull()?.str("url")
                    val badge = when {
                        kind == "playlist" && cardTitle.contains("radio", ignoreCase = true) -> "RADIO"
                        kind == "album" -> "ALBUM"
                        else -> null
                    }
                    cards.add(
                        HomeCard(
                            id = id,
                            kind = kind,
                            title = cardTitle,
                            subtitle = stripHtmlTags(rawSub).ifBlank { "Spotify" },
                            coverUrl = coverUrl,
                            badge = badge
                        )
                    )
                }
                val deduped = cards.distinctBy { "${it.kind}:${it.id}" }
                if (deduped.isNotEmpty()) {
                    sections.add(
                        HomeSection(
                            title = title,
                            category = inferCategory(title, deduped),
                            items = deduped
                        )
                    )
                }
            }
            return sections
        }

        private fun inferCategory(title: String, items: List<HomeCard>): String {
            val l = title.lowercase()
            return when {
                l.contains("radio") -> "radio"
                l.contains("mix") || l.contains("made for") || l.contains("more like") -> "mixes"
                l.contains("release") || l.contains("album") -> "albums"
                items.all { it.kind == "artist" } -> "artists"
                items.all { it.kind == "playlist" } -> "playlists"
                items.all { it.kind == "album" } -> "albums"
                else -> "music"
            }
        }
    }

    private fun getClientToken(client: OkHttpClient): String? {
        val now = System.currentTimeMillis()
        cachedClientToken?.let { (tok, exp) ->
            if (now + 60_000L < exp) return tok
        }
        val cfg = configRegistry.snapshot
        val payload = buildJsonObject {
            put("client_data", buildJsonObject {
                put("client_version", cfg.clientVersion)
                put("client_id", cfg.clientId)
                put("js_sdk_data", buildJsonObject {
                    put("device_brand", "unknown")
                    put("device_model", "unknown")
                    put("os", "android")
                    put("os_version", "14")
                    put("device_id", "redpotify-android-webplayer-01")
                    put("device_type", "mobile")
                })
            })
        }
        return runCatching {
            val req = Request.Builder()
                .url(cfg.clientTokenUrl)
                .post(payload.toString().toRequestBody(jsonMedia))
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", CHROME_UA)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
                val granted = root?.obj("granted_token") ?: return@use null
                val tok = granted.str("token") ?: return@use null
                val ttl = granted.long("expires_after_seconds") ?: 3600L
                cachedClientToken = tok to (now + ttl * 1000L)
                tok
            }
        }.getOrNull()
    }

    private fun pathfinderQuery(
        token: String,
        operationName: String,
        variables: JsonObject,
        retryRefresh: Boolean = true
    ): JsonObject? {
        val client = clientProvider()
        val cfg = configRegistry.snapshot
        val hash = configRegistry.resolveHash(operationName) ?: run {
            configRegistry.refreshHashesFromWebPlayerIfStale(client)
            configRegistry.resolveHash(operationName)
        } ?: return null

        val bodyJson = buildJsonObject {
            put("operationName", operationName)
            put("variables", variables)
            put("extensions", buildJsonObject {
                put("persistedQuery", buildJsonObject {
                    put("version", 1)
                    put("sha256Hash", hash)
                })
            })
        }

        val reqBuilder = Request.Builder()
            .url(cfg.pathfinderUrl)
            .post(bodyJson.toString().toRequestBody(jsonMedia))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .header("app-platform", "WebPlayer")
            .header("spotify-app-version", cfg.clientVersion)
            .header("User-Agent", CHROME_UA)
        getClientToken(client)?.let { reqBuilder.header("client-token", it) }

        val parsed = runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
            }
        }.getOrNull()

        if (parsed != null && parsed["data"] != null && parsed["errors"] == null) {
            return parsed
        }
        // If Spotify rotated the hash, refresh hashes once from public web-player bundle and retry
        if (retryRefresh) {
            configRegistry.refreshHashesFromWebPlayerIfStale(client, force = true)
            val newHash = configRegistry.resolveHash(operationName)
            if (newHash != null && newHash != hash) {
                return pathfinderQuery(token, operationName, variables, retryRefresh = false)
            }
        }
        return parsed?.takeIf { it["data"] != null }
    }

    private fun webApiCall(
        method: String,
        pathOrUrl: String,
        token: String,
        jsonBody: String? = null
    ): Pair<Int, String> {
        val client = clientProvider()
        val cfg = configRegistry.snapshot
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else "${cfg.webApiBaseUrl}$pathOrUrl"
        val reqBody = when {
            jsonBody != null -> jsonBody.toRequestBody(jsonMedia)
            method in setOf("POST", "PUT", "DELETE") -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .method(method, reqBody)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .header("app-platform", "WebPlayer")
            .header("spotify-app-version", cfg.clientVersion)
            .header("User-Agent", CHROME_UA)
        getClientToken(client)?.let { reqBuilder.header("client-token", it) }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    suspend fun fetchProfile(token: String): Result<SpotifyProfile> = withContext(Dispatchers.IO) {
        runCatching {
            pathfinderQuery(token, "profileAttributes", buildJsonObject {})?.let { root ->
                val prof = root.obj("data")?.obj("me")?.obj("profile")
                if (prof != null) {
                    val username = prof.str("username")
                    val name = prof.str("name")?.takeIf { it.isNotBlank() } ?: username
                    val avatar = prof.obj("avatar")?.arr("sources")?.firstOrNull()?.str("url")
                    if (username != null || name != null) {
                        return@runCatching SpotifyProfile(username, name, avatar)
                    }
                }
            }
            val (code, body) = webApiCall("GET", "/me", token)
            if (code !in 200..299) error("Failed to load profile (HTTP $code)")
            val root = json.parseToJsonElement(body).jsonObject
            val uid = root.str("id")
            val name = root.str("display_name") ?: uid
            val avatar = root.arr("images")?.firstOrNull()?.str("url")
            SpotifyProfile(uid, name, avatar)
        }
    }

    suspend fun fetchUserPlaylists(token: String, myUserId: String? = null): Result<List<SpotifyPlaylist>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val vars = buildJsonObject {
                    put("filters", buildJsonArray { add(JsonPrimitive("Playlists")) })
                    put("order", JsonNull)
                    put("textFilter", "")
                    put("features", buildJsonArray {
                        add(JsonPrimitive("LIKED_SONGS"))
                        add(JsonPrimitive("YOUR_EPISODES_V2"))
                        add(JsonPrimitive("PRERELEASES"))
                        add(JsonPrimitive("EVENTS"))
                    })
                    put("limit", 50)
                    put("offset", 0)
                    put("flatten", false)
                    put("expandedFolders", buildJsonArray {})
                    put("folderUri", JsonNull)
                    put("includeFoldersWhenFlattening", true)
                }
                pathfinderQuery(token, "libraryV3", vars)?.let { root ->
                    val items = root.obj("data")?.obj("me")?.obj("libraryV3")?.arr("items")
                    if (items != null) {
                        return@runCatching items.mapNotNull { el ->
                            el.obj("item")?.obj("data")?.let { parsePathfinderPlaylist(it, myUserId) }
                        }
                    }
                }
                val (code, body) = webApiCall("GET", "/me/playlists?limit=50", token)
                if (code !in 200..299) error("Failed to load playlists (HTTP $code)")
                val root = json.parseToJsonElement(body).jsonObject
                root.arr("items")?.mapNotNull { (it as? JsonObject)?.let { o -> parseWebApiPlaylist(o, myUserId) } }.orEmpty()
            }
        }

    suspend fun fetchLikedSongs(token: String, offset: Int = 0, limit: Int = 50): Result<List<SpotifyTrack>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val vars = buildJsonObject {
                    put("offset", offset)
                    put("limit", limit)
                }
                pathfinderQuery(token, "fetchLibraryTracks", vars)?.let { root ->
                    val items = root.obj("data")?.obj("me")?.obj("library")?.obj("tracks")?.arr("items")
                    if (items != null) {
                        return@runCatching items.mapNotNull { el ->
                            el.obj("track")?.obj("data")?.let { parsePathfinderTrack(it, isLiked = true) }
                        }
                    }
                }
                val (code, body) = webApiCall("GET", "/me/tracks?offset=$offset&limit=$limit", token)
                if (code !in 200..299) error("Failed to load Liked Songs (HTTP $code)")
                val root = json.parseToJsonElement(body).jsonObject
                root.arr("items")?.mapNotNull { el ->
                    el.obj("track")?.let { parseWebApiTrack(it, isLiked = true) }
                }.orEmpty()
            }
        }

    suspend fun fetchPlaylistTracks(token: String, playlistId: String): Result<List<SpotifyTrack>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val vars = buildJsonObject {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", 0)
                    put("limit", 100)
                    put("enableWatchFeedEntrypoint", false)
                }
                pathfinderQuery(token, "fetchPlaylist", vars)?.let { root ->
                    val items = root.obj("data")?.obj("playlistV2")?.obj("content")?.arr("items")
                    if (items != null) {
                        return@runCatching items.mapNotNull { el ->
                            el.obj("itemV2")?.obj("data")?.let { parsePathfinderTrack(it, isLiked = false) }
                        }
                    }
                }
                val (code, body) = webApiCall("GET", "/playlists/$playlistId/tracks?limit=100", token)
                if (code !in 200..299) error("Failed to load playlist tracks (HTTP $code)")
                val root = json.parseToJsonElement(body).jsonObject
                root.arr("items")?.mapNotNull { el ->
                    el.obj("track")?.let { parseWebApiTrack(it, isLiked = false) }
                }.orEmpty()
            }
        }

    suspend fun fetchAlbumTracks(
        token: String,
        albumId: String,
        albumTitle: String = "",
        artistHint: String = "",
        coverUrl: String? = null
    ): Result<List<SpotifyTrack>> = withContext(Dispatchers.IO) {
        runCatching {
            // Primary: Pathfinder getAlbum
            val vars = buildJsonObject {
                put("uri", "spotify:album:$albumId")
                put("locale", "")
                put("offset", 0)
                put("limit", 50)
            }
            pathfinderQuery(token, "getAlbum", vars)?.let { root ->
                val albumUnion = root.obj("data")?.obj("albumUnion")
                val resolvedTitle = albumUnion?.str("name") ?: albumTitle
                val resolvedCover = albumUnion?.obj("coverArt")?.arr("sources")?.firstOrNull()?.str("url") ?: coverUrl
                val items = albumUnion?.obj("tracksV2")?.arr("items")
                    ?: albumUnion?.obj("tracks")?.arr("items")
                if (items != null && items.isNotEmpty()) {
                    val tracks = items.mapNotNull { el ->
                        val t = el.obj("track") ?: return@mapNotNull null
                        val uri = t.str("uri") ?: return@mapNotNull null
                        val id = idFromUri(uri)
                        val name = t.str("name") ?: return@mapNotNull null
                        val artists = t.obj("artists")?.arr("items")?.mapNotNull { a ->
                            a.obj("profile")?.str("name") ?: a.str("name")
                        }.orEmpty().ifEmpty { listOfNotNull(artistHint.takeIf { it.isNotBlank() }) }
                        val dur = t.obj("duration")?.long("totalMilliseconds") ?: 0L
                        SpotifyTrack(
                            id = id,
                            name = name,
                            artists = artists,
                            albumName = resolvedTitle,
                            albumId = albumId,
                            durationMs = dur,
                            coverUrl = resolvedCover
                        )
                    }
                    if (tracks.isNotEmpty()) return@runCatching tracks
                }
            }

            // Fallback: Web API /v1/albums/{id}/tracks
            val (code, body) = webApiCall("GET", "/albums/$albumId/tracks?limit=50", token)
            if (code in 200..299) {
                val root = json.parseToJsonElement(body).jsonObject
                val tracks = root.arr("items")?.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val id = o.str("id") ?: return@mapNotNull null
                    val name = o.str("name") ?: return@mapNotNull null
                    val artists = o.arr("artists")?.mapNotNull { it.str("name") }.orEmpty()
                    val dur = o.long("duration_ms") ?: 0L
                    SpotifyTrack(
                        id = id,
                        name = name,
                        artists = artists,
                        albumName = albumTitle,
                        albumId = albumId,
                        durationMs = dur,
                        coverUrl = coverUrl
                    )
                }.orEmpty()
                if (tracks.isNotEmpty()) return@runCatching tracks
            }

            val q = "$artistHint $albumTitle".trim()
            if (q.isNotBlank()) {
                return@runCatching searchCatalog(token, q).getOrDefault(SearchCatalogResults()).tracks
            }
            emptyList()
        }
    }

    suspend fun fetchArtistOverview(token: String, artistId: String, artistNameHint: String = ""): Result<ArtistOverview> =
        withContext(Dispatchers.IO) {
            runCatching {
                val vars = buildJsonObject {
                    put("uri", "spotify:artist:$artistId")
                    put("locale", "")
                }
                pathfinderQuery(token, "queryArtistOverview", vars)?.let { root ->
                    val union = root.obj("data")?.obj("artistUnion")
                    if (union != null) {
                        val name = union.obj("profile")?.str("name") ?: artistNameHint.ifBlank { "Artist" }
                        val avatar = union.obj("visuals")?.obj("avatarImage")?.arr("sources")?.firstOrNull()?.str("url")
                        val topTracks = union.obj("discography")?.obj("topTracks")?.arr("items")?.mapNotNull { el ->
                            el.obj("track")?.let { parsePathfinderTrack(it) }
                        }.orEmpty()
                        val albums = union.obj("discography")?.obj("albums")?.arr("items")?.mapNotNull { el ->
                            el.obj("releases")?.arr("items")?.firstOrNull()?.let { r ->
                                (r as? JsonObject)?.let { parsePathfinderAlbum(it) }
                            }
                        }.orEmpty()
                        val related = union.obj("relatedContent")?.obj("relatedArtists")?.arr("items")?.mapNotNull { el ->
                            (el as? JsonObject)?.let { parsePathfinderArtist(it) }
                        }.orEmpty()
                        return@runCatching ArtistOverview(
                            artist = SpotifyArtist(id = artistId, name = name, coverUrl = avatar),
                            topTracks = topTracks,
                            albums = albums,
                            relatedArtists = related
                        )
                    }
                }
                val res = if (artistNameHint.isNotBlank()) {
                    searchCatalog(token, artistNameHint).getOrDefault(SearchCatalogResults())
                } else {
                    SearchCatalogResults()
                }
                ArtistOverview(
                    artist = SpotifyArtist(id = artistId, name = artistNameHint.ifBlank { "Artist" }),
                    topTracks = res.tracks,
                    albums = res.albums,
                    relatedArtists = res.artists.filter { it.id != artistId }
                )
            }
        }

    suspend fun searchCatalog(token: String, query: String): Result<SearchCatalogResults> =
        withContext(Dispatchers.IO) {
            runCatching {
                val q = query.trim()
                if (q.isEmpty()) return@runCatching SearchCatalogResults()
                val vars = buildJsonObject {
                    put("searchTerm", q)
                    put("offset", 0)
                    put("limit", 15)
                    put("numberOfTopResults", 5)
                    put("includeAudiobooks", false)
                    put("includeArtistHasConcertsField", false)
                    put("includePreReleases", false)
                    put("includeLocalConcertsField", false)
                    put("includeAuthors", false)
                }
                pathfinderQuery(token, "searchDesktop", vars)?.let { root ->
                    val s2 = root.obj("data")?.obj("searchV2")
                    if (s2 != null) {
                        val tracks = s2.obj("tracksV2")?.arr("items")?.mapNotNull { el ->
                            el.obj("item")?.obj("data")?.let { parsePathfinderTrack(it) }
                        }.orEmpty()
                        val playlists = s2.obj("playlists")?.arr("items")?.mapNotNull { el ->
                            el.obj("data")?.let { parsePathfinderPlaylist(it) }
                        }.orEmpty()
                        val albums = s2.obj("albumsV2")?.arr("items")?.mapNotNull { el ->
                            el.obj("data")?.let { parsePathfinderAlbum(it) }
                        }.orEmpty()
                        val artists = s2.obj("artists")?.arr("items")?.mapNotNull { el ->
                            el.obj("data")?.let { parsePathfinderArtist(it) }
                        }.orEmpty()
                        return@runCatching SearchCatalogResults(tracks, playlists, albums, artists)
                    }
                }

                val enc = URLEncoder.encode(q, "UTF-8")
                val (code, body) = webApiCall("GET", "/search?q=$enc&type=track,playlist,album,artist&limit=15", token)
                if (code !in 200..299) error("Spotify search failed (HTTP $code)")
                val root = json.parseToJsonElement(body).jsonObject
                val tracks = root.obj("tracks")?.arr("items")?.mapNotNull { (it as? JsonObject)?.let { o -> parseWebApiTrack(o) } }.orEmpty()
                val playlists = root.obj("playlists")?.arr("items")?.mapNotNull { (it as? JsonObject)?.let { o -> parseWebApiPlaylist(o) } }.orEmpty()
                SearchCatalogResults(tracks = tracks, playlists = playlists)
            }
        }

    // ---------- Write Operations (NEVER fake success) ----------

    suspend fun toggleLikeTrack(token: String, trackId: String, like: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val method = if (like) "PUT" else "DELETE"
                val (code, _) = webApiCall(method, "/me/tracks?ids=$trackId", token)
                if (code in 200..299) return@runCatching

                // Pathfinder mutation fallback
                val op = if (like) "addToLibrary" else "removeFromLibrary"
                val vars = buildJsonObject {
                    put("uris", buildJsonArray { add(JsonPrimitive("spotify:track:$trackId")) })
                }
                val pf = pathfinderQuery(token, op, vars)
                if (pf != null && pf["errors"] == null) return@runCatching

                error("Failed to ${if (like) "like" else "unlike"} track on Spotify (HTTP $code)")
            }
        }

    suspend fun createPlaylist(
        token: String,
        userId: String,
        name: String,
        description: String = "",
        isPublic: Boolean = false
    ): Result<SpotifyPlaylist> = withContext(Dispatchers.IO) {
        runCatching {
            require(name.isNotBlank()) { "Playlist name cannot be empty" }
            val body = buildJsonObject {
                put("name", name.trim())
                put("description", description.trim())
                put("public", isPublic)
            }.toString()
            val (code, respBody) = webApiCall("POST", "/users/$userId/playlists", token, body)
            if (code !in 200..299) error("Failed to create playlist on Spotify (HTTP $code)")
            val obj = json.parseToJsonElement(respBody).jsonObject
            parseWebApiPlaylist(obj, userId) ?: error("Invalid playlist response from Spotify")
        }
    }

    suspend fun addTracksToPlaylist(token: String, playlistId: String, trackIds: List<String>): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(trackIds.isNotEmpty())
                val uris = trackIds.map { "spotify:track:$it" }
                val body = buildJsonObject {
                    put("uris", buildJsonArray { uris.forEach { add(JsonPrimitive(it)) } })
                }.toString()
                val (code, _) = webApiCall("POST", "/playlists/$playlistId/tracks", token, body)
                if (code in 200..299) return@runCatching

                val vars = buildJsonObject {
                    put("playlistItemUris", buildJsonArray { uris.forEach { add(JsonPrimitive(it)) } })
                    put("playlistUri", "spotify:playlist:$playlistId")
                    put("newPosition", buildJsonObject {
                        put("moveType", "BOTTOM_OF_PLAYLIST")
                        put("fromUid", JsonNull)
                    })
                }
                val pf = pathfinderQuery(token, "addToPlaylist", vars)
                if (pf != null && pf["errors"] == null) return@runCatching

                error("Failed to add track to playlist on Spotify (HTTP $code)")
            }
        }

    suspend fun removeTrackFromPlaylist(token: String, playlistId: String, trackId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = buildJsonObject {
                    put("tracks", buildJsonArray {
                        add(buildJsonObject { put("uri", "spotify:track:$trackId") })
                    })
                }.toString()
                val (code, _) = webApiCall("DELETE", "/playlists/$playlistId/tracks", token, body)
                if (code in 200..299) return@runCatching
                error("Failed to remove track from playlist on Spotify (HTTP $code)")
            }
        }

    suspend fun reorderPlaylistTrack(
        token: String,
        playlistId: String,
        rangeStart: Int,
        insertBefore: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("range_start", rangeStart)
                put("insert_before", insertBefore)
                put("range_length", 1)
            }.toString()
            val (code, _) = webApiCall("PUT", "/playlists/$playlistId/tracks", token, body)
            if (code in 200..299) return@runCatching
            error("Failed to reorder playlist on Spotify (HTTP $code)")
        }
    }

    // ---------- Personalized Blended Home Feed ----------

    suspend fun fetchHomeFeed(token: String, blend: HomeBlendInput): Result<List<HomeSection>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val vars = buildJsonObject {
                    put("timeZone", "UTC")
                    put("sp_t", "")
                    put("facet", "")
                    put("sectionItemsLimit", 16)
                }

                val (pfHome, spotifyRecent, likedRes) = coroutineScope {
                    val h = async {
                        pathfinderQuery(token, "home", vars) ?: pathfinderQuery(token, "homeV2", vars)
                    }
                    val rec = async { fetchSpotifyRecentlyPlayed(token, 20) }
                    val liked = async { fetchLikedSongs(token, 0, 20).getOrDefault(emptyList()) }
                    Triple(h.await(), rec.await(), liked.await())
                }

                val sections = mutableListOf<HomeSection>()
                fun pushUnique(sec: HomeSection) {
                    val deduped = sec.items.distinctBy { "${it.kind}:${it.id}" }
                    if (deduped.isEmpty()) return
                    if (sections.any { it.title.equals(sec.title, ignoreCase = true) }) return
                    sections.add(sec.copy(items = deduped))
                }

                // 1. Blended Jump back in (local Redpotify history first, then Spotify recently played)
                val jumpCards = (blend.localRecentTracks.take(12) + spotifyRecent.take(12))
                    .distinctBy { it.id }
                    .take(14)
                    .map { t ->
                        HomeCard(
                            id = t.id,
                            kind = "track",
                            title = t.name,
                            subtitle = t.artistDisplay,
                            coverUrl = t.coverUrl,
                            albumName = t.albumName.takeIf { it.isNotBlank() },
                            durationMs = t.durationMs.takeIf { it > 0 }
                        )
                    }
                if (jumpCards.isNotEmpty()) {
                    pushUnique(
                        HomeSection(
                            title = "Jump back in",
                            eyebrow = "Pick up where you left off",
                            category = "music",
                            items = jumpCards
                        )
                    )
                }

                // 2. Real Spotify Pathfinder Home shelves (Made For You, Daily Mix, etc.)
                pfHome?.let { root ->
                    parsePathfinderHomeSections(root).forEach { pushUnique(it) }
                }

                // 3. Taste-blended shelves (local top artists + liked artists)
                val seedArtists = (blend.localTopArtists +
                    blend.localRecentTracks.mapNotNull { it.artists.firstOrNull() } +
                    spotifyRecent.mapNotNull { it.artists.firstOrNull() } +
                    likedRes.mapNotNull { it.artists.firstOrNull() })
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
                    .distinctBy { it.lowercase() }

                val seed1 = seedArtists.getOrNull(blend.rotationSeed % seedArtists.size.coerceAtLeast(1))
                val seed2 = seedArtists.getOrNull((blend.rotationSeed + 1) % seedArtists.size.coerceAtLeast(1))

                val (mixRes, likeRes, artistRes, hitsRes) = coroutineScope {
                    val m = async { searchCatalog(token, "Daily Mix").getOrDefault(SearchCatalogResults()) }
                    val l = async {
                        val q = seed1?.let { "$it mix" } ?: "Discover Weekly"
                        searchCatalog(token, q).getOrDefault(SearchCatalogResults())
                    }
                    val a = async {
                        val q = seed2 ?: "Top Artists ${Year.now().value}"
                        searchCatalog(token, q).getOrDefault(SearchCatalogResults())
                    }
                    val h = async { searchCatalog(token, "Today's Top Hits").getOrDefault(SearchCatalogResults()) }
                    listOf(m.await(), l.await(), a.await(), h.await())
                }

                pushUnique(
                    HomeSection(
                        title = "Made For You",
                        eyebrow = blend.displayName?.let { "Made for $it" } ?: "Personalized mixes",
                        category = "mixes",
                        items = mixRes.playlists.take(10).map { p ->
                            HomeCard(p.id, "playlist", p.name, p.description.ifBlank { "By ${p.owner}" }, p.coverUrl, "MIX")
                        }
                    )
                )

                if (seed1 != null) {
                    val cards = likeRes.playlists.take(5).map { p ->
                        HomeCard(p.id, "playlist", p.name, p.description.ifBlank { "By ${p.owner}" }, p.coverUrl, "MIX")
                    } + likeRes.tracks.take(8).map { t ->
                        HomeCard(t.id, "track", t.name, t.artistDisplay, t.coverUrl, null, t.albumName, t.durationMs)
                    }
                    pushUnique(
                        HomeSection(
                            title = "More like $seed1",
                            eyebrow = "Inspired by your listening",
                            category = "mixes",
                            items = cards
                        )
                    )
                }

                val favArtists = (artistRes.artists + likeRes.artists + hitsRes.artists)
                    .distinctBy { it.id }
                    .take(12)
                    .map { a -> HomeCard(a.id, "artist", a.name, "Artist", a.coverUrl) }
                pushUnique(
                    HomeSection(
                        title = "Similar & Favorite Artists",
                        eyebrow = "Based on your plays",
                        category = "artists",
                        items = favArtists
                    )
                )

                pushUnique(
                    HomeSection(
                        title = "Today's Biggest Hits",
                        eyebrow = "Trending right now",
                        category = "music",
                        items = hitsRes.tracks.take(10).map { t ->
                            HomeCard(t.id, "track", t.name, t.artistDisplay, t.coverUrl, null, t.albumName, t.durationMs)
                        }
                    )
                )

                sections
            }
        }

    private fun fetchSpotifyRecentlyPlayed(token: String, limit: Int): List<SpotifyTrack> {
        return runCatching {
            val (code, body) = webApiCall("GET", "/me/player/recently-played?limit=$limit", token)
            if (code !in 200..299) return@runCatching emptyList()
            val root = json.parseToJsonElement(body).jsonObject
            root.arr("items")?.mapNotNull { el ->
                el.obj("track")?.let { parseWebApiTrack(it) }
            }.orEmpty().distinctBy { it.id }
        }.getOrDefault(emptyList())
    }
}
