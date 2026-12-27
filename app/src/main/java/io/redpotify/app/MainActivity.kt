package io.redpotify.app

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import io.redpotify.app.data.updater.DailyUpdateWorker
import io.redpotify.app.domain.model.AppSettings
import io.redpotify.app.domain.model.SpotifyAlbum
import io.redpotify.app.domain.model.SpotifyArtist
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifyTrack
import io.redpotify.app.ui.components.FullPlayerOverlay
import io.redpotify.app.ui.components.MiniPlayerBar
import io.redpotify.app.ui.components.TrackContextSheetContent
import io.redpotify.app.ui.components.WrongSongPickerSheet
import io.redpotify.app.ui.screens.AlbumDetailScreen
import io.redpotify.app.ui.screens.ArtistDetailScreen
import io.redpotify.app.ui.screens.DiagnosticsScreen
import io.redpotify.app.ui.screens.DownloadsScreen
import io.redpotify.app.ui.screens.HomeScreen
import io.redpotify.app.ui.screens.LibraryScreen
import io.redpotify.app.ui.screens.LoginScreen
import io.redpotify.app.ui.screens.PlaylistDetailScreen
import io.redpotify.app.ui.screens.SearchScreen
import io.redpotify.app.ui.screens.SettingsScreen
import io.redpotify.app.ui.screens.StatsAndTransferScreen
import io.redpotify.app.ui.theme.RedpotifyTheme
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val container = (application as RedpotifyApp).container
        val startOnUpdates = intent?.getBooleanExtra(DailyUpdateWorker.EXTRA_OPEN_UPDATES, false) == true

        setContent {
            val settings by container.settingsRepository.settingsFlow.collectAsState(initial = AppSettings())
            RedpotifyTheme(themeMode = settings.themeMode) {
                RedpotifyRootShell(
                    container = container,
                    initialOpenSettings = startOnUpdates
                )
            }
        }
    }
}

private sealed interface DetailRoute {
    data object None : DetailRoute
    data object Settings : DetailRoute
    data object Diagnostics : DetailRoute
    data object Login : DetailRoute
    data object LikedSongs : DetailRoute
    data object Downloads : DetailRoute
    data object Stats : DetailRoute
    data class Playlist(val playlist: SpotifyPlaylist) : DetailRoute
    data class Album(val album: SpotifyAlbum) : DetailRoute
    data class Artist(val artist: SpotifyArtist) : DetailRoute
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RedpotifyRootShell(
    container: AppContainer,
    initialOpenSettings: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by container.repository.sessionFlow.collectAsState()
    val playerState by container.playerController.uiState.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var route by remember {
        mutableStateOf<DetailRoute>(if (initialOpenSettings) DetailRoute.Settings else DetailRoute.None)
    }
    var contextTrack by remember { mutableStateOf<SpotifyTrack?>(null) }
    var wrongSongTrack by remember { mutableStateOf<SpotifyTrack?>(null) }
    var cachedUserPlaylists by remember { mutableStateOf<List<SpotifyPlaylist>>(emptyList()) }

    LaunchedEffect(session?.accessToken) {
        cachedUserPlaylists = if (session != null) {
            container.repository.fetchUserPlaylists().getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    val playTracks: (List<SpotifyTrack>, Int, Boolean) -> Unit = { list, idx, shuffle ->
        container.playerController.playTracks(list, idx, shuffle)
    }
    val playSingleFromList: (SpotifyTrack, List<SpotifyTrack>) -> Unit = { track, list ->
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        container.playerController.playTracks(list.ifEmpty { listOf(track) }, idx, false)
    }
    val enqueueDownload: (SpotifyTrack) -> Unit = { tr ->
        container.downloadManager.enqueue(tr)
        Toast.makeText(context, "Downloading '${tr.name}'…", Toast.LENGTH_SHORT).show()
    }

    BackHandler(enabled = playerState.isFullPlayerOpen || route != DetailRoute.None) {
        when {
            playerState.isFullPlayerOpen -> container.playerController.setFullPlayerOpen(false)
            route == DetailRoute.Diagnostics -> route = DetailRoute.Settings
            else -> route = DetailRoute.None
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (val current = route) {
            DetailRoute.Settings -> {
                SettingsScreen(
                    container = container,
                    onBack = { route = DetailRoute.None },
                    onOpenDiagnostics = { route = DetailRoute.Diagnostics }
                )
            }
            DetailRoute.Diagnostics -> {
                DiagnosticsScreen(
                    container = container,
                    onBack = { route = DetailRoute.Settings }
                )
            }
            DetailRoute.Login -> {
                LoginScreen(
                    container = container,
                    onSignedIn = { route = DetailRoute.None },
                    onBack = { route = DetailRoute.None }
                )
            }
            DetailRoute.Downloads -> {
                DownloadsScreen(
                    container = container,
                    onBack = { route = DetailRoute.None },
                    onPlayOfflineTrack = playSingleFromList
                )
            }
            DetailRoute.Stats -> {
                StatsAndTransferScreen(
                    container = container,
                    onBack = { route = DetailRoute.None },
                    onPlayTrack = playSingleFromList
                )
            }
            DetailRoute.LikedSongs -> {
                PlaylistDetailScreen(
                    container = container,
                    playlist = null,
                    onBack = { route = DetailRoute.None },
                    onPlayTracks = playTracks,
                    onTrackMore = { contextTrack = it }
                )
            }
            is DetailRoute.Playlist -> {
                PlaylistDetailScreen(
                    container = container,
                    playlist = current.playlist,
                    onBack = { route = DetailRoute.None },
                    onPlayTracks = playTracks,
                    onTrackMore = { contextTrack = it }
                )
            }
            is DetailRoute.Album -> {
                AlbumDetailScreen(
                    container = container,
                    album = current.album,
                    onBack = { route = DetailRoute.None },
                    onPlayTracks = playTracks,
                    onTrackMore = { contextTrack = it }
                )
            }
            is DetailRoute.Artist -> {
                ArtistDetailScreen(
                    container = container,
                    artist = current.artist,
                    onBack = { route = DetailRoute.None },
                    onPlayTracks = playTracks,
                    onOpenAlbum = { route = DetailRoute.Album(it) },
                    onOpenArtist = { route = DetailRoute.Artist(it) },
                    onTrackMore = { contextTrack = it }
                )
            }
            DetailRoute.None -> {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Image(
                                        painter = painterResource(R.drawable.ic_redpotify_logo),
                                        contentDescription = "Redpotify",
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                }
                            },
                            actions = {
                                if (session == null) {
                                    IconButton(
                                        onClick = { route = DetailRoute.Login },
                                        modifier = Modifier.semantics { testTag = "btn_login" }
                                    ) {
                                        Icon(Icons.Rounded.Person, contentDescription = stringResource(R.string.sign_in))
                                    }
                                }
                                IconButton(
                                    onClick = { route = DetailRoute.Settings },
                                    modifier = Modifier.semantics { testTag = "btn_settings" }
                                ) {
                                    Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings_title))
                                }
                            }
                        )
                    },
                    bottomBar = {
                        Column {
                            if (playerState.currentTrack != null) {
                                MiniPlayerBar(
                                    controller = container.playerController,
                                    onOpenFullPlayer = { container.playerController.setFullPlayerOpen(true) }
                                )
                            }
                            NavigationBar {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                                    label = { Text(stringResource(R.string.nav_home)) },
                                    modifier = Modifier.semantics { testTag = "tab_home" }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 },
                                    icon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                    label = { Text(stringResource(R.string.nav_search)) },
                                    modifier = Modifier.semantics { testTag = "tab_search" }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 2,
                                    onClick = { selectedTab = 2 },
                                    icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = null) },
                                    label = { Text(stringResource(R.string.nav_library)) },
                                    modifier = Modifier.semantics { testTag = "tab_library" }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (selectedTab) {
                            0 -> HomeScreen(
                                container = container,
                                onOpenLogin = { route = DetailRoute.Login },
                                onOpenLikedSongs = { route = DetailRoute.LikedSongs },
                                onPlayTrack = { container.playerController.playSingle(it) },
                                onOpenPlaylist = { route = DetailRoute.Playlist(it) },
                                onOpenAlbum = { route = DetailRoute.Album(it) },
                                onOpenArtist = { route = DetailRoute.Artist(it) }
                            )
                            1 -> SearchScreen(
                                container = container,
                                onOpenLogin = { route = DetailRoute.Login },
                                onPlayTrack = playSingleFromList,
                                onOpenPlaylist = { route = DetailRoute.Playlist(it) },
                                onOpenAlbum = { route = DetailRoute.Album(it) },
                                onOpenArtist = { route = DetailRoute.Artist(it) },
                                onTrackMore = { contextTrack = it }
                            )
                            else -> LibraryScreen(
                                container = container,
                                onOpenLogin = { route = DetailRoute.Login },
                                onOpenLikedSongs = { route = DetailRoute.LikedSongs },
                                onOpenPlaylist = { route = DetailRoute.Playlist(it) },
                                onOpenDownloads = { route = DetailRoute.Downloads },
                                onOpenStats = { route = DetailRoute.Stats },
                                onPlayTrack = playSingleFromList,
                                onTrackMore = { contextTrack = it }
                            )
                        }
                    }
                }
            }
        }

        // Full-Screen Player Overlay
        AnimatedVisibility(
            visible = playerState.isFullPlayerOpen && playerState.currentTrack != null,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it })
        ) {
            FullPlayerOverlay(
                container = container,
                onClose = { container.playerController.setFullPlayerOpen(false) },
                onOpenAddToPlaylist = { contextTrack = it },
                onDownloadTrack = enqueueDownload
            )
        }

        // Track Context Bottom Sheet
        contextTrack?.let { tr ->
            ModalBottomSheet(onDismissRequest = { contextTrack = null }) {
                TrackContextSheetContent(
                    track = tr,
                    userPlaylists = cachedUserPlaylists.filter { it.isOwnedByMe }.ifEmpty { cachedUserPlaylists },
                    onPlayNext = {
                        container.playerController.playNextInQueue(tr)
                        Toast.makeText(context, "Added to Play Next", Toast.LENGTH_SHORT).show()
                        contextTrack = null
                    },
                    onAddToQueue = {
                        container.playerController.addToQueue(tr)
                        Toast.makeText(context, "Added to Queue", Toast.LENGTH_SHORT).show()
                        contextTrack = null
                    },
                    onToggleLike = {
                        val next = !tr.isLiked
                        contextTrack = null
                        scope.launch {
                            container.repository.toggleLikeTrack(tr, next)
                                .onSuccess {
                                    container.playerController.updateCurrentTrackLiked(tr.id, next)
                                    Toast.makeText(context, if (next) "Saved to Liked Songs" else "Removed from Liked Songs", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Spotify like sync failed", Toast.LENGTH_LONG).show()
                                }
                        }
                    },
                    onAddToPlaylist = { pl ->
                        contextTrack = null
                        scope.launch {
                            container.repository.addTrackToPlaylist(pl.id, tr.id)
                                .onSuccess { Toast.makeText(context, "Added to ${pl.name}", Toast.LENGTH_SHORT).show() }
                                .onFailure { err -> Toast.makeText(context, err.message ?: "Add to playlist failed", Toast.LENGTH_LONG).show() }
                        }
                    },
                    onDownload = {
                        contextTrack = null
                        enqueueDownload(tr)
                    },
                    onWrongSong = {
                        contextTrack = null
                        wrongSongTrack = tr
                    }
                )
            }
        }

        // Wrong Song Picker Modal
        wrongSongTrack?.let { tr ->
            ModalBottomSheet(onDismissRequest = { wrongSongTrack = null }) {
                WrongSongPickerSheet(
                    container = container,
                    track = tr,
                    onPick = { cand ->
                        container.playerController.applyManualMatchOverride(tr, cand)
                        wrongSongTrack = null
                        Toast.makeText(context, "Saved permanent match: ${cand.title}", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}
