package io.redpotify.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.data.spotify.ArtistOverview
import io.redpotify.app.domain.model.HomeCard
import io.redpotify.app.domain.model.SpotifyAlbum
import io.redpotify.app.domain.model.SpotifyArtist
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.CoverArt
import io.redpotify.app.ui.components.MediaShelfCard
import io.redpotify.app.ui.components.SkeletonListPlaceholder
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.components.TrackRow
import io.redpotify.app.ui.components.rememberCoverAccentColor
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    container: AppContainer,
    playlist: SpotifyPlaylist?, // null = Liked Songs
    onBack: () -> Unit,
    onPlayTracks: (List<SpotifyTrack>, Int, Boolean) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by container.playerController.uiState.collectAsState()
    var tracks by remember(playlist?.id) { mutableStateOf<List<SpotifyTrack>>(emptyList()) }
    var loading by remember(playlist?.id) { mutableStateOf(true) }
    var refreshing by remember(playlist?.id) { mutableStateOf(false) }
    var errorMsg by remember(playlist?.id) { mutableStateOf<String?>(null) }

    fun load(isPull: Boolean = false) {
        scope.launch {
            if (!isPull && tracks.isEmpty()) {
                val cached = if (playlist == null) {
                    container.repository.loadCachedLikedSongs()
                } else {
                    container.repository.loadCachedPlaylistTracks(playlist.id)
                }
                if (cached.isNotEmpty()) {
                    tracks = cached
                    loading = false
                    refreshing = true
                } else {
                    loading = true
                }
            } else if (isPull) {
                refreshing = true
            }
            errorMsg = null
            val res = if (playlist == null) {
                container.repository.fetchLikedSongs(0, 50)
            } else {
                container.repository.fetchPlaylistTracks(playlist.id)
            }
            res.onSuccess { tracks = it }
                .onFailure { if (tracks.isEmpty()) errorMsg = it.message ?: "Failed to load tracks" }
            loading = false
            refreshing = false
        }
    }

    LaunchedEffect(playlist?.id) { load(isPull = false) }

    val surfaceBg = MaterialTheme.colorScheme.background
    val heroAccent = rememberCoverAccentColor(
        coverUrl = playlist?.coverUrl ?: tracks.firstOrNull()?.coverUrl,
        fallback = if (playlist == null) RedpotifyCrimson else Color(0xFF4E1117)
    )
    val heroTop = lerp(surfaceBg, heroAccent, 0.65f)
    val heroMid = lerp(surfaceBg, heroAccent, 0.25f)

    PullToRefreshBox(
        isRefreshing = refreshing && tracks.isNotEmpty(),
        onRefresh = { load(isPull = true) },
        modifier = Modifier
            .fillMaxSize()
            .background(surfaceBg)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 160.dp)
        ) {
            // Spotify-style full-bleed cover-tinted hero header
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(heroTop, heroMid, surfaceBg)))
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.32f))
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }

                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (playlist == null) {
                                Box(
                                    modifier = Modifier
                                        .size(196.dp)
                                        .shadow(18.dp, RoundedCornerShape(12.dp))
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Brush.linearGradient(listOf(RedpotifyCrimson, Color(0xFF42080B)))),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(72.dp))
                                }
                            } else {
                                CoverArt(
                                    url = playlist.coverUrl,
                                    contentDescription = playlist.name,
                                    size = 196.dp,
                                    cornerRadius = 12.dp,
                                    modifier = Modifier.shadow(18.dp, RoundedCornerShape(12.dp), clip = false)
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            BidiText(
                                text = playlist?.name ?: stringResource(R.string.liked_songs),
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 2,
                                fillWidth = true
                            )
                            if (!playlist?.description.isNullOrBlank()) {
                                Text(
                                    text = playlist!!.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val metaText = buildString {
                                if (playlist != null) {
                                    append(playlist.owner)
                                    append(" • ")
                                }
                                append("${tracks.size.takeIf { it > 0 } ?: playlist?.trackCount ?: 0} songs")
                            }
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Spotify Action Row: Shuffle on start, Large Circular Crimson Play FAB on end
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(enabled = tracks.isNotEmpty()) { onPlayTracks(tracks, 0, true) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("Shuffle", style = MaterialTheme.typography.labelLarge)
                                }
                            }

                            Surface(
                                shape = CircleShape,
                                color = if (tracks.isNotEmpty()) RedpotifyCrimson else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .size(54.dp)
                                    .shadow(8.dp, CircleShape)
                                    .clip(CircleShape)
                                    .clickable(enabled = tracks.isNotEmpty()) { onPlayTracks(tracks, 0, false) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Rounded.PlayArrow,
                                        contentDescription = "Play",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (refreshing && tracks.isNotEmpty()) {
                item {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = RedpotifyCrimson
                    )
                }
            }

            when {
                loading -> item { SkeletonListPlaceholder(rows = 7) }
                errorMsg != null -> item {
                    StateMessageCard(
                        title = "Couldn't load tracks",
                        subtitle = errorMsg.orEmpty(),
                        actionLabel = stringResource(R.string.retry),
                        onAction = { load(isPull = false) }
                    )
                }
                tracks.isEmpty() -> item {
                    StateMessageCard(title = "No tracks", subtitle = "This playlist is currently empty.")
                }
                else -> {
                    itemsIndexed(tracks, key = { idx, t -> "${t.id}_$idx" }) { index, track ->
                        val isCurrent = playerState.currentTrack?.id == track.id
                        Column {
                            TrackRow(
                                track = track,
                                isPlaying = isCurrent,
                                isLoading = isCurrent && (playerState.isLoading || playerState.isBuffering),
                                trackNumber = index + 1,
                                onClick = { onPlayTracks(tracks, index, false) },
                                onToggleLike = {
                                    val newLike = !track.isLiked
                                    scope.launch {
                                        container.repository.toggleLikeTrack(track, newLike)
                                            .onSuccess {
                                                tracks = if (playlist == null && !newLike) {
                                                    tracks.filterNot { it.id == track.id }
                                                } else {
                                                    tracks.map { if (it.id == track.id) it.copy(isLiked = newLike) else it }
                                                }
                                            }
                                            .onFailure { err ->
                                                Toast.makeText(context, err.message ?: "Spotify sync failed", Toast.LENGTH_LONG).show()
                                            }
                                    }
                                },
                                onMoreClick = { onTrackMore(track) }
                            )
                            if (playlist != null && playlist.isOwnedByMe) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    if (index > 0) {
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    container.repository.reorderPlaylistTrack(playlist.id, index, index - 1)
                                                        .onSuccess {
                                                            val mutable = tracks.toMutableList()
                                                            val moved = mutable.removeAt(index)
                                                            mutable.add(index - 1, moved)
                                                            tracks = mutable
                                                        }
                                                        .onFailure { err ->
                                                            Toast.makeText(context, err.message ?: "Reorder failed", Toast.LENGTH_LONG).show()
                                                        }
                                                }
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    if (index < tracks.lastIndex) {
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    container.repository.reorderPlaylistTrack(playlist.id, index, index + 1)
                                                        .onSuccess {
                                                            val mutable = tracks.toMutableList()
                                                            val moved = mutable.removeAt(index)
                                                            mutable.add(index + 1, moved)
                                                            tracks = mutable
                                                        }
                                                        .onFailure { err ->
                                                            Toast.makeText(context, err.message ?: "Reorder failed", Toast.LENGTH_LONG).show()
                                                        }
                                                }
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                container.repository.removeTrackFromPlaylist(playlist.id, track.id)
                                                    .onSuccess { tracks = tracks.filterIndexed { i, _ -> i != index } }
                                                    .onFailure { err ->
                                                        Toast.makeText(context, err.message ?: "Remove failed", Toast.LENGTH_LONG).show()
                                                    }
                                            }
                                        },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AlbumDetailScreen(
    container: AppContainer,
    album: SpotifyAlbum,
    onBack: () -> Unit,
    onPlayTracks: (List<SpotifyTrack>, Int, Boolean) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val playerState by container.playerController.uiState.collectAsState()
    var tracks by remember(album.id) { mutableStateOf<List<SpotifyTrack>>(emptyList()) }
    var loading by remember(album.id) { mutableStateOf(true) }
    var refreshing by remember(album.id) { mutableStateOf(false) }
    var errorMsg by remember(album.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(album.id) {
        val cached = container.repository.loadCachedAlbumTracks(album.id)
        if (cached.isNotEmpty()) {
            tracks = cached
            loading = false
            refreshing = true
        } else {
            loading = true
        }
        errorMsg = null
        container.repository.fetchAlbumTracks(album.id, album.name, album.artist, album.coverUrl)
            .onSuccess { tracks = it }
            .onFailure { if (tracks.isEmpty()) errorMsg = it.message ?: "Failed to load album" }
        loading = false
        refreshing = false
    }

    val surfaceBg = MaterialTheme.colorScheme.background
    val accent = rememberCoverAccentColor(album.coverUrl, fallback = Color(0xFF421114))
    val heroTop = lerp(surfaceBg, accent, 0.65f)
    val heroMid = lerp(surfaceBg, accent, 0.24f)

    Box(Modifier.fillMaxSize().background(surfaceBg)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 160.dp)
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(heroTop, heroMid, surfaceBg)))
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.32f))
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CoverArt(
                                url = album.coverUrl,
                                contentDescription = album.name,
                                size = 196.dp,
                                cornerRadius = 12.dp,
                                modifier = Modifier.shadow(18.dp, RoundedCornerShape(12.dp), clip = false)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            BidiText(
                                text = album.name,
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 2,
                                fillWidth = true
                            )
                            Text(
                                text = "${album.artist} ${if (album.releaseDate.isNotBlank()) "• ${album.releaseDate}" else ""}".trim(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(enabled = tracks.isNotEmpty()) { onPlayTracks(tracks, 0, true) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("Shuffle", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (tracks.isNotEmpty()) RedpotifyCrimson else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .size(54.dp)
                                    .shadow(8.dp, CircleShape)
                                    .clip(CircleShape)
                                    .clickable(enabled = tracks.isNotEmpty()) { onPlayTracks(tracks, 0, false) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(32.dp))
                                }
                            }
                        }
                    }
                }
            }
            if (refreshing) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp), color = RedpotifyCrimson)
                }
            }
            when {
                loading -> item { SkeletonListPlaceholder(rows = 6) }
                errorMsg != null -> item { StateMessageCard("Error", errorMsg.orEmpty()) }
                else -> itemsIndexed(tracks, key = { idx, t -> "${t.id}_$idx" }) { idx, track ->
                    val isCurrent = playerState.currentTrack?.id == track.id
                    TrackRow(
                        track = track,
                        isPlaying = isCurrent,
                        isLoading = isCurrent && (playerState.isLoading || playerState.isBuffering),
                        trackNumber = idx + 1,
                        onClick = { onPlayTracks(tracks, idx, false) },
                        onMoreClick = { onTrackMore(track) }
                    )
                }
            }
        }
    }
}

@Composable
fun ArtistDetailScreen(
    container: AppContainer,
    artist: SpotifyArtist,
    onBack: () -> Unit,
    onPlayTracks: (List<SpotifyTrack>, Int, Boolean) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val playerState by container.playerController.uiState.collectAsState()
    var overview by remember(artist.id) { mutableStateOf<ArtistOverview?>(null) }
    var loading by remember(artist.id) { mutableStateOf(true) }
    var errorMsg by remember(artist.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(artist.id) {
        loading = true
        errorMsg = null
        container.repository.fetchArtistOverview(artist.id, artist.name)
            .onSuccess { overview = it }
            .onFailure { errorMsg = it.message ?: "Failed to load artist" }
        loading = false
    }

    val surfaceBg = MaterialTheme.colorScheme.background
    val coverUrl = overview?.artist?.coverUrl ?: artist.coverUrl
    val accent = rememberCoverAccentColor(coverUrl, fallback = Color(0xFF4A1218))
    val heroTop = lerp(surfaceBg, accent, 0.65f)
    val heroMid = lerp(surfaceBg, accent, 0.25f)

    Box(Modifier.fillMaxSize().background(surfaceBg)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 160.dp)
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(heroTop, heroMid, surfaceBg)))
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.32f))
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CoverArt(
                                url = coverUrl,
                                contentDescription = artist.name,
                                size = 164.dp,
                                circular = true,
                                modifier = Modifier.shadow(16.dp, CircleShape, clip = false)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "ARTIST",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = RedpotifyCrimson
                                )
                                BidiText(
                                    text = overview?.artist?.name ?: artist.name,
                                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 2,
                                    fillWidth = true
                                )
                            }
                            val topTracks = overview?.topTracks.orEmpty()
                            if (topTracks.isNotEmpty()) {
                                Surface(
                                    shape = CircleShape,
                                    color = RedpotifyCrimson,
                                    modifier = Modifier
                                        .size(54.dp)
                                        .shadow(8.dp, CircleShape)
                                        .clip(CircleShape)
                                        .clickable { onPlayTracks(topTracks, 0, false) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(32.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            when {
                loading -> item { SkeletonListPlaceholder(rows = 6) }
                errorMsg != null -> item { StateMessageCard("Error", errorMsg.orEmpty()) }
                else -> {
                    val data = overview ?: return@LazyColumn
                    if (data.topTracks.isNotEmpty()) {
                        item {
                            Text(
                                "Popular",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                        itemsIndexed(data.topTracks.take(10), key = { idx, t -> "at_${t.id}_$idx" }) { idx, tr ->
                            val isCurrent = playerState.currentTrack?.id == tr.id
                            TrackRow(
                                track = tr,
                                isPlaying = isCurrent,
                                isLoading = isCurrent && (playerState.isLoading || playerState.isBuffering),
                                trackNumber = idx + 1,
                                onClick = { onPlayTracks(data.topTracks, idx, false) },
                                onMoreClick = { onTrackMore(tr) }
                            )
                        }
                    }
                    if (data.albums.isNotEmpty()) {
                        item {
                            Text(
                                "Discography",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(data.albums, key = { it.id }) { al ->
                                    MediaShelfCard(
                                        card = HomeCard(al.id, "album", al.name, al.releaseDate.ifBlank { al.artist }, al.coverUrl, "ALBUM"),
                                        onClick = { onOpenAlbum(al) }
                                    )
                                }
                            }
                        }
                    }
                    if (data.relatedArtists.isNotEmpty()) {
                        item {
                            Text(
                                "Fans Also Like",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(data.relatedArtists, key = { it.id }) { rel ->
                                    MediaShelfCard(
                                        card = HomeCard(rel.id, "artist", rel.name, "Artist", rel.coverUrl),
                                        onClick = { onOpenArtist(rel) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
