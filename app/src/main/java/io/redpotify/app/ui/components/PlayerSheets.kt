package io.redpotify.app.ui.components

import android.graphics.drawable.BitmapDrawable
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
fun rememberCoverAccentColor(coverUrl: String?, fallback: Color = Color(0xFF42080B)): Color {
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
                        pal.getDarkMutedColor(pal.getDominantColor(0xFF42080B.toInt()))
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

    val animated by animateColorAsState(targetValue = target, animationSpec = tween(450), label = "coverAccent")
    return animated
}

@Composable
fun MiniPlayerBar(
    controller: PlayerController,
    onOpenFullPlayer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by controller.uiState.collectAsState()
    val posMs by controller.positionMs.collectAsState()
    val track = state.currentTrack ?: return
    val accent = rememberCoverAccentColor(track.coverUrl, fallback = Color(0xFF281214))
    val progress = if (state.durationMs > 0L) (posMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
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
        color = accent.copy(alpha = 0.85f),
        tonalElevation = 6.dp
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CoverArt(url = track.coverUrl, contentDescription = track.name, size = 44.dp)
                Column(Modifier.weight(1f)) {
                    BidiText(
                        text = track.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        fillWidth = true
                    )
                    BidiText(
                        text = state.errorMessage ?: track.artistDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.78f),
                        fillWidth = true
                    )
                }
                if (state.isLoading || state.isBuffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                } else {
                    IconButton(onClick = { controller.togglePlayPause() }, modifier = Modifier.size(38.dp)) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White
                        )
                    }
                }
                IconButton(onClick = { controller.skipNext() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White)
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.5.dp),
                color = RedpotifyCrimson,
                trackColor = Color.White.copy(alpha = 0.2f)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerOverlay(
    container: AppContainer,
    onClose: () -> Unit,
    onOpenAddToPlaylist: (SpotifyTrack) -> Unit,
    onDownloadTrack: (SpotifyTrack) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = container.playerController
    val state by controller.uiState.collectAsState()
    val posMs by controller.positionMs.collectAsState()
    val track = state.currentTrack ?: return
    val accent = rememberCoverAccentColor(track.coverUrl, fallback = Color(0xFF42080B))

    var showLyrics by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showWrongSong by remember { mutableStateOf(false) }
    var showEqSleep by remember { mutableStateOf(false) }

    val durationMs = state.durationMs.coerceAtLeast(track.durationMs).coerceAtLeast(1L)
    var draggingSlider by remember { mutableStateOf(false) }
    var sliderValue by remember { mutableFloatStateOf(0f) }
    val displayPosMs = if (draggingSlider) (sliderValue * durationMs).toLong() else posMs

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(accent.copy(alpha = 0.92f), ObsidianBg, ObsidianBg)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Minimize", tint = Color.White, modifier = Modifier.size(30.dp))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.isOfflinePlayback) "OFFLINE" else "PLAYING FROM REDPOTIFY",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                    state.matchedSourceLabel?.let { label ->
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.55f),
                            maxLines = 1
                        )
                    }
                }
                IconButton(onClick = { showWrongSong = true }) {
                    Icon(Icons.Rounded.FindReplace, contentDescription = stringResource(R.string.wrong_song), tint = Color.White)
                }
            }

            if (showLyrics) {
                // Synced / Plain LRCLIB Lyrics panel
                LyricsPanel(
                    lyrics = state.lyrics,
                    loading = state.lyricsLoading,
                    positionMs = posMs,
                    onSeek = { controller.seekTo(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 8.dp)
                )
            } else {
                // Album Art
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = track.coverUrl,
                        contentDescription = track.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth(0.88f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                    )
                }
            }

            // Track Info + Like + Add to Playlist
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    BidiText(
                        text = track.name,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        maxLines = 1,
                        fillWidth = true
                    )
                    BidiText(
                        text = track.artistDisplay,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        fillWidth = true
                    )
                }
                IconButton(onClick = { onOpenAddToPlaylist(track) }) {
                    Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Add to playlist", tint = Color.White)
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
                        tint = if (track.isLiked) RedpotifyCrimson else Color.White
                    )
                }
            }

            // Error or SponsorBlock skip banner
            state.errorMessage?.let { err ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(err, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { controller.retryCurrent(forceRefreshStream = true) }) {
                        Text(stringResource(R.string.retry), color = Color.White)
                    }
                }
            }
            state.lastSkippedCategory?.let { cat ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("SponsorBlock skipped $cat", color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = { controller.undoSponsorSkip() }) {
                        Text("Undo", color = RedpotifyCrimson)
                    }
                }
            }

            // Seekbar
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
                        activeTrackColor = RedpotifyCrimson,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                    )
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(BidiUtils.formatDurationMs(displayPosMs), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
                    Text(BidiUtils.formatDurationMs(durationMs), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f))
                }
            }

            // Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { controller.toggleShuffle() }) {
                    Icon(
                        Icons.Rounded.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (state.queue.shuffleEnabled) RedpotifyCrimson else Color.White.copy(alpha = 0.7f)
                    )
                }
                IconButton(onClick = { controller.skipPrevious() }) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .background(RedpotifyCrimson)
                        .clickable { controller.togglePlayPause() },
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isLoading || state.isBuffering) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp, color = Color.White)
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                }
                IconButton(onClick = { controller.skipNext() }) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                IconButton(onClick = { controller.cycleRepeatMode() }) {
                    val icon = if (state.queue.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
                    val tint = if (state.queue.repeatMode != RepeatMode.OFF) RedpotifyCrimson else Color.White.copy(alpha = 0.7f)
                    Icon(icon, contentDescription = "Repeat", tint = tint)
                }
            }

            // Bottom utility bar: Lyrics, EQ/Sleep, Download, Queue
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { showLyrics = !showLyrics }) {
                    Icon(
                        Icons.Rounded.Lyrics,
                        contentDescription = stringResource(R.string.lyrics),
                        tint = if (showLyrics) RedpotifyCrimson else Color.White.copy(alpha = 0.8f)
                    )
                }
                IconButton(onClick = { showEqSleep = true }) {
                    Icon(
                        Icons.Rounded.Equalizer,
                        contentDescription = "Equalizer & Sleep timer",
                        tint = if (state.sleepTimerRemainingMs > 0L) RedpotifyCrimson else Color.White.copy(alpha = 0.8f)
                    )
                }
                IconButton(onClick = { onDownloadTrack(track) }) {
                    Icon(Icons.Rounded.Download, contentDescription = "Download offline", tint = Color.White.copy(alpha = 0.8f))
                }
                IconButton(onClick = { showQueue = true }) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = stringResource(R.string.queue), tint = Color.White.copy(alpha = 0.8f))
                }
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
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = 0.35f))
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
                    modifier = Modifier.size(width = 48.dp, height = 18.dp)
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                BidiText(text = track.artistDisplay, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fillWidth = true)
            }
        }
        Spacer(Modifier.height(6.dp))

        if (pickingPlaylist) {
            Text("Choose a playlist", style = MaterialTheme.typography.titleSmall)
            if (userPlaylists.isEmpty()) {
                Text("No editable playlists found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
