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
import io.redpotify.app.core.diagnostics.AttemptRecord
import io.redpotify.app.core.diagnostics.DiagnosticStage
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.diagnostics.PlaybackExtractionException
import io.redpotify.app.core.diagnostics.PlaybackVerdict
import io.redpotify.app.core.diagnostics.PlaybackVerdictClassifier
import io.redpotify.app.core.network.IpFamily
import io.redpotify.app.core.network.NetDiag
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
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
import kotlinx.coroutines.withTimeoutOrNull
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
    val needsYouTubeSignIn: Boolean = false,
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
    private val scopeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PlaybackDiagnosticsLog.logError("PLAYER_SCOPE_ERR", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + scopeExceptionHandler)
    private val queueManager = QueueManager()
    private val sponsorBlockHandler = SponsorBlockHandler()
    private val stateStore = PlaybackStateStore(appContext)
    private val bufferingWatchdog = BufferingWatchdog(initialThresholdTicks = 10, rebufferThresholdTicks = 12)
    val audioEffects = AudioEffectsManager()

    private val playGen = AtomicLong(0L)
    private var currentSettings = AppSettings()
    private var activeStreams: ResolvedAudioStreams? = null
    private var activeStreamOption: AudioStreamOption? = null
    private var activeForceProgressive = false
    private val failedUrls = mutableSetOf<String>()
    private val dashRetriedProgressiveUrls = mutableSetOf<String>()
    private var retried403ForTrackId: String? = null
    private var rotatedFamilyForTrackId: String? = null
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var autoplayInFlight = false
    private var wasPlayingBeforeDisconnect = false

    // Size-limited LRU streaming cache (gracefully falls back to uncached if locked/corrupt)
    private val cacheDir = File(appContext.cacheDir, "media3_audio_cache")
    private val simpleCache: SimpleCache? by lazy {
        runCatching {
            SimpleCache(
                cacheDir,
                LeastRecentlyUsedCacheEvictor(512L * 1024L * 1024L),
                StandaloneDatabaseProvider(appContext)
            )
        }.onFailure {
            PlaybackDiagnosticsLog.logError("CACHE_ERR", it)
        }.getOrNull()
    }

    private fun buildProgressiveDataSourceFactory(): androidx.media3.datasource.DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(
            YouTubePlaybackHttp.buildClient(
                networkFactory.audioClient(),
                rangeParameterEnabled = false,
                rnParameterEnabled = true
            )
        ).setUserAgent(OkHttpDownloader.USER_AGENT)
        val cache = simpleCache ?: return upstream
        return CacheDataSource.Factory()
            .setCache(cache)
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
                PlaybackDiagnosticsLog.log("EXO_PLAYING", "isPlaying=$isPlaying pos=${exoPlayer.currentPosition}ms")
                _uiState.update { it.copy(isPlaying = isPlaying) }
                if (isPlaying) {
                    bufferingWatchdog.reset()
                    ensureForegroundServiceStarted()
                    runCatching {
                        audioEffects.attach(
                            sessionId = exoPlayer.audioSessionId,
                            eqEnabled = currentSettings.equalizerEnabled,
                            savedLevelsMb = currentSettings.equalizerBandLevelsMb,
                            loudnessEnabled = currentSettings.loudnessNormalization
                        )
                    }.onFailure { PlaybackDiagnosticsLog.logError("FX_ERR", it) }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> playbackState.toString()
                }
                PlaybackDiagnosticsLog.log("EXO_STATE", "state=$stateName pwr=${exoPlayer.playWhenReady} pos=${exoPlayer.currentPosition}ms")
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                _uiState.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = if (dur > 0L) dur else it.durationMs
                    )
                }
                if (playbackState == Player.STATE_READY) {
                    bufferingWatchdog.reset()
                    _uiState.update { it.copy(isLoading = false, errorMessage = null) }
                }
                if (playbackState == Player.STATE_ENDED) {
                    bufferingWatchdog.reset()
                    handleTrackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(error)
            }
        })

        // Observe settings changes
        scope.launch {
            try {
                settingsRepository.settingsFlow.collect { s ->
                    currentSettings = s
                    sponsorBlockHandler.updateCategories(if (s.sponsorBlockEnabled) s.sponsorBlockCategories else emptySet())
                    runCatching {
                        audioEffects.applySettings(s.equalizerEnabled, s.equalizerBandLevelsMb, s.loudnessNormalization)
                    }.onFailure { PlaybackDiagnosticsLog.logError("FX_APPLY_ERR", it) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("PLAYER_SETTINGS_ERR", t)
            }
        }

        // Auto-resume playback after network switch (Wi-Fi <-> Mobile <-> VPN)
        scope.launch {
            try {
                networkMonitor.networkChangedEvents.collect { net ->
                    if (!net.isConnected) {
                        if (exoPlayer.isPlaying && !_uiState.value.isOfflinePlayback) {
                            wasPlayingBeforeDisconnect = true
                        }
                    } else {
                        withContext(Dispatchers.IO) { networkFactory.resetConnections() }
                        val st = _uiState.value
                        if (st.currentTrack != null && !st.isOfflinePlayback &&
                            (wasPlayingBeforeDisconnect || st.errorMessage != null || exoPlayer.playbackState == Player.STATE_IDLE)
                        ) {
                            wasPlayingBeforeDisconnect = false
                            PlaybackDiagnosticsLog.log("NET_SWITCH", "Auto-retrying current track after network change")
                            retryCurrent(forceRefreshStream = true)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("PLAYER_NET_ERR", t)
            }
        }

        // Position ticker + SponsorBlock + optional crossfade + buffering stall watchdog + state persistence
        scope.launch {
            var persistTicks = 0
            while (isActive) {
                try {
                    if (exoPlayer.isPlaying) {
                        bufferingWatchdog.reset()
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
                            launch(Dispatchers.IO) {
                                runCatching { stateStore.save(queueManager.snapshot(), pos) }
                            }
                        }
                        delay(250L)
                    } else {
                        val st = _uiState.value
                        val stalled = bufferingWatchdog.onTick(
                            isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING,
                            playWhenReady = exoPlayer.playWhenReady,
                            isPlaying = false,
                            isOffline = st.isOfflinePlayback,
                            hasStream = activeStreams != null,
                            hasError = st.errorMessage != null,
                            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                        )
                        if (stalled) {
                            handleBufferingStall()
                        }
                        delay(1000L)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PlaybackDiagnosticsLog.logError("TICKER_ERR", t)
                    delay(1000L)
                }
            }
        }

        // Restore last queue & track on startup (paused, ready to resume)
        scope.launch {
            try {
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("RESTORE_ERR", t)
            }
        }
    }

    private var mediaControllerFuture: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null

    private fun ensureForegroundServiceStarted() {
        try {
            val intent = Intent(appContext, PlaybackService::class.java)
            appContext.startService(intent)
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("SVC_START_ERR", t)
        }
        if (mediaControllerFuture == null) {
            try {
                val token = androidx.media3.session.SessionToken(
                    appContext,
                    android.content.ComponentName(appContext, PlaybackService::class.java)
                )
                val future = androidx.media3.session.MediaController.Builder(appContext, token)
                    .buildAsync()
                future.addListener({
                    runCatching { future.get() }
                        .onFailure {
                            PlaybackDiagnosticsLog.logError("MC_BIND_ERR", it)
                            mediaControllerFuture = null
                        }
                }, androidx.core.content.ContextCompat.getMainExecutor(appContext))
                mediaControllerFuture = future
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("MC_ERR", t)
                mediaControllerFuture = null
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
            try {
                while (isActive) {
                    val rem = (endMs - System.currentTimeMillis()).coerceAtLeast(0L)
                    _uiState.update { it.copy(sleepTimerRemainingMs = rem) }
                    if (rem <= 0L) {
                        exoPlayer.pause()
                        break
                    }
                    delay(1000L)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("SLEEP_ERR", t)
            }
        }
    }

    /** Applies a permanent manual YouTube match override ("Wrong song?" picker) and replays immediately. */
    fun applyManualMatchOverride(track: SpotifyTrack, candidate: AudioCandidate) {
        scope.launch {
            try {
                repository.saveTrackMatch(track.id, candidate, isManual = true)
                extractor.invalidateStream(candidate.videoId)
                if (_uiState.value.currentTrack?.id == track.id) {
                    loadAndPlayTrack(track, startPositionMs = 0L, autoPlay = true, forceRefreshStream = true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("OVERRIDE_ERR", t)
                _uiState.update { it.copy(errorMessage = "Could not save track match: ${t.message}") }
            }
        }
    }

    fun retryCurrent(forceRefreshStream: Boolean = true) {
        val track = _uiState.value.currentTrack ?: return
        val resumePos = _positionMs.value.coerceAtLeast(0L)
        loadAndPlayTrack(track, startPositionMs = resumePos, autoPlay = true, forceRefreshStream = forceRefreshStream)
    }

    fun clearStreamCache(): Long {
        val sizeBefore = runCatching { cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
        runCatching {
            val cache = simpleCache ?: return@runCatching
            cache.keys.toList().forEach { cache.removeResource(it) }
        }
        return sizeBefore
    }

    fun streamCacheSizeBytes(): Long =
        runCatching { cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)

    private fun effectiveQuality(): AudioQuality {
        if (currentSettings.dataSaver) return AudioQuality.LOW
        val isWifi = runCatching { networkMonitor.readCurrentStatus().isWifi }.getOrDefault(true)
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
        extractor.cancelInFlight()
        bufferingWatchdog.reset()
        sponsorBlockHandler.clear()
        failedUrls.clear()
        dashRetriedProgressiveUrls.clear()
        activeStreams = null
        activeStreamOption = null
        activeForceProgressive = false
        NetDiag.lastFailure = null

        runCatching {
            exoPlayer.playWhenReady = false
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.volume = 1f
        }.onFailure { PlaybackDiagnosticsLog.logError("EXO_RESET_ERR", it) }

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
        PlaybackDiagnosticsLog.log("LOAD_START", "track=${track.id} name=${track.name.take(40)} force=$forceRefreshStream")

        // Load lyrics concurrently (never fatal)
        lyricsJob = scope.launch {
            try {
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("LYRICS_ERR", t)
                if (playGen.get() == myGen) {
                    _uiState.update { it.copy(lyricsLoading = false) }
                }
            }
        }

        loadJob = scope.launch {
            val overallStartMs = System.currentTimeMillis()
            try {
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
                        PlaybackDiagnosticsLog.log("OFFLINE_PLAY", "track=${track.id} file=${localFile.name}")
                        launch(Dispatchers.IO) {
                            runCatching {
                                repository.recordPlay(track)
                                stateStore.save(queueManager.snapshot(), startPositionMs)
                            }.onFailure { PlaybackDiagnosticsLog.logError("RECORD_PLAY_ERR", it) }
                        }
                        scheduleGaplessPreload(myGen)
                        return@launch
                    }
                }

                // 2. Resolve YouTube videoId (saved override/auto match or fast bounded search <= 6s)
                var savedMatch = repository.getTrackMatch(track.id)
                if (savedMatch != null && !TrackMatcher.isValidYouTubeVideoId(savedMatch.videoId)) {
                    repository.deleteAutoTrackMatch(track.id)
                    savedMatch = null
                }

                var videoId = savedMatch?.videoId
                var sourceTitle = savedMatch?.title
                if (videoId == null) {
                    val searchStartMs = System.currentTimeMillis()
                    val candidates = withTimeoutOrNull(6_000L) {
                        extractor.searchCandidates(track)
                    }.orEmpty()
                    val best = TrackMatcher.pickBestCandidate(track, candidates)
                    PlaybackDiagnosticsLog.log(
                        "MATCH",
                        "candidates=${candidates.size} best=${best?.videoId ?: "none"}",
                        durationMs = System.currentTimeMillis() - searchStartMs
                    )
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

                // Fetch SponsorBlock segments in parallel (never fatal)
                if (currentSettings.sponsorBlockEnabled) {
                    launch {
                        try {
                            val segs = sponsorBlockClient.getSegments(videoId, currentSettings.sponsorBlockCategories)
                            if (playGen.get() == myGen) {
                                sponsorBlockHandler.setSegments(segs, currentSettings.sponsorBlockCategories)
                                _uiState.update { it.copy(sponsorSegments = segs) }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            PlaybackDiagnosticsLog.logError("SB_ERR", t)
                        }
                    }
                }

                // 3. Extract playable audio streams inside remaining budget
                val elapsedMs = System.currentTimeMillis() - overallStartMs
                val remainingBudgetMs = (YouTubeAudioExtractor.DEFAULT_TOTAL_BUDGET_MS - elapsedMs)
                    .coerceIn(5_000L, YouTubeAudioExtractor.DEFAULT_TOTAL_BUDGET_MS)
                val streamResult = withTimeoutOrNull(remainingBudgetMs + 500L) {
                    extractor.resolveAudioStreams(
                        videoId = videoId,
                        forceRefresh = forceRefreshStream,
                        totalBudgetMs = remainingBudgetMs
                    )
                } ?: run {
                    extractor.cancelInFlight()
                    val timeoutVerdict = PlaybackVerdictClassifier.classify(
                        attempts = listOf(
                            AttemptRecord(
                                client = extractor.lastWorkingClient ?: "extractor",
                                stage = DiagnosticStage.PLAYER,
                                cookiesSent = false,
                                timedOut = true,
                                durationMs = remainingBudgetMs,
                                ok = false,
                                detail = "Extraction TIMEOUT (${remainingBudgetMs}ms)"
                            )
                        ),
                        hasCookies = true
                    )
                    PlaybackDiagnosticsLog.log("VERDICT", timeoutVerdict.toLogLine())
                    Result.failure(
                        PlaybackExtractionException(
                            verdictResult = timeoutVerdict,
                            attempts = emptyList(),
                            message = "${timeoutVerdict.persianMessage}\n[VERDICT=TIMEOUT] ${timeoutVerdict.reason}"
                        )
                    )
                }
                if (playGen.get() != myGen) return@launch

                val resolved = streamResult.getOrElse { err ->
                    if (savedMatch != null && !savedMatch.isManualOverride) {
                        runCatching { repository.deleteAutoTrackMatch(track.id) }
                    }
                    val extractionEx = err as? PlaybackExtractionException
                    val requiresSignIn = extractionEx?.verdictResult?.requiresYouTubeSignIn ?: false
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isBuffering = false,
                            needsYouTubeSignIn = requiresSignIn,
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
                    runCatching {
                        repository.recordPlay(track)
                        stateStore.save(queueManager.snapshot(), startPositionMs)
                    }.onFailure { PlaybackDiagnosticsLog.logError("RECORD_PLAY_ERR", it) }
                }
                scheduleGaplessPreload(myGen)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val verdict = PlaybackVerdictClassifier.classify(
                    attempts = emptyList(),
                    hasCookies = true,
                    uncaughtError = t
                )
                PlaybackDiagnosticsLog.logError("LOAD_ERR", t)
                PlaybackDiagnosticsLog.log("VERDICT", verdict.toLogLine())
                if (verdict.verdict == PlaybackVerdict.APP_BUG && !verdict.stackTrace.isNullOrBlank()) {
                    PlaybackDiagnosticsLog.log("APP_BUG_TRACE", verdict.stackTrace.take(380))
                }
                if (playGen.get() == myGen) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isBuffering = false,
                            needsYouTubeSignIn = false,
                            errorMessage = "${verdict.persianMessage}\n[VERDICT=${verdict.verdict.name}] ${verdict.reason}"
                        )
                    }
                }
            }
        }
    }

    private fun prepareStream(
        track: SpotifyTrack,
        resolved: ResolvedAudioStreams,
        option: AudioStreamOption?,
        startPositionMs: Long,
        autoPlay: Boolean,
        forceProgressive: Boolean = false
    ) {
        ensureForegroundServiceStarted()
        bufferingWatchdog.reset()
        activeForceProgressive = forceProgressive
        try {
            if (option != null) {
                activeStreamOption = option
                val mode = if (!forceProgressive && !option.dashManifestXml.isNullOrBlank()) "DASH" else "PROG"
                PlaybackDiagnosticsLog.log(
                    "PREPARE",
                    "mode=$mode ${option.bitrateKbps}kbps ${option.mimeType} start=${startPositionMs}ms",
                    client = extractor.lastWorkingClient
                )
                val mediaItem = buildMediaItem(track, Uri.parse(option.url))
                val source = YouTubePlaybackHttp.createAudioMediaSource(
                    option = option,
                    mediaItem = mediaItem,
                    dashDataSourceFactory = buildDashDataSourceFactory(),
                    progressiveDataSourceFactory = buildProgressiveDataSourceFactory(),
                    forceProgressive = forceProgressive
                )
                exoPlayer.setMediaSource(source, startPositionMs)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = autoPlay
            } else if (!resolved.hlsUrl.isNullOrBlank()) {
                activeStreamOption = null
                PlaybackDiagnosticsLog.log("PREPARE", "mode=HLS start=${startPositionMs}ms", client = extractor.lastWorkingClient)
                val mediaItem = buildMediaItem(track, Uri.parse(resolved.hlsUrl))
                val source = YouTubePlaybackHttp.createHlsMediaSource(mediaItem, buildHlsDataSourceFactory())
                exoPlayer.setMediaSource(source, startPositionMs)
                exoPlayer.prepare()
                exoPlayer.playWhenReady = autoPlay
            } else {
                _uiState.update { it.copy(isLoading = false, isBuffering = false, errorMessage = "No playable audio stream.") }
            }
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("PREPARE_ERR", t)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isBuffering = false,
                    errorMessage = "Could not start stream: ${t.message ?: t.javaClass.simpleName}"
                )
            }
        }
    }

    private fun handleBufferingStall() {
        val track = _uiState.value.currentTrack ?: return
        val details = activeStreams
        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val currentOpt = activeStreamOption
        PlaybackDiagnosticsLog.log("WATCHDOG", "Buffering stall track=${track.id} pos=${resumePos}ms", client = extractor.lastWorkingClient)

        if (details != null) {
            if (currentOpt != null && !activeForceProgressive && !currentOpt.dashManifestXml.isNullOrBlank() &&
                dashRetriedProgressiveUrls.add(currentOpt.url)
            ) {
                PlaybackDiagnosticsLog.log("WATCHDOG", "Retrying same URL as Progressive")
                prepareStream(track, details, currentOpt, resumePos, autoPlay = true, forceProgressive = true)
                return
            }
            currentOpt?.let { failedUrls.add(it.url) }
            val alt = details.audioStreams.firstOrNull { it.url !in failedUrls }
            if (alt != null) {
                failedUrls.add(alt.url)
                PlaybackDiagnosticsLog.log("WATCHDOG", "Switching to alternate stream ${alt.bitrateKbps}kbps")
                prepareStream(track, details, alt, resumePos, autoPlay = true)
                return
            }
            if (!details.hlsUrl.isNullOrBlank() && details.hlsUrl !in failedUrls) {
                failedUrls.add(details.hlsUrl)
                PlaybackDiagnosticsLog.log("WATCHDOG", "Switching to HLS fallback")
                prepareStream(track, details, null, resumePos, autoPlay = true)
                return
            }
        }

        runCatching { exoPlayer.stop() }
        val activeUrl = currentOpt?.url ?: details?.hlsUrl
        val urlFam = activeUrl?.let { YouTubePlaybackHttp.extractUrlIpFamily(it) } ?: IpFamily.UNKNOWN
        val host = activeUrl?.let { runCatching { Uri.parse(it).host.orEmpty() }.getOrDefault("") }.orEmpty()
        val connFam = if (host.isNotBlank()) NetDiag.connectedFamilyFor(host) else IpFamily.UNKNOWN
        val stallAttempt = AttemptRecord(
            client = extractor.lastWorkingClient ?: "exoplayer",
            stage = DiagnosticStage.PLAYBACK,
            cookiesSent = false,
            timedOut = true,
            urlIpFamily = urlFam,
            connectedFamily = connFam,
            ok = false,
            detail = "Buffering stall TIMEOUT" + (NetDiag.lastFailure?.let { " | $it" } ?: "")
        )
        PlaybackDiagnosticsLog.log("ATTEMPT", stallAttempt.toLogLine())
        val verdict = PlaybackVerdictClassifier.classify(listOf(stallAttempt), hasCookies = true)
        PlaybackDiagnosticsLog.log("VERDICT", verdict.toLogLine())
        _uiState.update {
            it.copy(
                isLoading = false,
                isBuffering = false,
                needsYouTubeSignIn = false,
                errorMessage = "${verdict.persianMessage}\n[VERDICT=${verdict.verdict.name}] ${verdict.reason}" +
                    (NetDiag.lastFailure?.let { d -> "\n$d" } ?: "")
            )
        }
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val track = _uiState.value.currentTrack ?: return
        val playerMediaId = exoPlayer.currentMediaItem?.mediaId
        // Ignore stale errors emitted by an old MediaSource after switching tracks (RedTube parity)
        if (_uiState.value.isLoading || (playerMediaId != null && playerMediaId != track.id)) {
            return
        }

        val resumePos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val httpCode = generateSequence(error.cause) { it.cause }
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode

        PlaybackDiagnosticsLog.log(
            "EXO_ERR",
            "code=${error.errorCodeName} msg=${error.message?.take(100).orEmpty()}",
            client = extractor.lastWorkingClient,
            httpCode = httpCode
        )

        val details = activeStreams
        val currentOpt = activeStreamOption

        // 0. If DASH failed, retry the exact same URL as Progressive before discarding it
        if (details != null && currentOpt != null && !activeForceProgressive &&
            !currentOpt.dashManifestXml.isNullOrBlank() &&
            dashRetriedProgressiveUrls.add(currentOpt.url)
        ) {
            PlaybackDiagnosticsLog.log("EXO_RETRY", "DASH failed, retrying same URL as Progressive")
            prepareStream(track, details, currentOpt, resumePos, autoPlay = true, forceProgressive = true)
            return
        }

        // 1. Try another extracted audio stream before full re-resolution
        currentOpt?.let { failedUrls.add(it.url) }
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

        // 3. Rotate IPv4/IPv6 family on network errors once (off main thread)
        if (error.errorCode in 2000..2999 && rotatedFamilyForTrackId != track.id) {
            rotatedFamilyForTrackId = track.id
            scope.launch {
                withContext(Dispatchers.IO) { networkFactory.rotateAddressFamily() }
                loadAndPlayTrack(track, startPositionMs = resumePos, autoPlay = true, forceRefreshStream = true)
            }
            return
        }

        val activeUrl = currentOpt?.url ?: details?.hlsUrl
        val urlFam = activeUrl?.let { YouTubePlaybackHttp.extractUrlIpFamily(it) } ?: IpFamily.UNKNOWN
        val host = activeUrl?.let { runCatching { Uri.parse(it).host.orEmpty() }.getOrDefault("") }.orEmpty()
        val connFam = if (host.isNotBlank()) NetDiag.connectedFamilyFor(host) else IpFamily.UNKNOWN
        val rootCause = generateSequence<Throwable>(error) { it.cause }.lastOrNull() ?: error
        val playAttempt = AttemptRecord(
            client = extractor.lastWorkingClient ?: "exoplayer",
            stage = DiagnosticStage.PLAYBACK,
            cookiesSent = false,
            httpCode = httpCode,
            timedOut = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                rootCause is java.net.SocketTimeoutException,
            urlIpFamily = urlFam,
            connectedFamily = connFam,
            ok = false,
            detail = "${error.errorCodeName}: ${error.message.orEmpty().take(100)}",
            throwable = rootCause
        )
        PlaybackDiagnosticsLog.log("ATTEMPT", playAttempt.toLogLine())
        val verdict = PlaybackVerdictClassifier.classify(listOf(playAttempt), hasCookies = true, uncaughtError = rootCause)
        PlaybackDiagnosticsLog.log("VERDICT", verdict.toLogLine())
        if (verdict.verdict == PlaybackVerdict.APP_BUG && !verdict.stackTrace.isNullOrBlank()) {
            PlaybackDiagnosticsLog.log("APP_BUG_TRACE", verdict.stackTrace.take(380))
        }

        _uiState.update {
            it.copy(
                isLoading = false,
                isBuffering = false,
                needsYouTubeSignIn = false,
                errorMessage = "${verdict.persianMessage}\n[VERDICT=${verdict.verdict.name}] ${verdict.reason}" +
                    (NetDiag.lastFailure?.let { d -> "\n$d" } ?: "")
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("AUTOPLAY_ERR", t)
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
            try {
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("PRELOAD_ERR", t)
            }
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
