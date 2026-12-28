package io.redpotify.app.ui.components

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.data.lyrics.LrclibClient
import io.redpotify.app.data.youtube.YouTubeAuthHelper
import io.redpotify.app.domain.model.AppSettings
import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.player.PlayerController
import io.redpotify.app.player.RepeatMode
import io.redpotify.app.ui.theme.BidiText
import io.redpotify.app.ui.theme.BidiUtils
import io.redpotify.app.ui.theme.ObsidianBg
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val paletteColorCache = ConcurrentHashMap<String, Color>()

@Composable
fun rememberCoverAccentColor(coverUrl: String?, fallback: Color = Color(0xFF561015)): Color {
    val context = LocalContext.current
    var target by remember(coverUrl) { mutableStateOf(coverUrl?.let { paletteColorCache[it] } ?: fallback) }

    LaunchedEffect(coverUrl) {
        if (coverUrl.isNullOrBlank()) {
            target = fallback
            return@LaunchedEffect
        }
        paletteColorCache[coverUrl]?.let {
            target = it
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.IO) {
            runCatching {
                val loader = ImageLoader(context)
                val req = ImageRequest.Builder(context)
                    .data(coverUrl)
                    .allowHardware(false)
                    .size(96)
                    .build()
                val res = loader.execute(req)
                val bmp = res.image?.toBitmap() ?: return@runCatching null
                val pal = Palette.from(bmp).generate()
                val rgb = pal.getDarkVibrantColor(
                    pal.getVibrantColor(
                        pal.getDarkMutedColor(pal.getDominantColor(0xFF561015.toInt()))
                    )
                )
                Color(rgb)
            }.getOrNull()
        }
        if (extracted != null) {
            paletteColorCache[coverUrl] = extracted
            target = extracted
        }
    }

    val animated by animateColorAsState(targetValue = target, animationSpec = tween(420), label = "coverAccent")
    return animated
}

/**
 * 100% opaque Spotify-style flush MiniPlayer bar.
 * Docks with zero vertical gap directly onto RedpotifyBottomBar on main tabs,
 * and extends seamlessly into navigationBarsPadding() on detail screens.
 */
@Composable
fun MiniPlayerBar(
    container: AppContainer,
    onOpenFullPlayer: () -> Unit,
    onOpenYouTubeLogin: () -> Unit,
    dockedToBottom: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = container.playerController
    val state by controller.uiState.collectAsState()
    val posMs by controller.positionMs.collectAsState()
    val track = state.currentTrack ?: return
    val accent = rememberCoverAccentColor(track.coverUrl, fallback = Color(0xFF421114))
    // 100% opaque blended surface (never translucent/bleed-through)
    val solidSurface = lerp(Color(0xFF1A1A20), accent, 0.44f)
    val progress = if (state.durationMs > 0L) (posMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val needsYtAuth = YouTubeAuthHelper.isSignInRequiredError(state.errorMessage)
    val barShape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 0.dp, bottomEnd = 0.dp)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 8.dp, shape = barShape, clip = false)
            .clip(barShape)
            .clickable(onClick = onOpenFullPlayer)
            .pointerInput(track.id) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, delta -> dragAccum += delta },
                    onDragEnd = {
                        if (dragAccum < -90f) controller.skipNext()
                        else if (dragAccum > 90f) controller.skipPrevious()
                        dragAccum = 0f
                    }
                )
            },
        color = solidSurface,
        shape = barShape
    ) {
        Column(
            modifier = if (dockedToBottom) Modifier.navigationBarsPadding() else Modifier
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CoverArt(url = track.coverUrl, contentDescription = track.name, size = 44.dp, cornerRadius = 7.dp)
                Column(Modifier.weight(1f)) {
                    BidiText(
                        text = track.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        fillWidth = true
                    )
                    val subtitle = when {
                        state.errorMessage != null -> state.errorMessage!!
                        state.isLoading -> "Loading audio…"
                        else -> track.artistDisplay
                    }
                    BidiText(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.errorMessage != null) Color(0xFFFFB4AB) else Color.White.copy(alpha = 0.78f),
                        fillWidth = true
                    )
                }
                if (needsYtAuth) {
                    Surface(
                        color = RedpotifyCrimson,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(onClick = onOpenYouTubeLogin)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Login, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Text("YouTube", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    IconButton(
                        onClick = {
                            val nextLike = !track.isLiked
                            scope.launch {
                                container.repository.toggleLikeTrack(track, nextLike)
                                    .onSuccess { controller.updateCurrentTrackLiked(track.id, nextLike) }
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "Like sync failed", Toast.LENGTH_SHORT).show()
                                    }
                            }
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Like",
                            tint = if (track.isLiked) RedpotifyCrimson else Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (state.isLoading || state.isBuffering) {
                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                    }
                } else {
                    IconButton(onClick = { controller.togglePlayPause() }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = RedpotifyCrimson,
                trackColor = Color.White.copy(alpha = 0.2f)
            )
        }
    }
}

/**
 * 100% SOLID OPAQUE Spotify-grade Full-Screen Player Overlay.
 * Never transparent: backed by an opaque Obsidian Surface and alpha=1.0 cover-blended gradient.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerOverlay(
    container: AppContainer,
    onClose: () -> Unit,
    onOpenAddToPlaylist: (SpotifyTrack) -> Unit,
    onDownloadTrack: (SpotifyTrack) -> Unit,
    onOpenYouTubeLogin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = container.playerController
    val state by controller.uiState.collectAsState()
    val posMs by controller.positionMs.collectAsState()
    val track = state.currentTrack ?: return
    val accent = rememberCoverAccentColor(track.coverUrl, fallback = Color(0xFF561015))

    // 100% opaque gradient colors derived via lerp (every stop has alpha = 1.0f!)
    val topColor = lerp(ObsidianBg, accent, 0.62f)
    val midColor = lerp(ObsidianBg, accent, 0.24f)

    var showLyrics by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showWrongSong by remember { mutableStateOf(false) }
    var showEqSleep by remember { mutableStateOf(false) }

    val durationMs = state.durationMs.coerceAtLeast(track.durationMs).coerceAtLeast(1L)
    var draggingSlider by remember { mutableStateOf(false) }
    var sliderValue by remember { mutableFloatStateOf(0f) }
    val displayPosMs = if (draggingSlider) (sliderValue * durationMs).toLong() else posMs
    var verticalDragAccum by remember { mutableFloatStateOf(0f) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = ObsidianBg
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to topColor,
                        0.48f to midColor,
                        1.0f to ObsidianBg
                    )
                )
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Drag handle & Top bar (swipe down to minimize)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragStart = { verticalDragAccum = 0f },
                                onVerticalDrag = { _, dragAmount -> verticalDragAccum += dragAmount },
                                onDragEnd = {
                                    if (verticalDragAccum > 120f) onClose()
                                    verticalDragAccum = 0f
                                }
                            )
                        },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp, bottom = 2.dp)
                            .width(38.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.28f))
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Minimize",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = if (state.isOfflinePlayback) "PLAYING OFFLINE" else "PLAYING FROM REDPOTIFY",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White.copy(alpha = 0.72f)
                            )
                            state.matchedSourceLabel?.let { label ->
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.56f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(onClick = { showWrongSong = true }) {
                            Icon(
                                Icons.Rounded.FindReplace,
                                contentDescription = stringResource(R.string.wrong_song),
                                tint = Color.White
                            )
                        }
                    }
                }

                if (showLyrics) {
                    LyricsPanel(
                        lyrics = state.lyrics,
                        loading = state.lyricsLoading,
                        positionMs = posMs,
                        onSeek = { controller.seekTo(it) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                    )
                } else {
                    // Iconic Spotify-style crisp rounded Cover Art with soft shadow
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .pointerInput(track.id) {
                                detectHorizontalDragGestures(
                                    onDragStart = { verticalDragAccum = 0f },
                                    onHorizontalDrag = { _, delta -> verticalDragAccum += delta },
                                    onDragEnd = {
                                        if (verticalDragAccum < -110f) controller.skipNext()
                                        else if (verticalDragAccum > 110f) controller.skipPrevious()
                                        verticalDragAccum = 0f
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = track.coverUrl,
                            contentDescription = track.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth(0.92f)
                                .aspectRatio(1f)
                                .shadow(elevation = 22.dp, shape = RoundedCornerShape(14.dp), clip = false)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF1C1C22))
                        )
                    }
                }

                // Track Info + Like + Add to Playlist
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        BidiText(
                            text = track.name,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            fillWidth = true
                        )
                        BidiText(
                            text = track.artistDisplay,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 1,
                            fillWidth = true
                        )
                    }
                    IconButton(onClick = { onOpenAddToPlaylist(track) }) {
                        Icon(
                            Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = "Add to playlist",
                            tint = Color.White.copy(alpha = 0.9f)
                        )
                    }
                    IconButton(
                        onClick = {
                            val nextLike = !track.isLiked
                            scope.launch {
                                container.repository.toggleLikeTrack(track, nextLike)
                                    .onSuccess { controller.updateCurrentTrackLiked(track.id, nextLike) }
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "Like sync failed", Toast.LENGTH_LONG).show()
                                    }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Like",
                            tint = if (track.isLiked) RedpotifyCrimson else Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                // Actionable Error Card (includes instant YouTube Sign-In CTA when bot-check hits!)
                state.errorMessage?.let { err ->
                    val needsYtAuth = YouTubeAuthHelper.isSignInRequiredError(err)
                    Surface(
                        color = Color(0xFF2B1215),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = err,
                                color = Color(0xFFFFB4AB),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (needsYtAuth) {
                                    Button(
                                        onClick = {
                                            onClose()
                                            onOpenYouTubeLogin()
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = RedpotifyCrimson, contentColor = Color.White),
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Login, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.youtube_signin_cta), maxLines = 1)
                                    }
                                }
                                TextButton(onClick = { controller.retryCurrent(forceRefreshStream = true) }) {
                                    Text(stringResource(R.string.retry), color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                state.lastSkippedCategory?.let { cat ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "SponsorBlock skipped $cat",
                            color = Color.White.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.labelSmall
                        )
                        TextButton(onClick = { controller.undoSponsorSkip() }) {
                            Text("Undo", color = RedpotifyCrimson)
                        }
                    }
                }

                // Sleek Spotify-style Seekbar
                Column(Modifier.fillMaxWidth()) {
                    Slider(
                        value = if (draggingSlider) sliderValue else (posMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f),
                        onValueChange = {
                            draggingSlider = true
                            sliderValue = it
                        },
                        onValueChangeFinished = {
                            draggingSlider = false
                            controller.seekTo((sliderValue * durationMs).toLong())
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(alpha = 0.24f)
                        )
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            BidiUtils.formatDurationMs(displayPosMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.7f)
                        )
                        Text(
                            BidiUtils.formatDurationMs(durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.7f)
                        )
                    }
                }

                // Flagship Transport Controls (Iconic White Hero Play Button + Crimson Active States)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(onClick = { controller.toggleShuffle() }) {
                            Icon(
                                Icons.Rounded.Shuffle,
                                contentDescription = "Shuffle",
                                tint = if (state.queue.shuffleEnabled) RedpotifyCrimson else Color.White.copy(alpha = 0.76f)
                            )
                        }
                        if (state.queue.shuffleEnabled) {
                            Box(Modifier.size(4.dp).clip(CircleShape).background(RedpotifyCrimson))
                        }
                    }
                    IconButton(onClick = { controller.skipPrevious() }) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .shadow(10.dp, CircleShape)
                            .clip(CircleShape)
                            .background(Color.White)
                            .clickable { controller.togglePlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (state.isLoading || state.isBuffering) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.8.dp, color = ObsidianBg)
                        } else {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = ObsidianBg,
                                modifier = Modifier.size(38.dp)
                            )
                        }
                    }
                    IconButton(onClick = { controller.skipNext() }) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(onClick = { controller.cycleRepeatMode() }) {
                            val icon = if (state.queue.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
                            val tint = if (state.queue.repeatMode != RepeatMode.OFF) RedpotifyCrimson else Color.White.copy(alpha = 0.76f)
                            Icon(icon, contentDescription = "Repeat", tint = tint)
                        }
                        if (state.queue.repeatMode != RepeatMode.OFF) {
                            Box(Modifier.size(4.dp).clip(CircleShape).background(RedpotifyCrimson))
                        }
                    }
                }

                // Bottom utility bar: Lyrics, EQ/Sleep, Download, Queue
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showLyrics = !showLyrics }) {
                        Icon(
                            Icons.Rounded.Lyrics,
                            contentDescription = stringResource(R.string.lyrics),
                            tint = if (showLyrics) RedpotifyCrimson else Color.White.copy(alpha = 0.82f)
                        )
                    }
                    IconButton(onClick = { showEqSleep = true }) {
                        Icon(
                            Icons.Rounded.Equalizer,
                            contentDescription = "Equalizer & Sleep timer",
                            tint = if (state.sleepTimerRemainingMs > 0L) RedpotifyCrimson else Color.White.copy(alpha = 0.82f)
                        )
                    }
                    IconButton(onClick = { onDownloadTrack(track) }) {
                        Icon(Icons.Rounded.Download, contentDescription = "Download offline", tint = Color.White.copy(alpha = 0.82f))
                    }
                    IconButton(onClick = { showQueue = true }) {
                        Icon(
                            Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = stringResource(R.string.queue),
                            tint = Color.White.copy(alpha = 0.82f)
                        )
                    }
                }

                // Spotify-style Inline Tappable Lyrics Preview Card below controls
                if (!showLyrics && (state.lyrics != null || state.lyricsLoading)) {
                    val lyricsCardBg = lerp(Color(0xFF1A1A22), accent, 0.55f)
                    Surface(
                        color = lyricsCardBg,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { showLyrics = true }
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.lyrics),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = "EXPAND",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White.copy(alpha = 0.72f)
                                )
                            }
                            if (state.lyricsLoading) {
                                Text("Loading lyrics…", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
                            } else {
                                val lyricsData = state.lyrics
                                val previewText = when {
                                    lyricsData == null -> ""
                                    lyricsData.synced && lyricsData.lines.isNotEmpty() -> {
                                        val idx = LrclibClient.findActiveLineIndex(lyricsData.lines, posMs).coerceAtLeast(0)
                                        lyricsData.lines.drop(idx).take(3).joinToString("\n") { it.text.ifBlank { "♪" } }
                                    }
                                    !lyricsData.plainLyrics.isNullOrBlank() -> {
                                        lyricsData.plainLyrics.lineSequence().filter { it.isNotBlank() }.take(3).joinToString("\n")
                                    }
                                    else -> ""
                                }
                                if (previewText.isNotBlank()) {
                                    BidiText(
                                        text = previewText,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                        maxLines = 4,
                                        fillWidth = true
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showQueue) {
        ModalBottomSheet(onDismissRequest = { showQueue = false }) {
            QueueSheetContent(controller = controller, onClose = { showQueue = false })
        }
    }
    if (showWrongSong) {
        ModalBottomSheet(onDismissRequest = { showWrongSong = false }) {
            WrongSongPickerSheet(
                container = container,
                track = track,
                onPick = { cand ->
                    controller.applyManualMatchOverride(track, cand)
                    showWrongSong = false
                    Toast.makeText(context, "Saved match: ${cand.title}", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }
    if (showEqSleep) {
        ModalBottomSheet(onDismissRequest = { showEqSleep = false }) {
            EqualizerAndSleepSheet(container = container)
        }
    }
}

@Composable
private fun LyricsPanel(
    lyrics: io.redpotify.app.domain.model.LyricsData?,
    loading: Boolean,
    positionMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF14141A))
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        when {
            loading -> CircularProgressIndicator(color = RedpotifyCrimson)
            lyrics == null -> Text("No lyrics found on LRCLIB for this track.", color = Color.White.copy(alpha = 0.7f))
            lyrics.synced && lyrics.lines.isNotEmpty() -> {
                val activeIdx = LrclibClient.findActiveLineIndex(lyrics.lines, positionMs)
                LaunchedEffect(activeIdx) {
                    if (activeIdx >= 0) {
                        runCatching { listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0)) }
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(lyrics.lines) { idx, line ->
                        val isActive = idx == activeIdx
                        BidiText(
                            text = line.text.ifBlank { "♪" },
                            style = if (isActive) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                            color = if (isActive) Color.White else Color.White.copy(alpha = 0.45f),
                            maxLines = 4,
                            fillWidth = true,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSeek(line.timeMs) }
                                .padding(vertical = 4.dp, horizontal = 6.dp)
                        )
                    }
                }
            }
            !lyrics.plainLyrics.isNullOrBlank() -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item {
                        BidiText(
                            text = lyrics.plainLyrics,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.9f),
                            maxLines = 500,
                            fillWidth = true
                        )
                    }
                }
            }
            else -> Text("Lyrics unavailable.", color = Color.White.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun QueueSheetContent(
    controller: PlayerController,
    onClose: () -> Unit
) {
    val state by controller.uiState.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp)
    ) {
        Text(
            text = "${stringResource(R.string.queue)} (${state.queue.tracks.size})",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().height(380.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            itemsIndexed(state.queue.tracks, key = { i, t -> "q_${t.id}_$i" }) { idx, track ->
                val isCurrent = idx == state.queue.currentIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            controller.jumpToQueueIndex(idx)
                            onClose()
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CoverArt(url = track.coverUrl, contentDescription = track.name, size = 44.dp)
                    Column(Modifier.weight(1f)) {
                        BidiText(
                            text = track.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isCurrent) RedpotifyCrimson else MaterialTheme.colorScheme.onSurface,
                            fillWidth = true
                        )
                        BidiText(
                            text = track.artistDisplay,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fillWidth = true
                        )
                    }
                    IconButton(onClick = { controller.removeFromQueue(idx) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove")
                    }
                }
            }
        }
    }
}

@Composable
fun WrongSongPickerSheet(
    container: AppContainer,
    track: SpotifyTrack,
    onPick: (AudioCandidate) -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by remember(track.id) { mutableStateOf("${track.artistDisplay} ${track.name}") }
    var candidates by remember { mutableStateOf<List<AudioCandidate>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    fun runSearch(q: String) {
        scope.launch {
            loading = true
            candidates = if (q == "${track.artistDisplay} ${track.name}") {
                container.audioExtractor.searchCandidates(track)
            } else {
                container.audioExtractor.searchManualCandidates(q)
            }
            loading = false
        }
    }

    LaunchedEffect(track.id) { runSearch(query) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Pick the right YouTube match (saved permanently)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier.weight(1f),
                label = { Text("Search YouTube") }
            )
            IconButton(onClick = { runSearch(query) }) {
                Icon(Icons.Rounded.Search, contentDescription = "Search")
            }
        }
        if (loading) {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = RedpotifyCrimson)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(320.dp)) {
                items(candidates, key = { it.videoId }) { cand ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(cand) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CoverArt(url = cand.thumbnailUrl, contentDescription = cand.title, size = 48.dp)
                        Column(Modifier.weight(1f)) {
                            BidiText(text = cand.title, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                            Text(
                                "${cand.uploader} • ${BidiUtils.formatDurationMs(cand.durationSecs * 1000L)} • ${cand.provider}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EqualizerAndSleepSheet(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settingsFlow.collectAsState(initial = AppSettings())
    val playerState by container.playerController.uiState.collectAsState()
    val bands = remember(settings.equalizerBandLevelsMb) { container.playerController.audioEffects.getBands() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Equalizer, contentDescription = null, tint = RedpotifyCrimson)
                Text("Equalizer", style = MaterialTheme.typography.titleMedium)
            }
            Switch(
                checked = settings.equalizerEnabled,
                onCheckedChange = { enabled ->
                    scope.launch { container.settingsRepository.update { it.copy(equalizerEnabled = enabled) } }
                }
            )
        }

        bands.forEach { band ->
            val currentVal = settings.equalizerBandLevelsMb.getOrNull(band.index) ?: band.levelMb
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (band.centerFreqHz >= 1000) "${band.centerFreqHz / 1000}kHz" else "${band.centerFreqHz}Hz",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.width(48.dp)
                )
                Slider(
                    value = currentVal.toFloat(),
                    onValueChange = { v ->
                        val lvl = v.toInt()
                        container.playerController.audioEffects.setBandLevel(band.index, lvl)
                        scope.launch {
                            container.settingsRepository.update { s ->
                                val list = s.equalizerBandLevelsMb.toMutableList()
                                while (list.size <= band.index) list.add(0)
                                list[band.index] = lvl
                                s.copy(equalizerBandLevelsMb = list)
                            }
                        }
                    },
                    valueRange = band.minMb.toFloat()..band.maxMb.toFloat(),
                    enabled = settings.equalizerEnabled,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = RedpotifyCrimson)
            Text(
                text = if (playerState.sleepTimerRemainingMs > 0L) {
                    "Sleep Timer (${BidiUtils.formatDurationMs(playerState.sleepTimerRemainingMs)})"
                } else {
                    "Sleep Timer"
                },
                style = MaterialTheme.typography.titleMedium
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(0 to "Off", 15 to "15m", 30 to "30m", 60 to "60m").forEach { (mins, label) ->
                FilterChip(
                    selected = (mins == 0 && playerState.sleepTimerRemainingMs == 0L),
                    onClick = { container.playerController.setSleepTimer(mins) },
                    label = { Text(label) }
                )
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
fun TrackContextSheetContent(
    track: SpotifyTrack,
    userPlaylists: List<SpotifyPlaylist>,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onToggleLike: () -> Unit,
    onAddToPlaylist: (SpotifyPlaylist) -> Unit,
    onDownload: () -> Unit,
    onWrongSong: () -> Unit
) {
    var pickingPlaylist by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CoverArt(url = track.coverUrl, contentDescription = track.name, size = 50.dp)
            Column(Modifier.weight(1f)) {
                BidiText(text = track.name, style = MaterialTheme.typography.titleMedium, fillWidth = true)
                BidiText(
                    text = track.artistDisplay,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fillWidth = true
                )
            }
        }
        Spacer(Modifier.height(6.dp))

        if (pickingPlaylist) {
            Text("Choose a playlist", style = MaterialTheme.typography.titleSmall)
            if (userPlaylists.isEmpty()) {
                Text(
                    "No editable playlists found.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(220.dp)) {
                    items(userPlaylists, key = { it.id }) { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onAddToPlaylist(pl) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CoverArt(url = pl.coverUrl, contentDescription = pl.name, size = 40.dp)
                            BidiText(text = pl.name, style = MaterialTheme.typography.titleSmall, fillWidth = true)
                        }
                    }
                }
            }
        } else {
            ContextActionRow(Icons.Rounded.QueuePlayNext, "Play Next", onPlayNext)
            ContextActionRow(Icons.AutoMirrored.Rounded.QueueMusic, "Add to Queue", onAddToQueue)
            ContextActionRow(
                if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (track.isLiked) "Remove from Liked Songs" else "Add to Liked Songs",
                onToggleLike
            )
            ContextActionRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to Playlist") { pickingPlaylist = true }
            ContextActionRow(Icons.Rounded.Download, "Download Offline", onDownload)
            ContextActionRow(Icons.Rounded.FindReplace, stringResource(R.string.wrong_song), onWrongSong)
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun ContextActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
