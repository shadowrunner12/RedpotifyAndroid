package io.redpotify.app

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import io.redpotify.app.ui.components.StateMessageCard
import io.redpotify.app.ui.screens.AlbumDetailScreen
import io.redpotify.app.ui.screens.ArtistDetailScreen
import io.redpotify.app.ui.screens.DiagnosticsScreen
import io.redpotify.app.ui.screens.LibraryScreen
import io.redpotify.app.ui.screens.LoginScreen
import io.redpotify.app.ui.screens.PlaylistDetailScreen
import io.redpotify.app.ui.screens.SearchScreen
import io.redpotify.app.ui.screens.SettingsScreen
import io.redpotify.app.ui.theme.RedpotifyTheme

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
    val session by container.repository.sessionFlow.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var route by remember {
        mutableStateOf<DetailRoute>(if (initialOpenSettings) DetailRoute.Settings else DetailRoute.None)
    }

    val onPlayTrackPlaceholder: (SpotifyTrack, List<SpotifyTrack>) -> Unit = { track, _ ->
        Toast.makeText(context, "${track.name} — ${track.artistDisplay}", Toast.LENGTH_SHORT).show()
    }

    when (val current = route) {
        DetailRoute.Settings -> {
            SettingsScreen(
                container = container,
                onBack = { route = DetailRoute.None },
                onOpenDiagnostics = { route = DetailRoute.Diagnostics }
            )
            return
        }
        DetailRoute.Diagnostics -> {
            DiagnosticsScreen(
                container = container,
                onBack = { route = DetailRoute.Settings }
            )
            return
        }
        DetailRoute.Login -> {
            LoginScreen(
                container = container,
                onSignedIn = { route = DetailRoute.None },
                onBack = { route = DetailRoute.None }
            )
            return
        }
        DetailRoute.LikedSongs -> {
            PlaylistDetailScreen(
                container = container,
                playlist = null,
                onBack = { route = DetailRoute.None },
                onPlayTracks = { list, idx, _ -> list.getOrNull(idx)?.let { onPlayTrackPlaceholder(it, list) } },
                onTrackMore = { onPlayTrackPlaceholder(it, listOf(it)) }
            )
            return
        }
        is DetailRoute.Playlist -> {
            PlaylistDetailScreen(
                container = container,
                playlist = current.playlist,
                onBack = { route = DetailRoute.None },
                onPlayTracks = { list, idx, _ -> list.getOrNull(idx)?.let { onPlayTrackPlaceholder(it, list) } },
                onTrackMore = { onPlayTrackPlaceholder(it, listOf(it)) }
            )
            return
        }
        is DetailRoute.Album -> {
            AlbumDetailScreen(
                container = container,
                album = current.album,
                onBack = { route = DetailRoute.None },
                onPlayTracks = { list, idx, _ -> list.getOrNull(idx)?.let { onPlayTrackPlaceholder(it, list) } },
                onTrackMore = { onPlayTrackPlaceholder(it, listOf(it)) }
            )
            return
        }
        is DetailRoute.Artist -> {
            ArtistDetailScreen(
                container = container,
                artist = current.artist,
                onBack = { route = DetailRoute.None },
                onPlayTracks = { list, idx, _ -> list.getOrNull(idx)?.let { onPlayTrackPlaceholder(it, list) } },
                onOpenAlbum = { route = DetailRoute.Album(it) },
                onOpenArtist = { route = DetailRoute.Artist(it) },
                onTrackMore = { onPlayTrackPlaceholder(it, listOf(it)) }
            )
            return
        }
        DetailRoute.None -> Unit
    }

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
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> {
                    if (session == null) {
                        StateMessageCard(
                            title = "Welcome to Redpotify",
                            subtitle = "Sign in with your Spotify web session to unlock your Home feed, playlists, Liked Songs, and YouTube Music audio playback.",
                            actionLabel = stringResource(R.string.sign_in),
                            onAction = { route = DetailRoute.Login }
                        )
                    } else {
                        StateMessageCard(
                            title = "Signed in as ${session?.displayName ?: "Spotify User"}",
                            subtitle = "Home shelves coming in Milestone 4 — browse Search and Library now!"
                        )
                    }
                }
                1 -> SearchScreen(
                    container = container,
                    onOpenLogin = { route = DetailRoute.Login },
                    onPlayTrack = onPlayTrackPlaceholder,
                    onOpenPlaylist = { route = DetailRoute.Playlist(it) },
                    onOpenAlbum = { route = DetailRoute.Album(it) },
                    onOpenArtist = { route = DetailRoute.Artist(it) },
                    onTrackMore = { onPlayTrackPlaceholder(it, listOf(it)) }
                )
                else -> LibraryScreen(
                    container = container,
                    onOpenLogin = { route = DetailRoute.Login },
                    onOpenLikedSongs = { route = DetailRoute.LikedSongs },
                    onOpenPlaylist = { route = DetailRoute.Playlist(it) },
                    onOpenDownloads = {},
                    onOpenStats = {},
                    onPlayTrack = onPlayTrackPlaceholder,
                    onTrackMore = { onPlayTrackPlaceholder(it, listOf(it)) }
                )
            }
        }
    }
}
