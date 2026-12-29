package io.redpotify.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.diagnostics.PlaybackTestReport
import io.redpotify.app.core.network.DiagnosticReport
import io.redpotify.app.data.youtube.YouTubeAudioExtractor
import io.redpotify.app.ui.theme.RedpotifyCrimson
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    var playbackTestReport by remember { mutableStateOf<PlaybackTestReport?>(null) }
    var running by remember { mutableStateOf(false) }
    var testingPlayback by remember { mutableStateOf(false) }
    var crashReport by remember { mutableStateOf(PlaybackDiagnosticsLog.getLastCrash()) }
    var logLines by remember { mutableStateOf(PlaybackDiagnosticsLog.getEntriesNewestFirst()) }

    fun refreshLogs() {
        crashReport = PlaybackDiagnosticsLog.getLastCrash()
        logLines = PlaybackDiagnosticsLog.getEntriesNewestFirst()
    }

    fun runTests() {
        scope.launch {
            running = true
            report = runCatching { container.networkDiagnostics.runAll() }.getOrNull()
            refreshLogs()
            running = false
        }
    }

    fun runPlaybackTest() {
        if (testingPlayback) return
        scope.launch {
            testingPlayback = true
            val videoId = container.playerController.uiState.value.matchedVideoId
                ?.takeIf { it.length == 11 }
                ?: YouTubeAudioExtractor.DEFAULT_DIAGNOSTIC_VIDEO_ID
            val netStatus = runCatching { container.networkMonitor.readCurrentStatus() }.getOrNull()
            playbackTestReport = runCatching {
                container.audioExtractor.runPlaybackDiagnosticTest(
                    videoId = videoId,
                    dnsModeLabel = container.networkFactory.dns.mode.label,
                    vpnActive = netStatus?.isVpnActive == true
                )
            }.onFailure { err ->
                PlaybackDiagnosticsLog.logError("TEST_PLAYBACK_ERR", err)
                Toast.makeText(context, "Playback test error: ${err.message}", Toast.LENGTH_LONG).show()
            }.getOrNull()
            refreshLogs()
            testingPlayback = false
        }
    }

    fun buildFullReport(): String = buildString {
        playbackTestReport?.let {
            appendLine(it.toShareableText())
            appendLine()
        }
        report?.let {
            appendLine(it.toShareableText())
            appendLine()
        }
        appendLine("Last working YouTube client: ${container.audioExtractor.lastWorkingClient ?: "none"}")
        appendLine(PlaybackDiagnosticsLog.toShareableReport())
    }

    fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Redpotify Diagnostics Log")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Share diagnostics log"))
        }.onFailure {
            Toast.makeText(context, "Could not open share sheet", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) { runTests() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { runTests() }, enabled = !running && !testingPlayback) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Re-run")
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { runPlaybackTest() },
                        enabled = !testingPlayback,
                        colors = ButtonDefaults.buttonColors(containerColor = RedpotifyCrimson, contentColor = Color.White),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (testingPlayback) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                            Spacer(Modifier.size(8.dp))
                            Text("Testing clients…")
                        } else {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Test playback")
                        }
                    }
                    OutlinedButton(
                        onClick = { runTests() },
                        enabled = !running && !testingPlayback
                    ) {
                        if (running) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.run_diagnostics))
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val nextLabel = container.networkFactory.rotateAddressFamily()
                            Toast.makeText(context, "DNS: $nextLabel", Toast.LENGTH_SHORT).show()
                            runTests()
                        },
                        enabled = !running && !testingPlayback,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(container.networkFactory.dns.mode.label)
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Redpotify Diagnostics", buildFullReport()))
                            Toast.makeText(context, "Report copied (secrets redacted)", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.copy_report))
                    }
                    OutlinedButton(
                        onClick = { shareText(buildFullReport()) }
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // Playback Diagnostic Test Report (all clients + first media bytes + VERDICT)
            playbackTestReport?.let { testRep ->
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (testRep.anySucceeded) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            }
                        )
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val headerText = if (testRep.anySucceeded) {
                                "PLAYBACK TEST: PASS (${testRep.clientSummaries.count { it.ok }}/${testRep.clientSummaries.size} clients)"
                            } else {
                                "VERDICT: ${testRep.verdict?.verdict?.name ?: "UNKNOWN"}"
                            }
                            Text(
                                text = headerText,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Video: ${testRep.videoId} • Cookies: ${testRep.cookiesConfigured} • ytcfg logged_in: ${testRep.ytcfgLoggedIn ?: "?"}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            testRep.verdict?.let { v ->
                                Text(
                                    text = v.persianMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = v.reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace
                                )
                                if (!v.stackTrace.isNullOrBlank()) {
                                    Text(
                                        text = v.stackTrace.take(800),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }

                items(testRep.clientSummaries) { summary ->
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (summary.ok) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                                contentDescription = null,
                                tint = if (summary.ok) Color(0xFF81C784) else RedpotifyCrimson
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "${summary.client} • HTTP ${summary.httpLabel} • ${summary.durationMs}ms",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "URL IP: ${summary.urlIpFamily.label} -> Conn: ${summary.connectedFamily.label} • Bytes: ${summary.bytesRead}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = summary.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Last Crash Report (persisted across restarts)
            crashReport?.let { crash ->
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Last Crash Report",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                TextButton(onClick = {
                                    PlaybackDiagnosticsLog.clearCrash()
                                    refreshLogs()
                                }) {
                                    Text("Clear", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                            }
                            Text(
                                text = crash.take(1600),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            report?.let { rep ->
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "v${rep.appVersion} • Extractor ${rep.extractorVersion}",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                "DNS: ${rep.dnsFamilyMode} • VPN: ${if (rep.vpnActive) "ON" else "OFF"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Proxy: ${rep.proxySummary}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Last working YT client: ${container.audioExtractor.lastWorkingClient ?: "none"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                items(rep.probes) { probe ->
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = if (probe.ok) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                                contentDescription = null,
                                tint = if (probe.ok) Color(0xFFE0E0E8) else RedpotifyCrimson
                            )
                            Column(Modifier.weight(1f)) {
                                Text(probe.service, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${probe.httpCode?.let { "HTTP $it" } ?: "Failed"} • ${probe.latencyMs}ms • ${probe.detail}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "DNS: ${probe.resolvedDns}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Playback Diagnostic Log
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Playback Log (${logLines.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    IconButton(onClick = {
                        PlaybackDiagnosticsLog.clearLog()
                        refreshLogs()
                    }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear log")
                    }
                }
            }

            if (logLines.isEmpty()) {
                item {
                    Text(
                        "No playback events logged yet. Tap 'Test playback' above or play a track, then return here to inspect or copy the report.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(logLines.take(120)) { line ->
                    Text(
                        text = line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        color = if (line.contains("[CRASH]") || line.contains("ERR") || line.contains("[VERDICT]")) {
                            RedpotifyCrimson
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            item { Spacer(Modifier.height(148.dp)) }
        }
    }
}
