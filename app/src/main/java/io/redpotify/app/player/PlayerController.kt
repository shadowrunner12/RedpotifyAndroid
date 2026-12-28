package io.redpotify.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import io.redpotify.app.core.network.NetworkFactory
import io.redpotify.app.core.network.NetworkMonitor
import io.redpotify.app.data.lyrics.LrclibClient
import io.redpotify.app.data.preferences.SettingsRepository
import io.redpotify.app.data.repository.RedpotifyRepository
import io.redpotify.app.data.sponsorblock.SponsorBlockClient
import io.redpotify.app.data.sponsorblock.SponsorBlockHandler
import io.redpotify.app.data.sponsorblock.SponsorSegment
import io.redpotify.app.data.youtube.AudioStreamOption
import io.redpotify.app.data.youtube.OkHttpDownloader
import io.redpotify.app.data.youtube.ResolvedAudioStreams
import io.redpotify.app.data.youtube.TrackMatcher
import io.redpotify.app.data.youtube.YouTubeAudioExtractor
import io.redpotify.app.data.youtube.YouTubePlaybackHttp
import io.redpotify.app.domain.model.AppSettings
import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.AudioQuality
import io.redpotify.app.domain.model.LyricsData
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class PlayerUiState(
    val currentTrack: SpotifyTrack? = null,
    val matchedVideoId: String? = null,
    val matchedSourceLabel: String? = null,
    val isOfflinePlayback: Boolean = false,
    val queue: QueueSnapshot = QueueSnapshot(),
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val lyrics: LyricsData? = null,
    val lyricsLoading: Boolean = false,
    val sponsorSegments: List<SponsorSegment> = emptyList(),
    val lastSkippedCategory: String? = null,
    val sleepTimerRemainingMs: Long = 0L,
    val isFullPlayerOpen: Boolean = false
)

@OptIn(UnstableApi::class)
class PlayerController(
    context: Context,
    private val networkFactory: NetworkFactory,
    private val networkMonitor: NetworkMonitor,
    private val settingsRepository: SettingsRepository,
    private val repository: RedpotifyRepository,
    private val extractor: YouTubeAudioExtractor,
    private val lrclibClient: LrclibClient,
    private val sponsorBlockClient: SponsorBlockClient
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queueManager = QueueManager()
    private val sponsorBlockHandler = SponsorBlockHandler()
    private val stateStore = PlaybackStateStore(appContext)
    val audioEffects = AudioEffectsManager()

    private val playGen = AtomicLong(0L)
    private var currentSettings = AppSettings()
    private var activeStreams: ResolvedAudioStreams? = null
    private var activeStreamOption: AudioStreamOption? = null
    private val failedUrls = mutableSetOf<String>()
    private var retried403ForTrackId: String? = null
    private var rotatedFamilyForTrackId: String? = null
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var autoplayInFlight = false
    private var wasPlayingBeforeDisconnect = false

    // Size-limited LRU streaming cache
    private val cacheDir = File(appContext.cacheDir, "media3_audio_cache")
    private val simpleCache: SimpleCache by lazy {
        SimpleCache(
            cacheDir,
            LeastRecentlyUsedCacheEvictor(512L * 1024L * 1024L),
            StandaloneDatabaseProvider(appContext)
        )
    }

    private fun buildProgressiveDataSourceFactory(): CacheDataSource.Factory {
        val upstream = OkHttpDataSource.Factory(
            YouTubePlaybackHttp.buildClient(
                networkFactory.audioClient(),
                rangeParameterEnabled = false,
                rnParameterEnabled = true
            )
        ).setUserAgent(OkHttpDownloader.USER_AGENT)
        return CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private fun buildDashDataSourceFactory(): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(
            YouTubePlaybackHttp.buildClient(
                networkFactory.audioClient(),
                rangeParameterEnabled = true,
                rnParameterEnabled = true
            )
        ).setUserAgent(OkHttpDownloader.USER_AGENT)

    private fun buildHlsDataSourceFactory(): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(
            YouTubePlaybackHttp.buildClient(
                networkFactory.audioClient(),
                rangeParameterEnabled = false,
                rnParameterEnabled = false
            )
        ).setUserAgent(OkHttpDownloader.USER_AGENT)

    private val localDataSourceFactory = DefaultDataSource.Factory(appContext)

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setMediaSourceFactory(DefaultMediaSourceFactory(localDataSourceFactory))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 60_000, 1_000, 2_500)
                .build()
        )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            /* handleAudioFocus = */ true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _bufferedPositionMs = MutableStateFlow(0L)
    val bufferedPositionMs: StateFlow<Long> = _bufferedPositionMs.asStateFlow()

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _uiState.update { it.copy(isPlaying = isPlaying) }
                if (isPlaying) {
                    ensureForegroundServiceStarted()
                    audioEffects.attach(
                        sessionId = exoPlayer.audioSessionId,
                        eqEnabled = currentSettings.equalizerEnabled,
                        savedLevelsMb = currentSettings.equalizerBandLevelsMb,
                        loudnessEnabled = currentSettings.loudnessNormalization
                    )
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                _uiState.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = if (dur > 0L) dur else it.durationMs
                    )
                }
                if (playbackState == Player.STATE_READY) {
                    _uiState.update { it.copy(isLoading = false, errorMessage = null) }
                }
                if (playbackState == Player.STATE_ENDED) {
                    handleTrackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(error)
            }
        })

        // Observe settings changes
        scope.launch {
            settingsRepository.settingsFlow.collect { s ->
                currentSettings = s
                sponsorBlockHandler.updateCategories(if (s.sponsorBlockEnabled) s.sponsorBlockCategories else emptySet())
                audioEffects.applySettings(s.equalizerEnabled, s.equalizerBandLevelsMb, s.loudnessNormalization)
            }
        }

        // Auto-resume playback after network switch (Wi-Fi <-> Mobile <-> VPN)
        scope.launch {
            networkMonitor.networkChangedEvents.collect { net ->
                if (!net.isConnected) {
                    if (exoPlayer.isPlaying && !_uiState.value.isOfflinePlayback) {
                        wasPlayingBeforeDisconnect = true
                    }
                } else {
                    networkFactory.resetConnections()
                    val st = _uiState.value
                    if (st.currentTrack != null && !st.isOfflinePlayback &&
                        (wasPlayingBeforeDisconnect || st.errorMessage != null || exoPlayer.playbackState == Player.STATE_IDLE)
                    ) {
                        wasPlayingBeforeDisconnect = false
                        retryCurrent(forceRefreshStream = true)
                    }
                }
            }
        }

        // Position ticker + SponsorBlock + optional crossfade + periodic state persistence
        scope.launch {
            var persistTicks = 0
            while (isActive) {
                if (exoPlayer.isPlaying) {
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val buf = exoPlayer.bufferedPosition.coerceAtLeast(pos)
                    val dur = exoPlayer.duration.coerceAtLeast(_uiState.value.durationMs)
                    _positionMs.value = pos
                    _bufferedPositionMs.value = buf

                    // SponsorBlock auto-skip
                    if (currentSettings.sponsorBlockEnabled) {
                        sponsorBlockHandler.checkPosition(pos)?.let { action ->
                            exoPlayer.seekTo(action.toPositionMs)
                            _positionMs.value = action.toPositionMs
                            _uiState.update { it.copy(lastSkippedCategory = action.segment.category) }
                        }
                    }

                    // Optional crossfade volume ramp near end of track
                    val cfMs = currentSettings.crossfadeSeconds * 1000L
                    if (cfMs > 0L && dur > cfMs * 2) {
                        val remaining = dur - pos
                        val targetVol = when {
                            remaining in 1..cfMs -> (remaining.toFloat() / cfMs.toFloat()).coerceIn(0.08f, 1f)
                            pos in 0..cfMs -> (pos.toFloat() / cfMs.toFloat()).coerceIn(0.2f, 1f)
                            else -> 1f
                        }
                        if (kotlin.math.abs(exoPlayer.volume - targetVol) > 0.04f) {
                            exoPlayer.volume = targetVol
                        }
                    } else if (exoPlayer.volume != 1f) {
                        exoPlayer.volume = 1f
                    }

                    persistTicks++
                    if (persistTicks >= 16) {
                        persistTicks = 0
                        launch(Dispatchers.IO) { stateStore.save(queueManager.snapshot(), pos) }
                    }
                    delay(250L)
                } else {
                    delay(600L)
                }
            }
        }

        // Restore last queue & track on startup (paused, ready to resume)
        scope.launch {
            val restored = withContext(Dispatchers.IO) { stateStore.load() } ?: return@launch
            queueManager.restore(restored.queue)
            val track = queueManager.currentTrack() ?: return@launch
            _uiState.update {
                it.copy(
                    currentTrack = track,
                    queue = queueManager.snapshot(),
                    durationMs = track.durationMs
                )
            }
            _positionMs.value = restored.positionMs
        }
    }

    private var mediaControllerFuture: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null

    private fun ensureForegroundServiceStarted() {
        runCatching {
            val intent = Intent(appContext, PlaybackService::class.java)
            appContext.startService(intent)
        }
        if (mediaControllerFuture == null) {
            runCatching {
                val token = androidx.media3.session.SessionToken(
                    appContext,
                    android.content.ComponentName(appContext, PlaybackService::class.java)
                )
                mediaControllerFuture = androidx.media3.session.MediaController.Builder(appContext, token)
                    .buildAsync()
            }
        }
    }

    fun playTracks(tracks: List<SpotifyTrack>, startIndex: Int = 0, shuffle: Boolean = false) {
        val target = queueManager.setQueue(tracks, startIndex, shuffle) ?: return
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
        loadAndPlayTrack(target, startPositionMs = 0L, autoPlay = true)
    }

    fun playSingle(track: SpotifyTrack) {
        playTracks(listOf(track), 0, false)
    }

    fun playNextInQueue(track: SpotifyTrack) {
        queueManager.playNext(track)
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
    }

    fun addToQueue(track: SpotifyTrack) {
        queueManager.addToEnd(listOf(track))
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
    }

    fun removeFromQueue(index: Int) {
        val wasCurrent = index == queueManager.snapshot().currentIndex
        queueManager.removeAt(index)
        val snap = queueManager.snapshot()
        _uiState.update { it.copy(queue = snap) }
        if (wasCurrent) {
            snap.currentTrack?.let { loadAndPlayTrack(it, 0L, autoPlay = exoPlayer.isPlaying) }
                ?: run { exoPlayer.stop(); _uiState.update { it.copy(currentTrack = null, isPlaying = false) } }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        queueManager.move(fromIndex, toIndex)
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
    }

    fun jumpToQueueIndex(index: Int) {
        val target = queueManager.jumpTo(index) ?: return
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
        loadAndPlayTrack(target, 0L, autoPlay = true)
    }

    fun togglePlayPause() {
        val track = _uiState.value.currentTrack ?: return
        if (exoPlayer.playbackState == Player.STATE_IDLE && !_uiState.value.isLoading) {
            loadAndPlayTrack(track, startPositionMs = _positionMs.value, autoPlay = true)
            return
        }
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        exoPlayer.seekTo(clamped)
        _positionMs.value = clamped
    }

    fun skipNext() {
        val next = queueManager.next(fromAutoEnd = false)
        if (next != null) {
            _uiState.update { it.copy(queue = queueManager.snapshot()) }
            loadAndPlayTrack(next, 0L, autoPlay = true)
        } else {
            triggerAutoplayRadio()
        }
    }

    fun skipPrevious() {
        if (exoPlayer.currentPosition > 3_500L) {
            seekTo(0L)
            return
        }
        val prev = queueManager.previous() ?: return
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
        loadAndPlayTrack(prev, 0L, autoPlay = true)
    }

    fun toggleShuffle() {
        val snap = queueManager.toggleShuffle()
        _uiState.update { it.copy(queue = snap) }
    }

    fun cycleRepeatMode() {
        queueManager.cycleRepeatMode()
        _uiState.update { it.copy(queue = queueManager.snapshot()) }
    }

    fun setFullPlayerOpen(open: Boolean) {
        _uiState.update { it.copy(isFullPlayerOpen = open) }
    }

    fun updateCurrentTrackLiked(trackId: String, liked: Boolean) {
        _uiState.update { st ->
            st.copy(
                currentTrack = st.currentTrack?.let { if (it.id == trackId) it.copy(isLiked = liked) else it }
            )
        }
    }

    fun undoSponsorSkip() {
        sponsorBlockHandler.undoLastSkip()?.let { pos ->
            seekTo(pos)
            _uiState.update { it.copy(lastSkippedCategory = null) }
        }
    }

    fun setSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _uiState.update { it.copy(sleepTimerRemainingMs = 0L) }
            return
        }
        val endMs = System.currentTimeMillis() + minutes * 60_000L
        sleepTimerJob = scope.launch {
            while (isActive) {
                val rem = (endMs - System.currentTimeMillis()).coerceAtLeast(0L)
                _uiState.update { it.copy(sleepTimerRemainingMs = rem) }
                if (rem <= 0L) {
                    exoPlayer.pause()
                    break
                }
                delay(1000L)
            }
        }
    }

    /** Applies a permanent manual YouTube match override ("Wrong song?" picker) and replays immediately. */
    fun applyManualMatchOverride(track: SpotifyTrack, candidate: AudioCandidate) {
        scope.launch {
            repository.saveTrackMatch(track.id, candidate, isManual = true)
            extractor.invalidateStream(candidate.videoId)
            if (_uiState.value.currentTrack?.id == track.id) {
                loadAndPlayTrack(track, startPositionMs = 0L, autoPlay = true, forceRefreshStream = true)
            }
        }
    }

    fun retryCurrent(forceRefreshStream: Boolean = true) {
        val track = _uiState.value.currentTrack ?: return
        val resumePos = _positionMs.value.coerceAtLeast(0L)
        loadAndPlayTrack(track, startPositionMs = resumePos, autoPlay = true, forceRefreshStream = forceRefreshStream)
    }

    fun clearStreamCache(): Long {
        val sizeBefore = cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        runCatching {
            simpleCache.keys.toList().forEach { simpleCache.removeResource(it) }
        }
        return sizeBefore
    }

    fun streamCacheSizeBytes(): Long =
        runCatching { cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)

    private fun effectiveQuality(): AudioQuality {
        if (currentSettings.dataSaver) return AudioQuality.LOW
        val isWifi = networkMonitor.readCurrentStatus().isWifi
        return if (isWifi) currentSettings.wifiQuality else currentSettings.mobileQuality
    }

    private fun loadAndPlayTrack(
        track: SpotifyTrack,
        startPositionMs: Long,
        autoPlay: Boolean,
        forceRefreshStream: Boolean = false
    ) {
        val myGen = playGen.incrementAndGet()
        loadJob?.cancel()
        preloadJob?.cancel()
        lyricsJob?.cancel()
        sponsorBlockHandler.clear()
        failedUrls.clear()
        activeStreams = null
        activeStreamOption = null

        exoPlayer.stop()
        exoPlayer.volume = 1f
        _positionMs.value = startPositionMs
        _uiState.update {
            it.copy(
                currentTrack = track,
                isLoading = true,
                isBuffering = true,
                durationMs = track.durationMs,
                errorMessage = null,
                lyrics = null,
                lyricsLoading = true,
                sponsorSegments = emptyList(),
                lastSkippedCategory = null,
                isOfflinePlayback = false
            )
        }

        // Load lyrics concurrently
        lyricsJob = scope.launch {
            val cached = repository.getCachedLyrics(track.id)
            val lyrics = cached ?: lrclibClient.fetchLyrics(
                trackName = track.name,
                artistName = track.artists.firstOrNull().orEmpty(),
                albumName = track.albumName,
                durationMs = track.durationMs
            )?.also { repository.saveCachedLyrics(track.id, it) }
            if (playGen.get() == myGen) {
                _uiState.update { it.copy(lyrics = lyrics, lyricsLoading = false) }
            }
        }

        loadJob = scope.launch {
            // 1. Offline-first check
            val offline = withContext(Dispatchers.IO) { repository.db.downloadDao().getById(track.id) }
            if (offline != null && offline.status == "COMPLETED" && offline.filePath.isNotBlank()) {
                val localFile = File(offline.filePath)
                if (localFile.exists() && localFile.length() > 4096L) {
                    if (playGen.get() != myGen) return@launch
                    val mediaItem = buildMediaItem(track, Uri.fromFile(localFile))
                    val source = ProgressiveMediaSource.Factory(localDataSourceFactory).createMediaSource(mediaItem)
                    exoPlayer.setMediaSource(source, startPositionMs)
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = autoPlay
                    _uiState.update {
                        it.copy(
                            isOfflinePlayback = true,
                            matchedSourceLabel = "Offline • ${offline.quality}",
                            isLoading = false
                        )
                    }
                    launch(Dispatchers.IO) {
                        repository.recordPlay(track)
                        stateStore.save(queueManager.snapshot(), startPositionMs)
                    }
                    scheduleGaplessPreload(myGen)
                    return@launch
                }
            }

            // 2. Resolve YouTube videoId (saved override/auto match or fresh search)
            var savedMatch = repository.getTrackMatch(track.id)
            if (savedMatch != null && !TrackMatcher.isValidYouTubeVideoId(savedMatch.videoId)) {
                repository.deleteAutoTrackMatch(track.id)
                savedMatch = null
            }

            var videoId = savedMatch?.videoId
            var sourceTitle = savedMatch?.title
            if (videoId == null) {
                val candidates = kotlinx.coroutines.withTimeoutOrNull(18_000L) {
                    extractor.searchCandidates(track)
                }.orEmpty()
                val best = TrackMatcher.pickBestCandidate(track, candidates)
                if (best == null) {
                    if (playGen.get() == myGen) {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isBuffering = false,
                                errorMessage = "No matching YouTube audio found. Tap 'Wrong song?' to pick manually."
                            )
                        }
                    }
                    return@launch
                }
                videoId = best.videoId
                sourceTitle = best.title
                repository.saveTrackMatch(track.id, best, isManual = false)
            }

            if (playGen.get() != myGen) return@launch

            // Fetch SponsorBlock segments in parallel
            if (currentSettings.sponsorBlockEnabled) {
                launch {
                    val segs = sponsorBlockClient.getSegments(videoId, currentSettings.sponsorBlockCategories)
                    if (playGen.get() == myGen) {
                        sponsorBlockHandler.setSegments(segs, currentSettings.sponsorBlockCategories)
                        _uiState.update { it.copy(sponsorSegments = segs) }
                    }
                }
            }

            // 3. Extract playable audio streams (bounded timeout so UI can never hang forever)
            val streamResult = kotlinx.coroutines.withTimeoutOrNull(35_000L) {
                extractor.resolveAudioStreams(videoId, forceRefresh = forceRefreshStream)
            } ?: Result.failure(IllegalStateException("Timed out extracting audio stream from YouTube. Tap Retry."))
            if (playGen.get() != myGen) return@launch

            val resolved = streamResult.getOrElse { err ->
                // If auto-matched video failed, evict it once and try next search candidate
                if (savedMatch != null && !savedMatch.isManualOverride) {
                    repository.deleteAutoTrackMatch(track.id)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isBuffering = false,
                        errorMessage = err.message ?: "Failed to extract audio stream"
                    )
                }
                return@launch
            }

            activeStreams = resolved
            val chosen = resolved.pickForQuality(effectiveQuality())
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isBuffering = true,
                    matchedVideoId = videoId,
                    matchedSourceLabel = "${chosen?.bitrateKbps ?: 128} kbps • ${sourceTitle ?: resolved.title}"
                )
            }

            prepareStream(track, resolved, chosen, startPositionMs, autoPlay)

            launch(Dispatchers.IO) {
                repository.recordPlay(track)
                stateStore.save(queueManager.snapshot(), startPositionMs)
            }
            scheduleGaplessPreload(myGen)
        }
    }

    private fun prepareStream(
        track: SpotifyTrack,
        resolved: ResolvedAudioStreams,
        option: AudioStreamOption?,
        startPositionMs: Long,
        autoPlay: Boolean
    ) {
        ensureForegroundServiceStarted()
        if (option != null) {
            activeStreamOption = option
            val mediaItem = buildMediaItem(track, Uri.parse(option.url))
            val source = YouTubePlaybackHttp.createAudioMediaSource(
                option = option,
                mediaItem = mediaItem,
                dashDataSourceFactory = buildDashDataSourceFactory(),
                progressiveDataSourceFactory = buildProgressiveDataSourceFactory()
            )
            exoPlayer.setMediaSource(source, startPositionMs)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = autoPlay
        } else if (!resolved.hlsUrl.isNullOrBlank()) {
            val mediaItem = buildMediaItem(track, Uri.parse(resolved.hlsUrl))
            val source = YouTubePlaybackHttp.createHlsMediaSource(mediaItem, buildHlsDataSourceFactory())
            exoPlayer.setMediaSource(source, startPositionMs)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = autoPlay
        } else {
            _uiState.update { it.copy(isLoading = false, isBuffering = false, errorMessage = "No playable audio stream.") }
        }
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val track = _uiState.value.currentTrack ?: return
        if (_uiState.value.isLoading) return

        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val httpCode = generateSequence(error.cause) { it.cause }
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode

        // 1. Try another extracted audio stream before full re-resolution
        val details = activeStreams
        activeStreamOption?.let { failedUrls.add(it.url) }
        if (details != null) {
            val alt = details.audioStreams.firstOrNull { it.url !in failedUrls }
            if (alt != null) {
                failedUrls.add(alt.url)
                prepareStream(track, details, alt, resumePos, autoPlay = true)
                return
            }
            if (!details.hlsUrl.isNullOrBlank() && details.hlsUrl !in failedUrls) {
                failedUrls.add(details.hlsUrl)
                prepareStream(track, details, null, resumePos, autoPlay = true)
                return
            }
        }

        // 2. Re-resolve expired stream URL on HTTP 403 (or 410)
        if ((httpCode == 403 || httpCode == 410) && retried403ForTrackId != track.id) {
            retried403ForTrackId = track.id
            _uiState.value.matchedVideoId?.let { extractor.invalidateStream(it) }
            loadAndPlayTrack(track, startPositionMs = resumePos, autoPlay = true, forceRefreshStream = true)
            return
        }

        // 3. Rotate IPv4/IPv6 family on network errors once
        if (error.errorCode in 2000..2999 && rotatedFamilyForTrackId != track.id) {
            rotatedFamilyForTrackId = track.id
            networkFactory.rotateAddressFamily()
            loadAndPlayTrack(track, startPositionMs = resumePos, autoPlay = true, forceRefreshStream = true)
            return
        }

        _uiState.update {
            it.copy(
                isLoading = false,
                isBuffering = false,
                errorMessage = (error.localizedMessage ?: "Playback failed") +
                    (httpCode?.let { c -> " (HTTP $c)" } ?: "")
            )
        }
    }

    private fun handleTrackEnded() {
        val next = queueManager.next(fromAutoEnd = true)
        if (next != null) {
            _uiState.update { it.copy(queue = queueManager.snapshot()) }
            loadAndPlayTrack(next, 0L, autoPlay = true)
        } else {
            triggerAutoplayRadio()
        }
    }

    private fun triggerAutoplayRadio() {
        val seed = _uiState.value.currentTrack ?: return
        if (autoplayInFlight) return
        autoplayInFlight = true
        scope.launch {
            try {
                val query = seed.artists.firstOrNull()?.let { "$it mix" } ?: seed.name
                val found = repository.search(query).getOrNull()?.tracks
                    ?.filter { it.id != seed.id }
                    ?.take(10)
                    .orEmpty()
                if (found.isNotEmpty()) {
                    queueManager.addToEnd(found)
                    val next = queueManager.next(fromAutoEnd = true)
                    _uiState.update { it.copy(queue = queueManager.snapshot()) }
                    if (next != null) loadAndPlayTrack(next, 0L, autoPlay = true)
                }
            } finally {
                autoplayInFlight = false
            }
        }
    }

    /** Gapless preload: resolves the next queue track's YouTube video ID & stream URL ahead of time. */
    private fun scheduleGaplessPreload(myGen: Long) {
        if (!currentSettings.gaplessPlayback) return
        val nextTrack = queueManager.peekNext() ?: return
        if (nextTrack.id == _uiState.value.currentTrack?.id) return
        preloadJob = scope.launch(Dispatchers.IO) {
            delay(2_000L)
            if (playGen.get() != myGen) return@launch
            val saved = repository.getTrackMatch(nextTrack.id)
            val vid = saved?.videoId?.takeIf { TrackMatcher.isValidYouTubeVideoId(it) }
                ?: TrackMatcher.pickBestCandidate(nextTrack, extractor.searchCandidates(nextTrack))?.also {
                    repository.saveTrackMatch(nextTrack.id, it, isManual = false)
                }?.videoId
                ?: return@launch
            if (playGen.get() != myGen) return@launch
            extractor.resolveAudioStreams(vid, forceRefresh = false)
        }
    }

    private fun buildMediaItem(track: SpotifyTrack, uri: Uri): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(track.name)
            .setArtist(track.artistDisplay)
            .setAlbumTitle(track.albumName)
            .apply { track.coverUrl?.let { setArtworkUri(Uri.parse(it)) } }
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(meta)
            .build()
    }

    fun shutdown() {
        loadJob?.cancel()
        preloadJob?.cancel()
        lyricsJob?.cancel()
        sleepTimerJob?.cancel()
        exoPlayer.stop()
        audioEffects.release()
    }
}
