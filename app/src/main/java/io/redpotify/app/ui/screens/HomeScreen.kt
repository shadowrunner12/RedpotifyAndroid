package io.redpotify.app.ui.screens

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
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.domain.model.HomeCard
import io.redpotify.app.domain.model.HomeSection
import io.redpotify.app.domain.model.SpotifyAlbum
import io.redpotify.app.domain.model.SpotifyArtist
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.CoverArt
import io.redpotify.app.ui.components.MediaShelfCard
import io.redpotify.app.ui.components.SkeletonListPlaceholder
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.util.Locale

private val HOME_FILTERS = listOf("all", "music", "mixes", "albums", "artists", "radio")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    container: AppContainer,
    onOpenLogin: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onPlayTrack: (SpotifyTrack) -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit
) {
    val scope = rememberCoroutineScope()
    val session by container.repository.sessionFlow.collectAsState()
    val localRecent by container.repository.recentHistoryFlow.collectAsState(initial = emptyList())

    var sections by remember { mutableStateOf<List<HomeSection>>(emptyList()) }
    var selectedCategory by rememberSaveable { mutableStateOf("all") }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var rotationSeed by rememberSaveable { mutableIntStateOf(0) }

    fun refresh(isPull: Boolean) {
        if (session == null) return
        scope.launch {
            if (isPull) {
                refreshing = true
                rotationSeed++
            } else {
                loading = sections.isEmpty()
            }
            errorMsg = null
            container.repository.refreshHomeFeed(rotationSeed = rotationSeed)
                .onSuccess { fresh -> sections = fresh }
                .onFailure { err -> errorMsg = err.message ?: "Failed to refresh Home" }
            loading = false
            refreshing = false
        }
    }

    // Instant offline start from Room cache, then live refresh in background
    LaunchedEffect(session?.accessToken) {
        val cached = container.repository.loadCachedHome()
        if (cached.isNotEmpty() && sections.isEmpty()) {
            sections = cached
        }
        if (session != null) {
            refresh(isPull = false)
        }
    }

    val filteredSections = remember(sections, selectedCategory) {
        if (selectedCategory == "all") sections
        else sections.filter { it.category.equals(selectedCategory, ignoreCase = true) }
            .ifEmpty { sections }
    }

    val greeting = remember {
        val hour = LocalTime.now().hour
        val isFa = Locale.getDefault().language == "fa"
        when {
            hour in 5..11 -> if (isFa) "صبح بخیر" else "Good morning"
            hour in 12..17 -> if (isFa) "عصر بخیر" else "Good afternoon"
            else -> if (isFa) "شب بخیر" else "Good evening"
        }
    }

    if (session == null && sections.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            StateMessageCard(
                title = "Welcome to Redpotify",
                subtitle = "Sign in with your Spotify account (no Premium needed) to load your real Home feed, Daily Mixes, playlists, and Liked Songs.",
                actionLabel = stringResource(R.string.sign_in),
                onAction = onOpenLogin
            )
        }
        return
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { refresh(isPull = true) },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 124.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Greeting + Filter Chips
            item {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        text = session?.displayName?.let { "$greeting, $it" } ?: greeting,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(HOME_FILTERS) { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                label = { Text(cat.replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }
                }
            }

            // Quick-access 2-column grid (Liked Songs + local recent plays)
            item {
                val quickItems = buildList {
                    if (session != null) {
                        add(Triple("liked", stringResource(R.string.liked_songs), null as String?))
                    }
                    localRecent.take(5).forEach { t ->
                        add(Triple("track:${t.id}", t.name, t.coverUrl))
                    }
                }
                if (quickItems.isNotEmpty()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        quickItems.chunked(2).forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                row.forEach { (key, title, cover) ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(54.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                if (key == "liked") {
                                                    onOpenLikedSongs()
                                                } else {
                                                    val id = key.removePrefix("track:")
                                                    localRecent.firstOrNull { it.id == id }?.let(onPlayTrack)
                                                }
                                            }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.padding(end = 8.dp)
                                        ) {
                                            if (key == "liked") {
                                                Box(
                                                    modifier = Modifier
                                                        .size(54.dp)
                                                        .background(
                                                            Brush.linearGradient(listOf(RedpotifyCrimson, Color(0xFF42080B)))
                                                        ),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                                                }
                                            } else {
                                                CoverArt(url = cover, contentDescription = title, size = 54.dp)
                                            }
                                            BidiText(
                                                text = title,
                                                style = MaterialTheme.typography.labelLarge,
                                                maxLines = 2,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                                if (row.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            // Offline / Refresh Error Banner (non-blocking if cached shelves exist)
            errorMsg?.let { err ->
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { refresh(isPull = false) }) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                    }
                }
            }

            if (loading && filteredSections.isEmpty()) {
                item { SkeletonListPlaceholder(rows = 6) }
            } else {
                items(filteredSections, key = { it.title }) { section ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            section.eyebrow?.let { eye ->
                                Text(
                                    text = eye,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = section.title,
                                style = MaterialTheme.typography.titleLarge
                            )
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(section.items, key = { "${section.title}_${it.kind}_${it.id}" }) { card ->
                                MediaShelfCard(
                                    card = card,
                                    onClick = {
                                        handleHomeCardClick(
                                            card = card,
                                            onPlayTrack = onPlayTrack,
                                            onOpenPlaylist = onOpenPlaylist,
                                            onOpenAlbum = onOpenAlbum,
                                            onOpenArtist = onOpenArtist
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun handleHomeCardClick(
    card: HomeCard,
    onPlayTrack: (SpotifyTrack) -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit
) {
    when (card.kind) {
        "track" -> onPlayTrack(
            SpotifyTrack(
                id = card.id,
                name = card.title,
                artists = card.subtitle.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                albumName = card.albumName.orEmpty(),
                durationMs = card.durationMs ?: 0L,
                coverUrl = card.coverUrl
            )
        )
        "playlist" -> onOpenPlaylist(
            SpotifyPlaylist(
                id = card.id,
                name = card.title,
                description = card.subtitle,
                coverUrl = card.coverUrl
            )
        )
        "album" -> onOpenAlbum(
            SpotifyAlbum(
                id = card.id,
                name = card.title,
                artist = card.subtitle,
                coverUrl = card.coverUrl
            )
        )
        "artist" -> onOpenArtist(
            SpotifyArtist(
                id = card.id,
                name = card.title,
                coverUrl = card.coverUrl
            )
        )
    }
}
