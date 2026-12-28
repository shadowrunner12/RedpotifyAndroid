package io.redpotify.app.core.diagnostics

import android.content.Context
import android.os.Build
import io.redpotify.app.BuildConfig
import io.redpotify.app.core.network.NetworkDiagnostics
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Lightweight, secret-redacted ring buffer recording every playback step
 * (track resolve, client profile, HTTP code, probe result, duration, ExoPlayer state,
 * PlaybackService events, and caught exceptions). Persists to `noBackupFilesDir` so logs
 * survive crashes and can be copied/shared from Diagnostics.
 */
object PlaybackDiagnosticsLog {
    private const val MAX_ENTRIES = 220
    private const val LOG_FILE_NAME = "playback_diag.log"
    private const val CRASH_FILE_NAME = "last_crash.txt"

    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private var logFile: File? = null
    private var crashFile: File? = null
    private var pendingFlushCount = 0

    private val EXTRA_SECRET_PATTERNS = listOf(
        Regex("""(?i)(cookie|authorization|x-goog-visitor-id)\s*[:=]\s*[^\r\n]+"""),
        Regex("""(?i)(SAPISID|__Secure-[13]PAPISID|__Secure-[13]PSID|HSID|SSID|APISID|LOGIN_INFO|SID)=[^;\s&]+"""),
        Regex("""(?i)([?&](?:sig|signature|lsig|pot|visitorData|sparams)=)[^&\s]+"""),
        Regex("""(?i)("visitorData"\s*:\s*")[^"]+(")""")
    )

    fun init(context: Context) {
        val dir = context.noBackupFilesDir
        synchronized(lock) {
            if (logFile == null) {
                logFile = File(dir, LOG_FILE_NAME)
                crashFile = File(dir, CRASH_FILE_NAME)
                runCatching {
                    logFile?.takeIf { it.exists() }?.readLines()?.takeLast(MAX_ENTRIES)?.forEach { line ->
                        if (line.isNotBlank()) entries.addLast(line)
                    }
                }
            }
        }
    }

    fun redact(raw: String): String {
        var out = NetworkDiagnostics.redactSecrets(raw)
        out = EXTRA_SECRET_PATTERNS[0].replace(out) { m -> "${m.groupValues[1]}: [REDACTED]" }
        out = EXTRA_SECRET_PATTERNS[1].replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        out = EXTRA_SECRET_PATTERNS[2].replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = EXTRA_SECRET_PATTERNS[3].replace(out) { m -> "${m.groupValues[1]}[REDACTED]${m.groupValues[2]}" }
        return out
    }

    fun log(
        stage: String,
        message: String,
        client: String? = null,
        httpCode: Int? = null,
        durationMs: Long? = null
    ) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val meta = buildList {
            if (!client.isNullOrBlank()) add("client=$client")
            if (httpCode != null) add("http=$httpCode")
            if (durationMs != null) add("${durationMs}ms")
        }.joinToString(" ")
        val suffix = if (meta.isNotEmpty()) " [$meta]" else ""
        val line = "$ts [$stage]$suffix ${redact(message).take(400)}"

        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(line)
            pendingFlushCount++
            if (pendingFlushCount >= 4 || stage.contains("ERR") || stage.contains("CRASH") || stage.contains("SVC")) {
                flushLocked()
            }
        }
    }

    fun logError(stage: String, error: Throwable, client: String? = null) {
        val msg = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
        log(stage = stage, message = msg, client = client)
    }

    fun flush() {
        synchronized(lock) { flushLocked() }
    }

    private fun flushLocked() {
        pendingFlushCount = 0
        val file = logFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(entries.joinToString("\n"))
        }
    }

    fun recordCrash(threadName: String, throwable: Throwable) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        val trace = throwable.stackTraceToString().take(8000)
        val text = buildString {
            appendLine("Redpotify Crash Report")
            appendLine("Time: $ts")
            appendLine("App: v${BuildConfig.VERSION_NAME} (Extractor ${BuildConfig.EXTRACTOR_VERSION})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: $threadName")
            appendLine("Error: ${redact("${throwable.javaClass.name}: ${throwable.message.orEmpty()}")}")
            appendLine("---")
            appendLine(redact(trace))
        }
        synchronized(lock) {
            log("CRASH", "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()} (thread=$threadName)")
            flushLocked()
            runCatching {
                crashFile?.parentFile?.mkdirs()
                crashFile?.writeText(text)
            }
        }
    }

    fun getLastCrash(): String? = synchronized(lock) {
        runCatching { crashFile?.takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun clearCrash() {
        synchronized(lock) {
            runCatching { crashFile?.delete() }
        }
    }

    fun getEntriesNewestFirst(): List<String> = synchronized(lock) {
        entries.toList().asReversed()
    }

    fun clearLog() {
        synchronized(lock) {
            entries.clear()
            pendingFlushCount = 0
            runCatching { logFile?.delete() }
        }
    }

    fun toShareableReport(): String = synchronized(lock) {
        buildString {
            appendLine("Redpotify Playback & Crash Log")
            appendLine("App: v${BuildConfig.VERSION_NAME} | Extractor: ${BuildConfig.EXTRACTOR_VERSION}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
            val crash = runCatching { crashFile?.takeIf { it.exists() }?.readText() }.getOrNull()
            if (!crash.isNullOrBlank()) {
                appendLine("=== LAST CRASH ===")
                appendLine(crash.trim())
            }
            appendLine("=== PLAYBACK LOG (${entries.size} lines) ===")
            entries.forEach { appendLine(it) }
        }
    }
}

object CrashHandler {
    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            PlaybackDiagnosticsLog.init(context)
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    PlaybackDiagnosticsLog.recordCrash(thread.name, throwable)
                }
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
