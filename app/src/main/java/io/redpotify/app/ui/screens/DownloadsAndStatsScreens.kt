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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.data.export.PlaylistTransferManager
import io.redpotify.app.data.repository.ListeningStatsSummary
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.CoverArt
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.components.TrackRow
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onPlayOfflineTrack: (SpotifyTrack, List<SpotifyTrack>) -> Unit
) {
    val scope = rememberCoroutineScope()
    val downloads by container.repository.downloadsFlow.collectAsState(initial = emptyList())
    val json = remember { Json { ignoreUnknownKeys = true } }

    val completedTracks = remember(downloads) {
        downloads.filter { it.status == "COMPLETED" }.map { dl ->
            SpotifyTrack(
                id = dl.spotifyId,
                name = dl.title,
                artists = runCatching { json.decodeFromString<List<String>>(dl.artistsJson) }.getOrDefault(emptyList()),
                albumName = dl.albumName,
                durationMs = dl.durationMs,
                coverUrl = dl.coverUrl
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        if (downloads.isEmpty()) {
            StateMessageCard(
                title = "No offline downloads yet",
                subtitle = "Tap Download on any song or in the player to save it for instant offline listening.",
                modifier = Modifier.padding(padding)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(downloads, key = { it.spotifyId }) { dl ->
                    val artists = runCatching { json.decodeFromString<List<String>>(dl.artistsJson) }.getOrDefault(emptyList())
                    val track = SpotifyTrack(
                        id = dl.spotifyId,
                        name = dl.title,
                        artists = artists,
                        albumName = dl.albumName,
                        durationMs = dl.durationMs,
                        coverUrl = dl.coverUrl
                    )
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = dl.status == "COMPLETED") {
                                    onPlayOfflineTrack(track, completedTracks)
                                }
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CoverArt(url = dl.coverUrl, contentDescription = dl.title, size = 48.dp)
                                Column(Modifier.weight(1f)) {
                                    BidiText(text = dl.title, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                                    Text(
                                        "${track.artistDisplay} • ${dl.status} ${if (dl.sizeBytes > 0) "• ${dl.sizeBytes / 1024} KB" else ""}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (dl.status == "FAILED") {
                                    IconButton(onClick = { container.downloadManager.enqueue(track) }) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "Retry")
                                    }
                                }
                                IconButton(onClick = { scope.launch { container.downloadManager.delete(dl.spotifyId) } }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete")
                                }
                            }
                            if (dl.status == "DOWNLOADING") {
                                LinearProgressIndicator(
                                    progress = { (dl.progressPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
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
fun StatsAndTransferScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onPlayTrack: (SpotifyTrack, List<SpotifyTrack>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stats by remember { mutableStateOf<ListeningStatsSummary?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var showExportDialog by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        stats = container.repository.getListeningStats()
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import Playlist (JSON / M3U)") },
            text = {
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    label = { Text("Paste JSON or M3U content") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val parsed = PlaylistTransferManager.importFromText(importText)
                    if (parsed.isFailure) {
                        Toast.makeText(context, parsed.exceptionOrNull()?.message ?: "Invalid format", Toast.LENGTH_LONG).show()
                        return@TextButton
                    }
                    val pl = parsed.getOrThrow()
                    showImportDialog = false
                    importText = ""
                    scope.launch {
                        container.repository.createPlaylist(pl.name, pl.description)
                            .onSuccess { created ->
                                container.repository.apiClient.addTracksToPlaylist(
                                    container.repository.requireValidSession().getOrThrow().accessToken,
                                    created.id,
                                    pl.tracks.map { it.id }
                                ).onSuccess {
                                    Toast.makeText(context, "Imported '${created.name}' (${pl.tracks.size} tracks)", Toast.LENGTH_LONG).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Failed adding imported tracks", Toast.LENGTH_LONG).show()
                                }
                            }
                            .onFailure { err ->
                                Toast.makeText(context, err.message ?: "Sign in to Spotify to import playlist", Toast.LENGTH_LONG).show()
                            }
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("Cancel") } }
        )
    }

    showExportDialog?.let { exported ->
        AlertDialog(
            onDismissRequest = { showExportDialog = null },
            title = { Text("Exported Listening History (M3U)") },
            text = {
                OutlinedTextField(
                    value = exported,
                    onValueChange = {},
                    readOnly = true,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Redpotify Playlist", exported))
                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    showExportDialog = null
                }) { Text("Copy") }
            },
            dismissButton = { TextButton(onClick = { showExportDialog = null }) { Text("Close") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Listening Stats & Playlists") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showImportDialog = true }) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = "Import playlist")
                    }
                    IconButton(onClick = {
                        val tracks = stats?.topTracks?.map { it.first }.orEmpty()
                        showExportDialog = PlaylistTransferManager.exportToM3u("Redpotify Top Tracks", tracks)
                    }) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = "Export top tracks")
                    }
                }
            )
        }
    ) { padding ->
        val s = stats
        if (s == null || s.totalPlays == 0) {
            StateMessageCard(
                title = "No listening stats yet",
                subtitle = "Play tracks in Redpotify to track your top artists, top songs, and listening time locally.",
                modifier = Modifier.padding(padding)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Card(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("${s.totalPlays}", style = MaterialTheme.typography.headlineMedium, color = RedpotifyCrimson)
                                Text("Total plays", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Card(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text("${s.totalListenMinutes}m", style = MaterialTheme.typography.headlineMedium, color = RedpotifyCrimson)
                                Text("Listening time", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                if (s.topArtists.isNotEmpty()) {
                    item { Text("Top Artists", style = MaterialTheme.typography.titleMedium) }
                    val maxPlays = s.topArtists.maxOf { it.totalPlays }.coerceAtLeast(1)
                    items(s.topArtists) { artist ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BidiText(text = artist.primaryArtist, style = MaterialTheme.typography.bodyMedium)
                                Text("${artist.totalPlays} plays", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LinearProgressIndicator(
                                progress = { artist.totalPlays.toFloat() / maxPlays.toFloat() },
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                color = RedpotifyCrimson
                            )
                        }
                    }
                }

                if (s.topTracks.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(4.dp))
                        Text("Top Tracks", style = MaterialTheme.typography.titleMedium)
                    }
                    val trackList = s.topTracks.map { it.first }
                    items(s.topTracks, key = { "stat_${it.first.id}" }) { (track, _) ->
                        TrackRow(track = track, onClick = { onPlayTrack(track, trackList) })
                    }
                }
            }
        }
    }
}
