package io.redpotify.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.data.spotify.SearchCatalogResults
import io.redpotify.app.domain.model.SpotifyAlbum
import io.redpotify.app.domain.model.SpotifyArtist
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.CoverArt
import io.redpotify.app.ui.components.SkeletonListPlaceholder
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.components.TrackRow
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.delay

private enum class SearchTab { ALL, TRACKS, PLAYLISTS, ALBUMS, ARTISTS }

@Composable
fun SearchScreen(
    container: AppContainer,
    onOpenLogin: () -> Unit,
    onOpenGenre: (DiscoverGenre) -> Unit,
    onPlayTrack: (SpotifyTrack, List<SpotifyTrack>) -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val session by container.repository.sessionFlow.collectAsState()
    val playerState by container.playerController.uiState.collectAsState()
    val isFa = LocalLocale.current.language == "fa"
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(SearchTab.ALL) }
    var results by remember { mutableStateOf(SearchCatalogResults()) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query, session?.accessToken) {
        val clean = query.trim()
        if (clean.length < 2 || session == null) {
            results = SearchCatalogResults()
            errorMsg = null
            loading = false
            return@LaunchedEffect
        }
        delay(350L)
        loading = true
        errorMsg = null
        container.repository.search(clean)
            .onSuccess { results = it }
            .onFailure { errorMsg = it.message ?: "Search failed" }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.nav_search),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp)
        )

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = {
                Text(if (isFa) "آهنگ، خواننده، آلبوم یا پلی‌لیست…" else "What do you want to listen to?")
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Clear, contentDescription = "Clear")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedBorderColor = RedpotifyCrimson,
                unfocusedBorderColor = Color.Transparent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
        )

        if (session == null) {
            StateMessageCard(
                title = "Sign in to search Spotify",
                subtitle = "Search tracks, albums, artists, and playlists directly from your Spotify catalog.",
                actionLabel = stringResource(R.string.sign_in),
                onAction = onOpenLogin
            )
            return
        }

        if (query.trim().length >= 2) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(SearchTab.entries) { t ->
                    FilterChip(
                        selected = tab == t,
                        onClick = { tab = t },
                        label = { Text(t.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        shape = RoundedCornerShape(50),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RedpotifyCrimson,
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }
        }

        when {
            loading -> SkeletonListPlaceholder(rows = 6)
            errorMsg != null -> StateMessageCard(
                title = "Search failed",
                subtitle = errorMsg.orEmpty()
            )
            query.trim().length < 2 -> {
                var selectedGroup by rememberSaveable { mutableStateOf("all") }
                val groups = remember(isFa) {
                    listOf(
                        "all" to if (isFa) "همه" else "All",
                        "genres" to if (isFa) "سبک‌ها" else "Genres",
                        "moods" to if (isFa) "حال‌وهوا" else "Moods",
                        "regional" to if (isFa) "منطقه‌ای" else "Regional"
                    )
                }
                val filteredGenres = remember(selectedGroup) {
                    if (selectedGroup == "all") DISCOVER_GENRES
                    else DISCOVER_GENRES.filter { it.group == selectedGroup }
                }

                // Spotify-style Browse All genre & mood grid directly inside Search
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 148.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Text(
                            text = if (isFa) "مرور سبک‌ها و حال‌وهوا" else "Browse all",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                    item {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(groups, key = { it.first }) { (key, label) ->
                                FilterChip(
                                    selected = selectedGroup == key,
                                    onClick = { selectedGroup = key },
                                    label = { Text(label) },
                                    shape = RoundedCornerShape(50),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = RedpotifyCrimson,
                                        selectedLabelColor = Color.White
                                    )
                                )
                            }
                        }
                    }
                    items(filteredGenres.chunked(2)) { pair ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            pair.forEach { genre ->
                                GenreTileCard(
                                    genre = genre,
                                    isFa = isFa,
                                    onClick = { onOpenGenre(genre) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 152.dp)
                ) {
                    if (tab == SearchTab.ALL || tab == SearchTab.TRACKS) {
                        if (results.tracks.isNotEmpty()) {
                            item {
                                Text(
                                    "Tracks",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                            items(results.tracks, key = { "tr_${it.id}" }) { track ->
                                val isCurrent = playerState.currentTrack?.id == track.id
                                TrackRow(
                                    track = track,
                                    isPlaying = isCurrent,
                                    isLoading = isCurrent && (playerState.isLoading || playerState.isBuffering),
                                    onClick = { onPlayTrack(track, results.tracks) },
                                    onMoreClick = { onTrackMore(track) }
                                )
                            }
                        }
                    }

                    if (tab == SearchTab.ALL || tab == SearchTab.ARTISTS) {
                        if (results.artists.isNotEmpty()) {
                            item {
                                Text(
                                    "Artists",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                            items(results.artists, key = { "ar_${it.id}" }) { artist ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenArtist(artist) }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CoverArt(url = artist.coverUrl, contentDescription = artist.name, size = 50.dp, circular = true)
                                    BidiText(text = artist.name, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                                }
                            }
                        }
                    }

                    if (tab == SearchTab.ALL || tab == SearchTab.ALBUMS) {
                        if (results.albums.isNotEmpty()) {
                            item {
                                Text(
                                    "Albums",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                            items(results.albums, key = { "al_${it.id}" }) { album ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenAlbum(album) }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CoverArt(url = album.coverUrl, contentDescription = album.name, size = 50.dp)
                                    Column(Modifier.weight(1f)) {
                                        BidiText(text = album.name, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                                        Text(
                                            "${album.artist} ${album.releaseDate}".trim(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (tab == SearchTab.ALL || tab == SearchTab.PLAYLISTS) {
                        if (results.playlists.isNotEmpty()) {
                            item {
                                Text(
                                    "Playlists",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                            items(results.playlists, key = { "pl_${it.id}" }) { pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenPlaylist(pl) }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CoverArt(url = pl.coverUrl, contentDescription = pl.name, size = 50.dp)
                                    Column(Modifier.weight(1f)) {
                                        BidiText(text = pl.name, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                                        Text(
                                            "By ${pl.owner}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
}
