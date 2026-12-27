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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.CoverArt
import io.redpotify.app.ui.components.SkeletonListPlaceholder
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.components.TrackRow
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch

private enum class LibraryFilter { ALL, PLAYLISTS, DOWNLOADS, HISTORY }

@Composable
fun LibraryScreen(
    container: AppContainer,
    onOpenLogin: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenStats: () -> Unit,
    onPlayTrack: (SpotifyTrack, List<SpotifyTrack>) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by container.repository.sessionFlow.collectAsState()
    val downloads by container.repository.downloadsFlow.collectAsState(initial = emptyList())
    val recentHistory by container.repository.recentHistoryFlow.collectAsState(initial = emptyList())

    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var playlists by remember { mutableStateOf<List<SpotifyPlaylist>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var newPlaylistDesc by remember { mutableStateOf("") }

    fun loadPlaylists() {
        if (session == null) return
        scope.launch {
            loading = true
            errorMsg = null
            container.repository.fetchUserPlaylists()
                .onSuccess { playlists = it }
                .onFailure { errorMsg = it.message ?: "Failed to load playlists" }
            loading = false
        }
    }

    LaunchedEffect(session?.accessToken) {
        loadPlaylists()
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Create Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        label = { Text("Playlist name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newPlaylistDesc,
                        onValueChange = { newPlaylistDesc = it },
                        label = { Text("Description (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newPlaylistName.isNotBlank(),
                    onClick = {
                        val name = newPlaylistName.trim()
                        val desc = newPlaylistDesc.trim()
                        showCreateDialog = false
                        newPlaylistName = ""
                        newPlaylistDesc = ""
                        scope.launch {
                            container.repository.createPlaylist(name, desc)
                                .onSuccess { created ->
                                    playlists = listOf(created) + playlists
                                    Toast.makeText(context, "Created '${created.name}'", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Create playlist failed", Toast.LENGTH_LONG).show()
                                }
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 120.dp)
    ) {
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    FilterChip(
                        selected = filter == LibraryFilter.ALL,
                        onClick = { filter = LibraryFilter.ALL },
                        label = { Text("All") }
                    )
                }
                item {
                    FilterChip(
                        selected = filter == LibraryFilter.PLAYLISTS,
                        onClick = { filter = LibraryFilter.PLAYLISTS },
                        label = { Text("Playlists") }
                    )
                }
                item {
                    FilterChip(
                        selected = filter == LibraryFilter.DOWNLOADS,
                        onClick = { filter = LibraryFilter.DOWNLOADS },
                        label = { Text("Downloads (${downloads.count { it.status == "COMPLETED" }})") }
                    )
                }
                item {
                    FilterChip(
                        selected = filter == LibraryFilter.HISTORY,
                        onClick = { filter = LibraryFilter.HISTORY },
                        label = { Text("History") }
                    )
                }
                if (session != null) {
                    item {
                        FilterChip(
                            selected = false,
                            onClick = { showCreateDialog = true },
                            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("New Playlist") }
                        )
                    }
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = onOpenStats,
                        leadingIcon = { Icon(Icons.Rounded.Insights, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Stats") }
                    )
                }
            }
        }

        if (session == null && (filter == LibraryFilter.ALL || filter == LibraryFilter.PLAYLISTS)) {
            item {
                StateMessageCard(
                    title = "Connect your Spotify account",
                    subtitle = "Sign in via isolated WebView or sp_dc cookie to browse your playlists, Liked Songs, and personalized mixes.",
                    actionLabel = stringResource(R.string.sign_in),
                    onAction = onOpenLogin
                )
            }
        }

        if (filter == LibraryFilter.ALL || filter == LibraryFilter.PLAYLISTS) {
            if (session != null) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenLikedSongs)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    Brush.linearGradient(listOf(RedpotifyCrimson, Color(0xFF42080B)))
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.liked_songs), style = MaterialTheme.typography.titleMedium)
                            Text("Pinned playlist", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenDownloads)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.DownloadDone, contentDescription = null, tint = RedpotifyCrimson)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.downloads_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${downloads.count { it.status == "COMPLETED" }} offline tracks",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (loading && playlists.isEmpty()) {
                item { SkeletonListPlaceholder(rows = 5) }
            } else if (errorMsg != null && playlists.isEmpty()) {
                item {
                    StateMessageCard(
                        title = "Couldn't load playlists",
                        subtitle = errorMsg.orEmpty(),
                        actionLabel = stringResource(R.string.retry),
                        onAction = { loadPlaylists() }
                    )
                }
            } else {
                items(playlists, key = { it.id }) { pl ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPlaylist(pl) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CoverArt(url = pl.coverUrl, contentDescription = pl.name, size = 54.dp)
                        Column(Modifier.weight(1f)) {
                            BidiText(text = pl.name, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                            Text(
                                "${pl.owner} • ${pl.trackCount} tracks",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        if (filter == LibraryFilter.DOWNLOADS) {
            item {
                StateMessageCard(
                    title = stringResource(R.string.downloads_title),
                    subtitle = "${downloads.count { it.status == "COMPLETED" }} offline tracks saved on device.",
                    actionLabel = "Manage Downloads",
                    onAction = onOpenDownloads
                )
            }
        }

        if (filter == LibraryFilter.HISTORY) {
            if (recentHistory.isEmpty()) {
                item {
                    StateMessageCard(
                        title = "No local history yet",
                        subtitle = "Songs you play in Redpotify appear here and personalize your Home feed."
                    )
                }
            } else {
                items(recentHistory, key = { "hist_${it.id}" }) { track ->
                    TrackRow(
                        track = track,
                        onClick = { onPlayTrack(track, recentHistory) },
                        onMoreClick = { onTrackMore(track) }
                    )
                }
            }
        }
    }
}
