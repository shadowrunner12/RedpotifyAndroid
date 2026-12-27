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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.Piano
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.data.spotify.SearchCatalogResults
import io.redpotify.app.domain.model.HomeCard
import io.redpotify.app.domain.model.SpotifyAlbum
import io.redpotify.app.domain.model.SpotifyArtist
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.MediaShelfCard
import io.redpotify.app.ui.components.SkeletonListPlaceholder
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.components.TrackRow
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch

data class DiscoverGenre(
    val id: String,
    val titleEn: String,
    val titleFa: String,
    val subtitleEn: String,
    val subtitleFa: String,
    val query: String,
    val group: String, // "genres", "moods", "regional"
    val startColor: Color,
    val endColor: Color,
    val icon: ImageVector
) {
    fun localizedTitle(isFa: Boolean): String = if (isFa) titleFa else titleEn
    fun localizedSubtitle(isFa: Boolean): String = if (isFa) subtitleFa else subtitleEn
}

// Curated Spotify-style rich palette with ZERO green tones (crimson, burgundy, indigo, amber, violet, slate, rose, steel)
val DISCOVER_GENRES: List<DiscoverGenre> = listOf(
    DiscoverGenre(
        id = "persian",
        titleEn = "Persian & Iranian",
        titleFa = "موسیقی فارسی",
        subtitleEn = "Persian Pop, Rap & Traditional",
        subtitleFa = "پاپ، رپ و سنتی ایرانی",
        query = "Persian Top Hits Iran",
        group = "regional",
        startColor = Color(0xFFD91E36),
        endColor = Color(0xFF7A0C1D),
        icon = Icons.Rounded.Public
    ),
    DiscoverGenre(
        id = "pop",
        titleEn = "Pop",
        titleFa = "پاپ جهانی",
        subtitleEn = "Chart-toppers & radio hits",
        subtitleFa = "برترین آهنگ‌های پاپ روز",
        query = "Pop Hits 2026",
        group = "genres",
        startColor = Color(0xFFC2185B),
        endColor = Color(0xFF6A0F3B),
        icon = Icons.Rounded.AutoAwesome
    ),
    DiscoverGenre(
        id = "hiphop",
        titleEn = "Hip-Hop & Rap",
        titleFa = "هیپ‌هاپ و رپ",
        subtitleEn = "RapCaviar, trap & boom bap",
        subtitleFa = "رپ، ترپ و بیت‌های برتر",
        query = "Hip Hop Rap Hits",
        group = "genres",
        startColor = Color(0xFFD84315),
        endColor = Color(0xFF78220A),
        icon = Icons.Rounded.GraphicEq
    ),
    DiscoverGenre(
        id = "electronic",
        titleEn = "Electronic & Dance",
        titleFa = "الکترونیک و دنس",
        subtitleEn = "House, techno & synthwave",
        subtitleFa = "هاوس، تکنو و سینث‌ویو",
        query = "Electronic Dance EDM Hits",
        group = "genres",
        startColor = Color(0xFF283593),
        endColor = Color(0xFF121858),
        icon = Icons.Rounded.Bolt
    ),
    DiscoverGenre(
        id = "rock",
        titleEn = "Rock",
        titleFa = "راک",
        subtitleEn = "Classic, alt & modern rock",
        subtitleFa = "کلاسیک، آلترناتیو و مدرن",
        query = "Rock Classics Modern Rock",
        group = "genres",
        startColor = Color(0xFFB71C1C),
        endColor = Color(0xFF4E0A0A),
        icon = Icons.Rounded.Album
    ),
    DiscoverGenre(
        id = "chill",
        titleEn = "Chill & Lo-Fi",
        titleFa = "آرامش و لوفای",
        subtitleEn = "Relaxing beats & ambient",
        subtitleFa = "بیت‌های آرام و مطالعه",
        query = "Lofi Chill Beats Relax",
        group = "moods",
        startColor = Color(0xFF4527A0),
        endColor = Color(0xFF1E104E),
        icon = Icons.Rounded.Headphones
    ),
    DiscoverGenre(
        id = "indie",
        titleEn = "Indie & Alternative",
        titleFa = "ایندی و آلترناتیو",
        subtitleEn = "Fresh indie gems & dream pop",
        subtitleFa = "آثار مستقل و دریم پاپ",
        query = "Indie Alternative Hits",
        group = "genres",
        startColor = Color(0xFFAD1457),
        endColor = Color(0xFF560A2C),
        icon = Icons.Rounded.Explore
    ),
    DiscoverGenre(
        id = "rnb",
        titleEn = "R&B & Soul",
        titleFa = "آر اند بی و سول",
        subtitleEn = "Smooth grooves & modern soul",
        subtitleFa = "ریتم‌های نرم و سول",
        query = "R&B Soul Vibes",
        group = "genres",
        startColor = Color(0xFF6A1B9A),
        endColor = Color(0xFF330C4D),
        icon = Icons.Rounded.Favorite
    ),
    DiscoverGenre(
        id = "late_night",
        titleEn = "Late Night Drive",
        titleFa = "رانندگی شبانه",
        subtitleEn = "Dark synth & midnight vibes",
        subtitleFa = "فضای شبانه و ریتم عمیق",
        query = "Night Drive Dark Synth",
        group = "moods",
        startColor = Color(0xFF1E3A5F),
        endColor = Color(0xFF0C1A2D),
        icon = Icons.Rounded.Nightlight
    ),
    DiscoverGenre(
        id = "workout",
        titleEn = "Workout & Gym",
        titleFa = "ورزش و تمرین",
        subtitleEn = "High-energy motivation",
        subtitleFa = "انرژی بالا و انگیزشی",
        query = "Workout Gym Motivation Hits",
        group = "moods",
        startColor = Color(0xFFE65100),
        endColor = Color(0xFF7B2800),
        icon = Icons.Rounded.FitnessCenter
    ),
    DiscoverGenre(
        id = "focus",
        titleEn = "Deep Focus",
        titleFa = "تمرکز عمیق",
        subtitleEn = "Instrumental flow for work",
        subtitleFa = "بی‌کلام برای کار و کدنویسی",
        query = "Deep Focus Instrumental Piano",
        group = "moods",
        startColor = Color(0xFF37474F),
        endColor = Color(0xFF1A2327),
        icon = Icons.Rounded.Piano
    ),
    DiscoverGenre(
        id = "metal",
        titleEn = "Metal",
        titleFa = "متال",
        subtitleEn = "Heavy riffs & modern metal",
        subtitleFa = "هوی متال و ریف‌های سنگین",
        query = "Heavy Metal Classics Modern",
        group = "genres",
        startColor = Color(0xFF4A151B),
        endColor = Color(0xFF1C0609),
        icon = Icons.Rounded.MusicNote
    ),
    DiscoverGenre(
        id = "jazz",
        titleEn = "Jazz",
        titleFa = "جز",
        subtitleEn = "Coffeehouse & timeless jazz",
        subtitleFa = "جز کلاسیک و کافه‌ای",
        query = "Jazz Classics Smooth Jazz",
        group = "genres",
        startColor = Color(0xFF8D5524),
        endColor = Color(0xFF42240C),
        icon = Icons.Rounded.QueueMusic
    ),
    DiscoverGenre(
        id = "classical",
        titleEn = "Classical & Cinema",
        titleFa = "کلاسیک و موسیقی فیلم",
        subtitleEn = "Orchestral & iconic scores",
        subtitleFa = "ارکسترال و ساندترک فیلم",
        query = "Classical Essentials Film Scores",
        group = "genres",
        startColor = Color(0xFF5D4037),
        endColor = Color(0xFF2B1C18),
        icon = Icons.Rounded.LibraryMusic
    ),
    DiscoverGenre(
        id = "party",
        titleEn = "Party & Club",
        titleFa = "مهمانی و کلاب",
        subtitleEn = "Upbeat anthems all night",
        subtitleFa = "آهنگ‌های پرانرژی مهمانی",
        query = "Party Hits Club Dance",
        group = "moods",
        startColor = Color(0xFF9C1B4E),
        endColor = Color(0xFF4A0A26),
        icon = Icons.Rounded.Celebration
    ),
    DiscoverGenre(
        id = "throwbacks",
        titleEn = "Throwbacks",
        titleFa = "خاطره‌انگیز و قدیمی",
        subtitleEn = "80s, 90s & 2000s icons",
        subtitleFa = "بهترین‌های دهه ۸۰، ۹۰ و ۲۰۰۰",
        query = "All Out 2000s 90s Throwbacks",
        group = "moods",
        startColor = Color(0xFF7B1FA2),
        endColor = Color(0xFF380D4F),
        icon = Icons.Rounded.History
    ),
    DiscoverGenre(
        id = "middle_east",
        titleEn = "Middle East & Turkish",
        titleFa = "خاورمیانه و ترکی",
        subtitleEn = "Turkish pop, Arabic & fusion",
        subtitleFa = "پاپ ترکی، عربی و تلفیقی",
        query = "Turkish Pop Arabic Hits",
        group = "regional",
        startColor = Color(0xFFC62828),
        endColor = Color(0xFF5E1010),
        icon = Icons.Rounded.WbSunny
    ),
    DiscoverGenre(
        id = "acoustic",
        titleEn = "Acoustic & Unplugged",
        titleFa = "آکوستیک",
        subtitleEn = "Stripped-back vocals & guitar",
        subtitleFa = "گیتار و اجرای زنده آرام",
        query = "Acoustic Chill Unplugged",
        group = "moods",
        startColor = Color(0xFF3949AB),
        endColor = Color(0xFF1A2256),
        icon = Icons.Rounded.MusicNote
    )
)

@Composable
fun DiscoverScreen(
    container: AppContainer,
    onOpenLogin: () -> Unit,
    onOpenGenre: (DiscoverGenre) -> Unit
) {
    val session by container.repository.sessionFlow.collectAsState()
    val isFa = LocalLocale.current.language == "fa"
    var selectedGroup by rememberSaveable { mutableStateOf("all") }

    val groups = remember(isFa) {
        listOf(
            "all" to if (isFa) "همه" else "All",
            "genres" to if (isFa) "سبک‌ها" else "Genres",
            "moods" to if (isFa) "حال‌وهوا" else "Moods",
            "regional" to if (isFa) "منطقه‌ای" else "Regional"
        )
    }

    val filtered = remember(selectedGroup) {
        if (selectedGroup == "all") DISCOVER_GENRES
        else DISCOVER_GENRES.filter { it.group == selectedGroup }
    }

    if (session == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            StateMessageCard(
                title = if (isFa) "کشف سبک‌های موسیقی" else "Discover Genres & Moods",
                subtitle = if (isFa) {
                    "برای مرور سبک‌ها، پلی‌لیست‌های برگزیده و آهنگ‌های روز وارد حساب اسپاتیفای شوید."
                } else {
                    "Sign in with your Spotify account to explore curated genres, moods, and playlists."
                },
                actionLabel = stringResource(R.string.sign_in),
                onAction = onOpenLogin
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 148.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (isFa) "کشف و سبک‌ها" else "Explore Genres",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isFa) "سبک یا حال‌وهوای دلخواهت رو انتخاب کن" else "Pick a genre or mood to start listening",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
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

        items(filtered.chunked(2)) { pair ->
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
                if (pair.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun GenreTileCard(
    genre: DiscoverGenre,
    isFa: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(104.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(genre.startColor, genre.endColor)))
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        // Decorative tilted translucent emblem in the bottom-end corner (Spotify browse card style)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 12.dp, y = 12.dp)
                .size(56.dp)
                .rotate(22f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = genre.icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.82f),
                modifier = Modifier.size(30.dp)
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(0.84f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = genre.localizedTitle(isFa),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = genre.localizedSubtitle(isFa),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenreDetailScreen(
    container: AppContainer,
    genre: DiscoverGenre,
    onBack: () -> Unit,
    onPlayTracks: (List<SpotifyTrack>, Int, Boolean) -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit,
    onTrackMore: (SpotifyTrack) -> Unit
) {
    val scope = rememberCoroutineScope()
    val isFa = LocalLocale.current.language == "fa"
    val playerState by container.playerController.uiState.collectAsState()
    var results by remember(genre.id) { mutableStateOf<SearchCatalogResults?>(null) }
    var loading by remember(genre.id) { mutableStateOf(true) }
    var refreshing by remember(genre.id) { mutableStateOf(false) }
    var errorMsg by remember(genre.id) { mutableStateOf<String?>(null) }

    fun loadGenre() {
        scope.launch {
            val cached = container.repository.loadCachedGenreCatalog(genre.id)
            if (cached != null) {
                results = cached
                loading = false
                refreshing = true
            } else {
                loading = true
            }
            errorMsg = null
            container.repository.search(genre.query)
                .onSuccess { fresh ->
                    results = fresh
                    container.repository.saveCachedGenreCatalog(genre.id, fresh)
                }
                .onFailure { err ->
                    if (results == null) errorMsg = err.message ?: "Failed to load genre"
                }
            loading = false
            refreshing = false
        }
    }

    LaunchedEffect(genre.id) { loadGenre() }

    val surfaceBg = MaterialTheme.colorScheme.background
    val heroTop = remember(genre.startColor, surfaceBg) { lerp(surfaceBg, genre.startColor, 0.85f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(surfaceBg)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 160.dp)
        ) {
            // Full-bleed solid gradient hero header
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(heroTop, lerp(surfaceBg, genre.endColor, 0.55f), surfaceBg)
                            )
                        )
                        .padding(top = 42.dp, start = 16.dp, end = 16.dp, bottom = 18.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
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
                            Icon(
                                imageVector = genre.icon,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = genre.localizedTitle(isFa),
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = genre.localizedSubtitle(isFa),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.82f)
                        )
                        val tracks = results?.tracks.orEmpty()
                        if (tracks.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = RedpotifyCrimson,
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(CircleShape)
                                        .clickable { onPlayTracks(tracks, 0, false) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Rounded.PlayArrow,
                                            contentDescription = "Play",
                                            tint = Color.White,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable { onPlayTracks(tracks, 0, true) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Text(if (isFa) "پخش تصادفی" else "Shuffle", style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (refreshing) {
                item {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = RedpotifyCrimson
                    )
                }
            }

            when {
                loading -> item { SkeletonListPlaceholder(rows = 7) }
                errorMsg != null && results == null -> item {
                    StateMessageCard(
                        title = "Couldn't load ${genre.localizedTitle(isFa)}",
                        subtitle = errorMsg.orEmpty(),
                        actionLabel = stringResource(R.string.retry),
                        onAction = { loadGenre() }
                    )
                }
                else -> {
                    val data = results ?: SearchCatalogResults()

                    if (data.playlists.isNotEmpty()) {
                        item {
                            Text(
                                text = if (isFa) "پلی‌لیست‌های برگزیده" else "Featured Playlists",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(data.playlists.take(12), key = { "gpl_${it.id}" }) { pl ->
                                    MediaShelfCard(
                                        card = HomeCard(pl.id, "playlist", pl.name, pl.description.ifBlank { "By ${pl.owner}" }, pl.coverUrl),
                                        onClick = { onOpenPlaylist(pl) }
                                    )
                                }
                            }
                        }
                    }

                    if (data.tracks.isNotEmpty()) {
                        item {
                            Text(
                                text = if (isFa) "آهنگ‌های برتر" else "Popular Tracks",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)
                            )
                        }
                        itemsIndexed(data.tracks, key = { idx, t -> "gtr_${t.id}_$idx" }) { idx, track ->
                            val isCurrent = playerState.currentTrack?.id == track.id
                            TrackRow(
                                track = track,
                                isPlaying = isCurrent,
                                isLoading = isCurrent && (playerState.isLoading || playerState.isBuffering),
                                trackNumber = idx + 1,
                                onClick = { onPlayTracks(data.tracks, idx, false) },
                                onMoreClick = { onTrackMore(track) }
                            )
                        }
                    }

                    if (data.albums.isNotEmpty()) {
                        item {
                            Text(
                                text = if (isFa) "آلبوم‌ها" else "Top Albums",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(data.albums.take(10), key = { "gal_${it.id}" }) { al ->
                                    MediaShelfCard(
                                        card = HomeCard(al.id, "album", al.name, al.artist, al.coverUrl, "ALBUM"),
                                        onClick = { onOpenAlbum(al) }
                                    )
                                }
                            }
                        }
                    }

                    if (data.artists.isNotEmpty()) {
                        item {
                            Text(
                                text = if (isFa) "هنرمندان" else "Artists in this Genre",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(data.artists.take(10), key = { "gar_${it.id}" }) { ar ->
                                    MediaShelfCard(
                                        card = HomeCard(ar.id, "artist", ar.name, "Artist", ar.coverUrl),
                                        onClick = { onOpenArtist(ar) }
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
