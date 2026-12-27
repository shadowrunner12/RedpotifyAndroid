package io.redpotify.app.ui.screens

import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import io.redpotify.app.AppContainer
import io.redpotify.app.BuildConfig
import io.redpotify.app.R
import io.redpotify.app.data.updater.InstallTriggerResult
import io.redpotify.app.domain.model.AppLanguage
import io.redpotify.app.domain.model.AppSettings
import io.redpotify.app.domain.model.AudioQuality
import io.redpotify.app.domain.model.ProxyMode
import io.redpotify.app.domain.model.ProxyProtocol
import io.redpotify.app.domain.model.ThemeMode
import io.redpotify.app.domain.model.UpdateInfo
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSpotifyLogin: () -> Unit,
    onOpenYouTubeLogin: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settingsFlow.collectAsState(initial = AppSettings())
    val activeSession by container.repository.sessionFlow.collectAsState()
    val ytSession by container.youtubeSessionStore.session.collectAsState()

    var checkingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    var proxyHost by remember(settings.proxy.host) { mutableStateOf(settings.proxy.host) }
    var proxyPort by remember(settings.proxy.port) { mutableStateOf(settings.proxy.port.toString()) }
    var audioProxyHost by remember(settings.proxy.audioProxyHost) { mutableStateOf(settings.proxy.audioProxyHost) }
    var audioProxyPort by remember(settings.proxy.audioProxyPort) { mutableStateOf(settings.proxy.audioProxyPort.toString()) }

    var marketInput by remember(settings.market) { mutableStateOf(settings.market) }
    var totpSecretInput by remember(settings.customTotpSecret) { mutableStateOf(settings.customTotpSecret) }
    var totpVerInput by remember(settings.customTotpVersion) { mutableStateOf(settings.customTotpVersion.toString()) }
    var hashesJsonInput by remember(settings.customPathfinderHashesJson) { mutableStateOf(settings.customPathfinderHashesJson) }
    var cacheSizeMb by remember { mutableStateOf(container.playerController.streamCacheSizeBytes() / (1024L * 1024L)) }

    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = RedpotifyCrimson,
        selectedLabelColor = Color.White
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) },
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
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 152.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Spotify Account
            item {
                SettingsSectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Person, contentDescription = null, tint = RedpotifyCrimson)
                        Text("Spotify Account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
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
                                    Toast.makeText(context, "Signed out of Spotify", Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.sign_out)) }
                    } else {
                        Text(
                            "Sign in with your Spotify account (no Premium required) for Home, playlists, and Liked Songs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onOpenSpotifyLogin,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = RedpotifyCrimson, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.sign_in)) }
                    }
                }
            }

            // 2. YouTube Account & Cookies (fixes VPN "Sign in to confirm you're not a bot")
            item {
                SettingsSectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Cookie, contentDescription = null, tint = RedpotifyCrimson)
                        Text("YouTube Playback Auth", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    if (ytSession != null) {
                        val label = buildString {
                            append("Connected")
                            ytSession?.accountName?.takeIf { it.isNotBlank() }?.let { append(" as $it") }
                            ytSession?.accountHandle?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onOpenYouTubeLogin,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = RedpotifyCrimson, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Update YouTube Sign-In / Cookies") }
                        OutlinedButton(
                            onClick = {
                                container.youtubeSessionStore.signOutAndWipe()
                                container.audioExtractor.clearStreamCache()
                                Toast.makeText(context, "YouTube cookies wiped", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Sign Out of YouTube & Wipe Cookies") }
                    } else {
                        Text(
                            "Not connected. If YouTube shows \"Sign in required\" on your VPN, sign in via WebView or paste YouTube cookies here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onOpenYouTubeLogin,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = RedpotifyCrimson, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.youtube_signin_cta)) }
                    }
                }
            }

            // 3. In-App Updates
            item {
                SettingsSectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null, tint = RedpotifyCrimson)
                        Text("App Updates", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        "Current: v${BuildConfig.VERSION_NAME} • Extractor ${BuildConfig.EXTRACTOR_VERSION}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ToggleSettingRow(
                        label = "Auto-check daily",
                        checked = settings.autoCheckUpdates,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settingsRepository.update { it.copy(autoCheckUpdates = enabled) } }
                        }
                    )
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
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (checkingUpdate) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Text(stringResource(R.string.check_updates))
                        }
                    }
                    updateError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    updateInfo?.let { info ->
                        if (info.updateAvailable) {
                            Text(
                                "${stringResource(R.string.update_available)}: ${info.tagName}",
                                style = MaterialTheme.typography.titleSmall,
                                color = RedpotifyCrimson
                            )
                            if (info.changelog.isNotBlank()) {
                                Text(info.changelog.take(400), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (downloadingUpdate) {
                                LinearProgressIndicator(progress = { downloadProgress }, modifier = Modifier.fillMaxWidth())
                            } else {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            downloadingUpdate = true
                                            downloadProgress = 0f
                                            updateError = null
                                            container.updateChecker.downloadAndVerifyApk(context, info) { p -> downloadProgress = p }
                                                .onSuccess { apkFile ->
                                                    when (val res = container.updateChecker.launchSystemInstaller(context, apkFile)) {
                                                        InstallTriggerResult.InstallerOpened -> Unit
                                                        InstallTriggerResult.NeedsUnknownSourcesPermission -> {
                                                            Toast.makeText(context, "Allow install unknown apps, then tap Install again.", Toast.LENGTH_LONG).show()
                                                        }
                                                        is InstallTriggerResult.Failed -> updateError = res.reason
                                                    }
                                                }
                                                .onFailure { updateError = it.message ?: "Download/verify failed" }
                                            downloadingUpdate = false
                                        }
                                    },
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(stringResource(R.string.download_install)) }
                            }
                        } else {
                            Text("${stringResource(R.string.up_to_date)} (v${info.latestVersion})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // 4. Audio & Playback
            item {
                SettingsSectionCard {
                    Text("Audio & Playback", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                    Text("Wi-Fi Audio Quality", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudioQuality.entries.forEach { q ->
                            FilterChip(
                                selected = settings.wifiQuality == q,
                                onClick = { scope.launch { container.settingsRepository.update { it.copy(wifiQuality = q) } } },
                                label = { Text("${q.name.replace('_', ' ')} (${q.targetBitrateKbps}k)") },
                                shape = RoundedCornerShape(50),
                                colors = chipColors
                            )
                        }
                    }

                    Text("Mobile Data Quality", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudioQuality.entries.forEach { q ->
                            FilterChip(
                                selected = settings.mobileQuality == q,
                                onClick = { scope.launch { container.settingsRepository.update { it.copy(mobileQuality = q) } } },
                                label = { Text("${q.name.replace('_', ' ')} (${q.targetBitrateKbps}k)") },
                                shape = RoundedCornerShape(50),
                                colors = chipColors
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

                    ToggleSettingRow("Data Saver (force 64 kbps)", settings.dataSaver) { v ->
                        scope.launch { container.settingsRepository.update { it.copy(dataSaver = v) } }
                    }
                    ToggleSettingRow("Gapless next-track preload", settings.gaplessPlayback) { v ->
                        scope.launch { container.settingsRepository.update { it.copy(gaplessPlayback = v) } }
                    }
                    ToggleSettingRow("Loudness normalization", settings.loudnessNormalization) { v ->
                        scope.launch { container.settingsRepository.update { it.copy(loudnessNormalization = v) } }
                    }
                    ToggleSettingRow("SponsorBlock (skip non-music)", settings.sponsorBlockEnabled) { v ->
                        scope.launch { container.settingsRepository.update { it.copy(sponsorBlockEnabled = v) } }
                    }

                    Text("Crossfade: ${settings.crossfadeSeconds}s", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = settings.crossfadeSeconds.toFloat(),
                        onValueChange = { v ->
                            scope.launch { container.settingsRepository.update { it.copy(crossfadeSeconds = v.toInt()) } }
                        },
                        valueRange = 0f..12f,
                        steps = 11
                    )

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                container.playerController.clearStreamCache()
                                container.repository.clearMetadataCache()
                                cacheSizeMb = 0L
                                Toast.makeText(context, "Cleared stream & metadata cache", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear Cache (${cacheSizeMb} MB)")
                    }
                }
            }

            // 5. Network & Proxy (All FlowRows + full-width stacked text fields so nothing ever overflows!)
            item {
                SettingsSectionCard {
                    Text("Network & Proxy (Iran / VPN)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProxyMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.proxy.mode == mode,
                                onClick = {
                                    scope.launch { container.settingsRepository.update { it.copy(proxy = it.proxy.copy(mode = mode)) } }
                                },
                                label = { Text(mode.name) },
                                shape = RoundedCornerShape(50),
                                colors = chipColors
                            )
                        }
                    }
                    if (settings.proxy.mode == ProxyMode.MANUAL) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ProxyProtocol.entries.forEach { proto ->
                                FilterChip(
                                    selected = settings.proxy.protocol == proto,
                                    onClick = {
                                        scope.launch { container.settingsRepository.update { it.copy(proxy = it.proxy.copy(protocol = proto)) } }
                                    },
                                    label = { Text(proto.name) },
                                    shape = RoundedCornerShape(50),
                                    colors = chipColors
                                )
                            }
                        }
                        OutlinedTextField(
                            value = proxyHost,
                            onValueChange = { proxyHost = it },
                            label = { Text("Proxy Host (e.g. 127.0.0.1)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = proxyPort,
                            onValueChange = { proxyPort = it.filter(Char::isDigit) },
                            label = { Text("Proxy Port (e.g. 10808)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        ToggleSettingRow("Split routing (separate audio proxy)", settings.proxy.splitRouting) { split ->
                            scope.launch { container.settingsRepository.update { it.copy(proxy = it.proxy.copy(splitRouting = split)) } }
                        }
                        if (settings.proxy.splitRouting) {
                            OutlinedTextField(
                                value = audioProxyHost,
                                onValueChange = { audioProxyHost = it },
                                label = { Text("Audio Proxy Host (blank = direct)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = audioProxyPort,
                                onValueChange = { audioProxyPort = it.filter(Char::isDigit) },
                                label = { Text("Audio Proxy Port") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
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
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Save Proxy") }
                    }
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.diagnostics_title))
                    }
                }
            }

            // 6. Appearance & Language (FlowRow so all ThemeMode & AppLanguage chips fit cleanly on any screen width!)
            item {
                SettingsSectionCard {
                    Text("Theme & Language", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Theme", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { scope.launch { container.settingsRepository.update { it.copy(themeMode = mode) } } },
                                label = { Text(mode.name) },
                                shape = RoundedCornerShape(50),
                                colors = chipColors
                            )
                        }
                    }
                    Text("Language", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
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
                                },
                                shape = RoundedCornerShape(50),
                                colors = chipColors
                            )
                        }
                    }
                }
            }

            // 7. Updatable Spotify Config Module (Full-width stacked inputs)
            item {
                SettingsSectionCard {
                    Text("Spotify Endpoint Config (Advanced)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Override market, TOTP secret, or Pathfinder SHA-256 hashes if Spotify rotates endpoints.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = marketInput,
                        onValueChange = { marketInput = it.take(2).uppercase() },
                        label = { Text("Market (e.g. US)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = totpVerInput,
                        onValueChange = { totpVerInput = it.filter(Char::isDigit) },
                        label = { Text("TOTP Version (e.g. 61)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = totpSecretInput,
                        onValueChange = { totpSecretInput = it },
                        label = { Text("Custom TOTP Secret (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = hashesJsonInput,
                        onValueChange = { hashesJsonInput = it },
                        label = { Text("Custom Pathfinder Hashes JSON (optional)") },
                        placeholder = { Text("""{"home":"<64-hex-sha256>"}""") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val ver = totpVerInput.toIntOrNull() ?: 61
                            val validation = container.spotifyConfigRegistry.applyUserOverrides(
                                market = marketInput,
                                customTotpSecret = totpSecretInput.trim(),
                                customTotpVersion = ver,
                                customHashesJson = hashesJsonInput.trim()
                            )
                            if (validation.isFailure) {
                                Toast.makeText(context, validation.exceptionOrNull()?.message ?: "Invalid config", Toast.LENGTH_LONG).show()
                            } else {
                                scope.launch {
                                    container.settingsRepository.update {
                                        it.copy(
                                            market = marketInput.ifBlank { "US" },
                                            customTotpSecret = totpSecretInput.trim(),
                                            customTotpVersion = ver,
                                            customPathfinderHashesJson = hashesJsonInput.trim()
                                        )
                                    }
                                    Toast.makeText(context, "Spotify config validated & saved", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Validate & Save Spotify Config") }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun ToggleSettingRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
