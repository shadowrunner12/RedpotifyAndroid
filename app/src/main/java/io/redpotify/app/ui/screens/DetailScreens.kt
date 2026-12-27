package io.redpotify.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import io.redpotify.app.ui.theme.BidiText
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
    var tracks by remember { mutableStateOf<List<SpotifyTrack>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun load() {
        scope.launch {
            loading = true
            errorMsg = null
            val res = if (playlist == null) {
                container.repository.fetchLikedSongs(0, 50)
            } else {
                container.repository.fetchPlaylistTracks(playlist.id)
            }
            res.onSuccess { tracks = it }
                .onFailure { errorMsg = it.message ?: "Failed to load tracks" }
            loading = false
        }
    }

    LaunchedEffect(playlist?.id) { load() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(playlist?.name ?: stringResource(R.string.liked_songs), maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(bottom = 120.dp)
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CoverArt(url = playlist?.coverUrl, contentDescription = playlist?.name, size = 180.dp)
                    BidiText(
                        text = playlist?.name ?: stringResource(R.string.liked_songs),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    if (!playlist?.description.isNullOrBlank()) {
                        Text(
                            playlist!!.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            enabled = tracks.isNotEmpty(),
                            onClick = { onPlayTracks(tracks, 0, false) }
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.size(4.dp))
                            Text("Play")
                        }
                        OutlinedButton(
                            enabled = tracks.isNotEmpty(),
                            onClick = { onPlayTracks(tracks, 0, true) }
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Shuffle")
                        }
                    }
                }
            }

            when {
                loading -> item { SkeletonListPlaceholder(rows = 7) }
                errorMsg != null -> item {
                    StateMessageCard(
                        title = "Couldn't load tracks",
                        subtitle = errorMsg.orEmpty(),
                        actionLabel = stringResource(R.string.retry),
                        onAction = { load() }
                    )
                }
                tracks.isEmpty() -> item {
                    StateMessageCard(title = "No tracks", subtitle = "This playlist is currently empty.")
                }
                else -> {
                    itemsIndexed(tracks, key = { idx, t -> "${t.id}_$idx" }) { index, track ->
                        Column {
                            TrackRow(
                                track = track,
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
                                                // Never fake success on write failure!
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    container: AppContainer,
    album: SpotifyAlbum,
    onBack: () -> Unit,
    onPlayTracks: (List<SpotifyTrack>, Int, Boolean) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val scope = rememberCoroutineScope()
    var tracks by remember { mutableStateOf<List<SpotifyTrack>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(album.id) {
        loading = true
        errorMsg = null
        container.repository.fetchAlbumTracks(album.id, album.name, album.artist, album.coverUrl)
            .onSuccess { tracks = it }
            .onFailure { errorMsg = it.message ?: "Failed to load album" }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(album.name, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 120.dp)
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CoverArt(url = album.coverUrl, contentDescription = album.name, size = 180.dp)
                    BidiText(text = album.name, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${album.artist} ${album.releaseDate}".trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(enabled = tracks.isNotEmpty(), onClick = { onPlayTracks(tracks, 0, false) }) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.size(4.dp))
                        Text("Play Album")
                    }
                }
            }
            when {
                loading -> item { SkeletonListPlaceholder(rows = 6) }
                errorMsg != null -> item { StateMessageCard("Error", errorMsg.orEmpty()) }
                else -> itemsIndexed(tracks, key = { idx, t -> "${t.id}_$idx" }) { idx, track ->
                    TrackRow(
                        track = track,
                        onClick = { onPlayTracks(tracks, idx, false) },
                        onMoreClick = { onTrackMore(track) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    var overview by remember { mutableStateOf<ArtistOverview?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(artist.id) {
        loading = true
        errorMsg = null
        container.repository.fetchArtistOverview(artist.id, artist.name)
            .onSuccess { overview = it }
            .onFailure { errorMsg = it.message ?: "Failed to load artist" }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(overview?.artist?.name ?: artist.name, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 120.dp)
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CoverArt(
                        url = overview?.artist?.coverUrl ?: artist.coverUrl,
                        contentDescription = artist.name,
                        size = 140.dp,
                        circular = true
                    )
                    BidiText(text = overview?.artist?.name ?: artist.name, style = MaterialTheme.typography.headlineSmall)
                    val topTracks = overview?.topTracks.orEmpty()
                    if (topTracks.isNotEmpty()) {
                        Button(onClick = { onPlayTracks(topTracks, 0, false) }) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.size(4.dp))
                            Text("Play Top Tracks")
                        }
                    }
                }
            }
            when {
                loading -> item { SkeletonListPlaceholder(rows = 6) }
                errorMsg != null -> item { StateMessageCard("Error", errorMsg.orEmpty()) }
                else -> {
                    val ov = overview ?: return@LazyColumn
                    if (ov.topTracks.isNotEmpty()) {
                        item {
                            Text("Popular", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
                        }
                        itemsIndexed(ov.topTracks, key = { i, t -> "top_${t.id}_$i" }) { idx, track ->
                            TrackRow(
                                track = track,
                                onClick = { onPlayTracks(ov.topTracks, idx, false) },
                                onMoreClick = { onTrackMore(track) }
                            )
                        }
                    }
                    if (ov.albums.isNotEmpty()) {
                        item {
                            Text("Albums", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(ov.albums, key = { it.id }) { al ->
                                    MediaShelfCard(
                                        card = HomeCard(al.id, "album", al.name, al.releaseDate, al.coverUrl, "ALBUM"),
                                        onClick = { onOpenAlbum(al) }
                                    )
                                }
                            }
                        }
                    }
                    if (ov.relatedArtists.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(8.dp))
                            Text("Fans also like", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(ov.relatedArtists, key = { it.id }) { rel ->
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
