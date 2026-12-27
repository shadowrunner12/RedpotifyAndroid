package io.redpotify.app.ui.screens

import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import io.redpotify.app.AppContainer
import io.redpotify.app.BuildConfig
import io.redpotify.app.R
import io.redpotify.app.data.updater.InstallTriggerResult
import io.redpotify.app.domain.model.AppLanguage
import io.redpotify.app.domain.model.AppSettings
import io.redpotify.app.domain.model.ProxyMode
import io.redpotify.app.domain.model.ProxyProtocol
import io.redpotify.app.domain.model.ThemeMode
import io.redpotify.app.domain.model.UpdateInfo
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settingsFlow.collectAsState(initial = AppSettings())

    var checkingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    var proxyHost by remember(settings.proxy.host) { mutableStateOf(settings.proxy.host) }
    var proxyPort by remember(settings.proxy.port) { mutableStateOf(settings.proxy.port.toString()) }
    var audioProxyHost by remember(settings.proxy.audioProxyHost) { mutableStateOf(settings.proxy.audioProxyHost) }
    var audioProxyPort by remember(settings.proxy.audioProxyPort) { mutableStateOf(settings.proxy.audioProxyPort.toString()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Spotify Account & Sign-Out (wipes Keystore + WebView cookies)
            item {
                val activeSession by container.repository.sessionFlow.collectAsState()
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Spotify Account", style = MaterialTheme.typography.titleMedium)
                        if (activeSession != null) {
                            Text(
                                "Signed in as ${activeSession?.displayName ?: activeSession?.userId ?: "Spotify User"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        container.repository.signOut()
                                        Toast.makeText(context, "Signed out and wiped session", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.sign_out))
                            }
                        } else {
                            Text(
                                "Not signed in. Sign in from Home or Library.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // In-App Updates (Core in first release)
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("App Updates", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            "Current: v${BuildConfig.VERSION_NAME} • Extractor ${BuildConfig.EXTRACTOR_VERSION}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Auto-check daily", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = settings.autoCheckUpdates,
                                onCheckedChange = { enabled ->
                                    scope.launch { container.settingsRepository.update { it.copy(autoCheckUpdates = enabled) } }
                                }
                            )
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    checkingUpdate = true
                                    updateError = null
                                    container.updateChecker.checkForUpdates()
                                        .onSuccess { updateInfo = it }
                                        .onFailure { updateError = it.message ?: "Update check failed" }
                                    checkingUpdate = false
                                }
                            },
                            enabled = !checkingUpdate && !downloadingUpdate,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (checkingUpdate) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            } else {
                                Text(stringResource(R.string.check_updates))
                            }
                        }
                        updateError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        updateInfo?.let { info ->
                            if (info.updateAvailable) {
                                Text(
                                    "${stringResource(R.string.update_available)}: ${info.tagName}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (info.changelog.isNotBlank()) {
                                    Text(
                                        info.changelog.take(400),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (downloadingUpdate) {
                                    LinearProgressIndicator(
                                        progress = { downloadProgress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                downloadingUpdate = true
                                                downloadProgress = 0f
                                                updateError = null
                                                container.updateChecker.downloadAndVerifyApk(
                                                    context = context,
                                                    update = info,
                                                    onProgress = { p -> downloadProgress = p }
                                                ).onSuccess { apkFile ->
                                                    when (val res = container.updateChecker.launchSystemInstaller(context, apkFile)) {
                                                        InstallTriggerResult.InstallerOpened -> Unit
                                                        InstallTriggerResult.NeedsUnknownSourcesPermission -> {
                                                            Toast.makeText(context, "Allow install unknown apps, then tap Install again.", Toast.LENGTH_LONG).show()
                                                        }
                                                        is InstallTriggerResult.Failed -> {
                                                            updateError = res.reason
                                                        }
                                                    }
                                                }.onFailure { err ->
                                                    updateError = err.message ?: "Download/verify failed"
                                                }
                                                downloadingUpdate = false
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(stringResource(R.string.download_install))
                                    }
                                }
                            } else {
                                Text(
                                    "${stringResource(R.string.up_to_date)} (v${info.latestVersion})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Network & Proxy
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Network & Proxy (Iran / VPN)", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ProxyMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = settings.proxy.mode == mode,
                                    onClick = {
                                        scope.launch {
                                            container.settingsRepository.update {
                                                it.copy(proxy = it.proxy.copy(mode = mode))
                                            }
                                        }
                                    },
                                    label = { Text(mode.name) }
                                )
                            }
                        }
                        if (settings.proxy.mode == ProxyMode.MANUAL) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProxyProtocol.entries.forEach { proto ->
                                    FilterChip(
                                        selected = settings.proxy.protocol == proto,
                                        onClick = {
                                            scope.launch {
                                                container.settingsRepository.update {
                                                    it.copy(proxy = it.proxy.copy(protocol = proto))
                                                }
                                            }
                                        },
                                        label = { Text(proto.name) }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = proxyHost,
                                    onValueChange = { proxyHost = it },
                                    label = { Text("Host") },
                                    singleLine = true,
                                    modifier = Modifier.weight(2f)
                                )
                                OutlinedTextField(
                                    value = proxyPort,
                                    onValueChange = { proxyPort = it.filter(Char::isDigit) },
                                    label = { Text("Port") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Split routing (separate audio proxy)", style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = settings.proxy.splitRouting,
                                    onCheckedChange = { split ->
                                        scope.launch {
                                            container.settingsRepository.update {
                                                it.copy(proxy = it.proxy.copy(splitRouting = split))
                                            }
                                        }
                                    }
                                )
                            }
                            if (settings.proxy.splitRouting) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = audioProxyHost,
                                        onValueChange = { audioProxyHost = it },
                                        label = { Text("Audio Host (empty = direct)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(2f)
                                    )
                                    OutlinedTextField(
                                        value = audioProxyPort,
                                        onValueChange = { audioProxyPort = it.filter(Char::isDigit) },
                                        label = { Text("Port") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    val p = proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 10808
                                    val ap = audioProxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 10808
                                    scope.launch {
                                        container.settingsRepository.update {
                                            it.copy(
                                                proxy = it.proxy.copy(
                                                    host = proxyHost.trim(),
                                                    port = p,
                                                    audioProxyHost = audioProxyHost.trim(),
                                                    audioProxyPort = ap,
                                                    audioProxyDirect = audioProxyHost.isBlank()
                                                )
                                            )
                                        }
                                        Toast.makeText(context, "Proxy saved", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Save Proxy")
                            }
                        }
                        OutlinedButton(
                            onClick = onOpenDiagnostics,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.diagnostics_title))
                        }
                    }
                }
            }

            // Appearance & Language
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Theme & Language", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = settings.themeMode == mode,
                                    onClick = {
                                        scope.launch { container.settingsRepository.update { it.copy(themeMode = mode) } }
                                    },
                                    label = { Text(mode.name) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppLanguage.entries.forEach { lang ->
                                FilterChip(
                                    selected = settings.language == lang,
                                    onClick = {
                                        scope.launch {
                                            container.settingsRepository.update { it.copy(language = lang) }
                                            val locales = if (lang.tag.isEmpty()) {
                                                LocaleListCompat.getEmptyLocaleList()
                                            } else {
                                                LocaleListCompat.forLanguageTags(lang.tag)
                                            }
                                            AppCompatDelegate.setApplicationLocales(locales)
                                        }
                                    },
                                    label = {
                                        Text(
                                            when (lang) {
                                                AppLanguage.SYSTEM -> "System"
                                                AppLanguage.ENGLISH -> "English"
                                                AppLanguage.PERSIAN -> "فارسی"
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(32.dp)) }
        }
    }
}
