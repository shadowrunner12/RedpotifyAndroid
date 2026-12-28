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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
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
import io.redpotify.app.ui.components.SkeletonShelfPlaceholder
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalTime

private val HOME_FILTERS = listOf("all", "music", "mixes", "playlists", "albums", "artists", "radio")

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
    val isFa = LocalLocale.current.language == "fa"

    var sections by remember { mutableStateOf<List<HomeSection>>(emptyList()) }
    var cachedPlaylists by remember { mutableStateOf<List<SpotifyPlaylist>>(emptyList()) }
    var selectedCategory by rememberSaveable { mutableStateOf("all") }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var rotationSeed by rememberSaveable { mutableIntStateOf(0) }
    var activeRefreshJob by remember { mutableStateOf<Job?>(null) }
    val pullState = rememberPullToRefreshState()

    fun refresh(isPull: Boolean) {
        if (session == null) return
        if (isPull && refreshing) return
        activeRefreshJob?.cancel()
        val nextSeed = if (isPull) {
            rotationSeed = (rotationSeed + 1) and 0x7FFFFFFF
            rotationSeed
        } else {
            rotationSeed
        }
        activeRefreshJob = scope.launch {
            if (isPull) {
                refreshing = true
            } else {
                loading = sections.isEmpty()
            }
            errorMsg = null
            try {
                container.repository.refreshHomeFeed(rotationSeed = nextSeed)
                    .onSuccess { fresh ->
                        if (fresh.isNotEmpty()) sections = fresh
                    }
                    .onFailure { err ->
                        errorMsg = err.message ?: "Failed to refresh Home"
                    }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorMsg = t.message ?: "Failed to refresh Home"
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    // Instant offline start from Room cache, then live refresh in background (keyed on userId, not rotating token)
    LaunchedEffect(session?.userId, session != null) {
        val cachedHome = runCatching { container.repository.loadCachedHome() }.getOrDefault(emptyList())
        if (cachedHome.isNotEmpty() && sections.isEmpty()) {
            sections = cachedHome
        }
        val cachedPls = runCatching { container.repository.loadCachedPlaylists() }.getOrDefault(emptyList())
        if (cachedPls.isNotEmpty()) {
            cachedPlaylists = cachedPls
        }
        if (session != null) {
            refresh(isPull = false)
            if (cachedPls.isEmpty()) {
                runCatching { container.repository.fetchUserPlaylists().onSuccess { cachedPlaylists = it } }
            }
        }
    }

    val filteredSections = remember(sections, selectedCategory) {
        if (selectedCategory == "all") sections
        else sections.filter { it.category.equals(selectedCategory, ignoreCase = true) }
            .ifEmpty { sections }
    }

    val greeting = remember(isFa) {
        val hour = LocalTime.now().hour
        when {
            hour in 5..11 -> if (isFa) "صبح بخیر" else "Good morning"
            hour in 12..17 -> if (isFa) "عصر بخیر" else "Good afternoon"
            else -> if (isFa) "شب بخیر" else "Good evening"
        }
    }

    if (session == null && sections.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            StateMessageCard(
                title = if (isFa) "خوش آمدید به ردپاتیفای" else "Welcome to Redpotify",
                subtitle = if (isFa) {
                    "با حساب اسپاتیفای خود (بدون نیاز به پرمیوم) وارد شوید تا صفحه خانه، میکس‌ها و پلی‌لیست‌های شما بارگذاری شود."
                } else {
                    "Sign in with your Spotify account (no Premium needed) to load your real Home feed, Daily Mixes, playlists, and Liked Songs."
                },
                actionLabel = stringResource(R.string.sign_in),
                onAction = onOpenLogin
            )
        }
        return
    }

    val bg = MaterialTheme.colorScheme.background
    val ambientTop = lerp(bg, RedpotifyCrimson, 0.14f)

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { refresh(isPull = true) },
        state = pullState,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                color = RedpotifyCrimson
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTag = "home_pull_refresh" }
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0.0f to ambientTop, 0.24f to bg, 1.0f to bg)),
            contentPadding = PaddingValues(bottom = 148.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Greeting + Spotify-style Pill Filter Chips
            item {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        text = session?.displayName?.let { "$greeting, $it" } ?: greeting,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(HOME_FILTERS) { cat ->
                            val label = if (isFa) {
                                when (cat) {
                                    "all" -> "همه"
                                    "music" -> "موسیقی"
                                    "mixes" -> "میکس‌ها"
                                    "playlists" -> "پلی‌لیست‌ها"
                                    "albums" -> "آلبوم‌ها"
                                    "artists" -> "هنرمندان"
                                    "radio" -> "رادیو"
                                    else -> cat
                                }
                            } else {
                                cat.replaceFirstChar { it.uppercase() }
                            }
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                label = { Text(label, fontWeight = FontWeight.Medium) },
                                shape = RoundedCornerShape(50),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = RedpotifyCrimson,
                                    selectedLabelColor = Color.White
                                )
                            )
                        }
                    }
                }
            }

            // Iconic Spotify 2-column Quick-Access Grid (Liked Songs + recent playlists + recent plays, up to 6 tiles)
            item {
                val quickTiles = buildList<QuickAccessTile> {
                    if (session != null) {
                        add(QuickAccessTile("liked", stringResource(R.string.liked_songs), null, QuickTileType.LIKED))
                    }
                    cachedPlaylists.take(3).forEach { pl ->
                        add(QuickAccessTile("pl:${pl.id}", pl.name, pl.coverUrl, QuickTileType.PLAYLIST, playlist = pl))
                    }
                    localRecent.forEach { t ->
                        if (size < 6) {
                            add(QuickAccessTile("tr:${t.id}", t.name, t.coverUrl, QuickTileType.TRACK, track = t))
                        }
                    }
                    cachedPlaylists.drop(3).forEach { pl ->
                        if (size < 6) {
                            add(QuickAccessTile("pl:${pl.id}", pl.name, pl.coverUrl, QuickTileType.PLAYLIST, playlist = pl))
                        }
                    }
                }.take(6)

                if (quickTiles.isNotEmpty()) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        quickTiles.chunked(2).forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                row.forEach { tile ->
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(54.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                when (tile.type) {
                                                    QuickTileType.LIKED -> onOpenLikedSongs()
                                                    QuickTileType.PLAYLIST -> tile.playlist?.let(onOpenPlaylist)
                                                    QuickTileType.TRACK -> tile.track?.let(onPlayTrack)
                                                }
                                            }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.padding(end = 8.dp)
                                        ) {
                                            if (tile.type == QuickTileType.LIKED) {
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
                                                CoverArt(url = tile.coverUrl, contentDescription = tile.title, size = 54.dp, cornerRadius = 0.dp)
                                            }
                                            BidiText(
                                                text = tile.title,
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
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

            // Non-blocking refresh error banner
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
                item { SkeletonShelfPlaceholder(shelves = 3) }
            } else {
                itemsIndexed(filteredSections, key = { idx, sec -> "sec_${idx}_${sec.title}" }) { secIdx, section ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            section.eyebrow?.let { eye ->
                                Text(
                                    text = eye.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = section.title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(section.items, key = { idx, card -> "s${secIdx}_c${idx}_${card.kind}_${card.id}" }) { _, card ->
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

private enum class QuickTileType { LIKED, PLAYLIST, TRACK }

private data class QuickAccessTile(
    val key: String,
    val title: String,
    val coverUrl: String?,
    val type: QuickTileType,
    val playlist: SpotifyPlaylist? = null,
    val track: SpotifyTrack? = null
)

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
