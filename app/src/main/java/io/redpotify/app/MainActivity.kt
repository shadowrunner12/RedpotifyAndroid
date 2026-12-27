package io.redpotify.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import io.redpotify.app.data.updater.DailyUpdateWorker
import io.redpotify.app.domain.model.AppSettings
import io.redpotify.app.ui.screens.DiagnosticsScreen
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

private enum class OverlayRoute {
    NONE,
    SETTINGS,
    DIAGNOSTICS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RedpotifyRootShell(
    container: AppContainer,
    initialOpenSettings: Boolean = false
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var overlay by rememberSaveable {
        mutableStateOf(if (initialOpenSettings) OverlayRoute.SETTINGS else OverlayRoute.NONE)
    }

    when (overlay) {
        OverlayRoute.SETTINGS -> {
            SettingsScreen(
                container = container,
                onBack = { overlay = OverlayRoute.NONE },
                onOpenDiagnostics = { overlay = OverlayRoute.DIAGNOSTICS }
            )
            return
        }
        OverlayRoute.DIAGNOSTICS -> {
            DiagnosticsScreen(
                container = container,
                onBack = { overlay = OverlayRoute.SETTINGS }
            )
            return
        }
        OverlayRoute.NONE -> Unit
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
                    IconButton(
                        onClick = { overlay = OverlayRoute.SETTINGS },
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
                .padding(innerPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(24.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_redpotify_logo),
                    contentDescription = null,
                    modifier = Modifier.size(72.dp)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = when (selectedTab) {
                        0 -> stringResource(R.string.nav_home)
                        1 -> stringResource(R.string.nav_search)
                        else -> stringResource(R.string.nav_library)
                    },
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Redpotify v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
