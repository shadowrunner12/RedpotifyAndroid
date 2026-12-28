package io.redpotify.app

import android.app.Application
import android.content.Context
import androidx.glance.appwidget.updateAll
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.redpotify.app.core.config.SpotifyConfigRegistry
import io.redpotify.app.core.diagnostics.CrashHandler
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.network.NetworkDiagnostics
import io.redpotify.app.core.network.NetworkFactory
import io.redpotify.app.core.network.NetworkMonitor
import io.redpotify.app.core.security.EncryptedSessionStore
import io.redpotify.app.core.security.EncryptedYouTubeSessionStore
import io.redpotify.app.data.local.RedpotifyDatabase
import io.redpotify.app.data.lyrics.LrclibClient
import io.redpotify.app.data.preferences.SettingsRepository
import io.redpotify.app.data.repository.RedpotifyRepository
import io.redpotify.app.data.sponsorblock.SponsorBlockClient
import io.redpotify.app.data.spotify.SpotifyApiClient
import io.redpotify.app.data.spotify.SpotifyAuthClient
import io.redpotify.app.data.updater.DailyUpdateWorker
import io.redpotify.app.data.updater.UpdateChecker
import io.redpotify.app.data.youtube.YouTubeAudioExtractor
import io.redpotify.app.player.PlayerController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PlaybackDiagnosticsLog.logError("APP_SCOPE_ERR", throwable)
    }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    val settingsRepository = SettingsRepository(appContext)
    val networkFactory = NetworkFactory()
    val networkMonitor = NetworkMonitor(appContext)
    val networkDiagnostics = NetworkDiagnostics(networkFactory, networkMonitor)
    val spotifyConfigRegistry = SpotifyConfigRegistry()
    val sessionStore = EncryptedSessionStore(appContext)
    val youtubeSessionStore = EncryptedYouTubeSessionStore(appContext)
    val database = RedpotifyDatabase.create(appContext)
    val spotifyAuthClient = SpotifyAuthClient(
        clientProvider = { networkFactory.spotifyClient() },
        configRegistry = spotifyConfigRegistry
    )
    val spotifyApiClient = SpotifyApiClient(
        clientProvider = { networkFactory.spotifyClient() },
        configRegistry = spotifyConfigRegistry
    )
    val repository = RedpotifyRepository(
        sessionStore = sessionStore,
        authClient = spotifyAuthClient,
        apiClient = spotifyApiClient,
        db = database,
        settingsRepository = settingsRepository
    )
    val audioExtractor = YouTubeAudioExtractor(
        audioClientProvider = { networkFactory.audioClient() },
        ytSessionProvider = { youtubeSessionStore.session.value },
        cacheRootDir = appContext.cacheDir,
        appContext = appContext
    )
    val lrclibClient = LrclibClient(clientProvider = { networkFactory.spotifyClient() })
    val sponsorBlockClient = SponsorBlockClient(clientProvider = { networkFactory.audioClient() })
    val downloadManager = io.redpotify.app.data.download.OfflineDownloadManager(appContext, database.downloadDao())
    val playerController: PlayerController by lazy {
        PlayerController(
            context = appContext,
            networkFactory = networkFactory,
            networkMonitor = networkMonitor,
            settingsRepository = settingsRepository,
            repository = repository,
            extractor = audioExtractor,
            lrclibClient = lrclibClient,
            sponsorBlockClient = sponsorBlockClient
        ).also { pc ->
            appScope.launch {
                pc.uiState
                    .map { Triple(it.currentTrack?.id, it.currentTrack?.name, it.isPlaying) }
                    .distinctUntilChanged()
                    .collect {
                        runCatching {
                            io.redpotify.app.widget.RedpotifyWidget().updateAll(appContext)
                        }
                    }
            }
        }
    }
    val updateChecker = UpdateChecker(okHttpClientProvider = { networkFactory.spotifyClient() })

    init {
        appScope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                runCatching {
                    networkFactory.updateProxyConfig(settings.proxy)
                    spotifyConfigRegistry.applyUserOverrides(
                        market = settings.market,
                        customTotpSecret = settings.customTotpSecret,
                        customTotpVersion = settings.customTotpVersion,
                        customHashesJson = settings.customPathfinderHashesJson
                    )
                }.onFailure { PlaybackDiagnosticsLog.logError("SETTINGS_APPLY_ERR", it) }
            }
        }
        appScope.launch {
            settingsRepository.settingsFlow
                .map { it.autoCheckUpdates }
                .distinctUntilChanged()
                .collect { enabled ->
                    runCatching { DailyUpdateWorker.schedule(appContext, enabled) }
                        .onFailure { PlaybackDiagnosticsLog.logError("UPDATER_SCHED_ERR", it) }
                }
        }
    }
}

class RedpotifyApp : Application(), SingletonImageLoader.Factory {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashHandler.install(this)
        PlaybackDiagnosticsLog.log("APP", "Started v${BuildConfig.VERSION_NAME} (extractor ${BuildConfig.EXTRACTOR_VERSION})")
        container = AppContainer(this)
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { container.networkFactory.spotifyClient() }))
            }
            .build()
    }
}
