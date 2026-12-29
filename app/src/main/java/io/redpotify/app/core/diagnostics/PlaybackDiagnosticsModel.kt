package io.redpotify.app.core.diagnostics

import io.redpotify.app.core.network.IpFamily
import io.redpotify.app.core.network.NetDiag
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

enum class DiagnosticStage(val wireName: String) {
    PLAYER("player"),
    CIPHER("cipher"),
    TOKEN("token"),
    PROBE("probe"),
    PLAYBACK("playback")
}

enum class PlaybackVerdict {
    NETWORK,
    TIMEOUT,
    IP_BLOCKED,
    IP_MISMATCH,
    ACCOUNT,
    CIPHER_TOKEN,
    APP_BUG,
    UNKNOWN
}

data class AttemptRecord(
    val client: String,
    val stage: DiagnosticStage,
    val cookiesSent: Boolean,
    val loggedIn: Boolean? = null,
    val httpCode: Int? = null,
    val timedOut: Boolean = false,
    val durationMs: Long = 0L,
    val urlIpFamily: IpFamily = IpFamily.UNKNOWN,
    val connectedFamily: IpFamily = IpFamily.UNKNOWN,
    val ok: Boolean = false,
    val bytesRead: Int = 0,
    val detail: String = "",
    val throwable: Throwable? = null
) {
    val httpLabel: String
        get() = when {
            timedOut -> "TIMEOUT"
            httpCode != null -> httpCode.toString()
            else -> "-"
        }

    val loggedInLabel: String
        get() = when (loggedIn) {
            true -> "1"
            false -> "0"
            null -> "?"
        }

    fun toLogLine(): String = buildString {
        append("client=").append(client)
        append(" stage=").append(stage.wireName)
        append(" cookies=").append(cookiesSent)
        append(" logged_in=").append(loggedInLabel)
        append(" http=").append(httpLabel)
        append(" dur=").append(durationMs).append("ms")
        append(" urlIp=").append(urlIpFamily.label)
        append(" conn=").append(connectedFamily.label)
        if (bytesRead > 0) append(" bytes=").append(bytesRead)
        append(" ok=").append(ok)
        if (detail.isNotBlank()) {
            append(" | ").append(PlaybackDiagnosticsLog.redact(detail).take(160))
        }
    }
}

data class VerdictResult(
    val verdict: PlaybackVerdict,
    val persianMessage: String,
    val reason: String,
    val stackTrace: String? = null,
    val requiresYouTubeSignIn: Boolean = false
) {
    fun toLogLine(): String = buildString {
        append("VERDICT=").append(verdict.name)
        append(" | ").append(PlaybackDiagnosticsLog.redact(reason).take(200))
        append(" | ").append(persianMessage)
    }
}

class PlaybackExtractionException(
    val verdictResult: VerdictResult,
    val attempts: List<AttemptRecord>,
    message: String
) : IllegalStateException(message)

data class ClientTestSummary(
    val client: String,
    val ok: Boolean,
    val bytesRead: Int,
    val httpLabel: String,
    val durationMs: Long,
    val urlIpFamily: IpFamily,
    val connectedFamily: IpFamily,
    val detail: String,
    val attempts: List<AttemptRecord>
)

data class PlaybackTestReport(
    val videoId: String,
    val timestampIso: String,
    val appVersion: String,
    val extractorVersion: String,
    val dnsMode: String,
    val vpnActive: Boolean,
    val cookiesConfigured: Boolean,
    val ytcfgLoggedIn: Boolean?,
    val clientSummaries: List<ClientTestSummary>,
    val allAttempts: List<AttemptRecord>,
    val verdict: VerdictResult?
) {
    val anySucceeded: Boolean
        get() = clientSummaries.any { it.ok }

    fun toShareableText(): String = buildString {
        appendLine("Redpotify Playback Diagnostic Test")
        appendLine("Time: $timestampIso")
        appendLine("App: v$appVersion | Extractor: $extractorVersion")
        appendLine("Video: $videoId | DNS: $dnsMode | VPN: ${if (vpnActive) "Active" else "Off"}")
        appendLine("YouTube cookies saved: $cookiesConfigured | ytcfg logged_in: ${ytcfgLoggedIn ?: "?"}")
        appendLine("---")
        clientSummaries.forEach { s ->
            val tag = if (s.ok) "PASS" else "FAIL"
            appendLine(
                "[$tag] ${s.client} | http=${s.httpLabel} | ${s.durationMs}ms | " +
                    "urlIp=${s.urlIpFamily.label} -> conn=${s.connectedFamily.label} | bytes=${s.bytesRead} | " +
                    PlaybackDiagnosticsLog.redact(s.detail).take(140)
            )
        }
        appendLine("--- ATTEMPTS (${allAttempts.size}) ---")
        allAttempts.forEach { appendLine(it.toLogLine()) }
        appendLine("---")
        if (anySucceeded) {
            val working = clientSummaries.filter { it.ok }.joinToString(", ") { it.client }
            appendLine("RESULT: PASS (working clients: $working)")
        }
        verdict?.let { v ->
            appendLine("VERDICT: ${v.verdict.name}")
            appendLine("Reason: ${PlaybackDiagnosticsLog.redact(v.reason)}")
            appendLine("Action (FA): ${v.persianMessage}")
            if (!v.stackTrace.isNullOrBlank()) {
                appendLine("StackTrace:")
                appendLine(PlaybackDiagnosticsLog.redact(v.stackTrace).take(2500))
            }
        }
    }
}

/**
 * Classifies playback failures into a single actionable [PlaybackVerdict] from either structured
 * [AttemptRecord] lists (runtime) or exported device log lines (regression tests).
 *
 * Strict invariants:
 * - Never classifies as [PlaybackVerdict.ACCOUNT] unless a request that ACTUALLY sent cookies
 *   returned `logged_in=0` (and no cookie request proved `logged_in=1`).
 * - Bot checks (`LOGIN_REQUIRED` / `Sign in to confirm you're not a bot`) on anonymous clients
 *   (including NewPipe) are classified as [PlaybackVerdict.IP_BLOCKED], never [PlaybackVerdict.ACCOUNT].
 */
object PlaybackVerdictClassifier {

    fun persianMessageFor(verdict: PlaybackVerdict, hasCookies: Boolean): String = when (verdict) {
        PlaybackVerdict.NETWORK ->
            "اتصال شبکه یا VPN ناپایدار است. VPN را بررسی یا سرور آن را عوض کنید و دوباره تلاش کنید."
        PlaybackVerdict.TIMEOUT ->
            "پاسخ یوتیوب بیش از حد طول کشید (تایم‌اوت). سرعت VPN را بررسی کنید یا سرور دیگری بزنید."
        PlaybackVerdict.IP_BLOCKED -> if (!hasCookies) {
            "آی‌پی فعلی VPN توسط یوتیوب محدود شده است. وارد حساب یوتیوب شوید یا سرور VPN را تغییر دهید."
        } else {
            "آی‌پی فعلی VPN توسط یوتیوب محدود شده است. سرور VPN را تغییر دهید و دوباره تلاش کنید."
        }
        PlaybackVerdict.IP_MISMATCH ->
            "عدم تطابق IPv4 و IPv6 بین آدرس استریم و اتصال VPN رخ داد. حالت DNS را در عیب‌یابی تغییر دهید یا سرور VPN را عوض کنید."
        PlaybackVerdict.ACCOUNT ->
            "نشست حساب یوتیوب منقضی یا رد شده است. دوباره وارد حساب یوتیوب شوید."
        PlaybackVerdict.CIPHER_TOKEN ->
            "رمزگشایی استریم یا توکن یوتیوب با خطا مواجه شد. نسخه برنامه را بررسی کنید و گزارش عیب‌یابی را ارسال کنید."
        PlaybackVerdict.APP_BUG ->
            "خطای داخلی در برنامه رخ داد. گزارش عیب‌یابی را کپی و ارسال کنید."
        PlaybackVerdict.UNKNOWN ->
            "پخش با خطای ناشناخته متوقف شد. دوباره تلاش کنید یا گزارش عیب‌یابی را بررسی کنید."
    }

    private fun isAppBugThrowable(t: Throwable?): Boolean {
        if (t == null) return false
        val name = t.javaClass.name
        if (name.contains("NetworkOnMainThreadException")) return true
        return when (t) {
            is NullPointerException,
            is IllegalArgumentException,
            is ClassCastException,
            is IndexOutOfBoundsException,
            is ArithmeticException,
            is NoSuchMethodError,
            is NoClassDefFoundError,
            is LinkageError,
            is UnsatisfiedLinkError -> true
            else -> false
        }
    }

    private fun isNetworkThrowable(t: Throwable?): Boolean = when (t) {
        is SocketTimeoutException -> false
        is UnknownHostException,
        is ConnectException,
        is NoRouteToHostException,
        is SocketException -> true
        is IOException -> {
            val msg = t.message.orEmpty().lowercase()
            msg.contains("failed to connect") ||
                msg.contains("unable to resolve") ||
                msg.contains("connection reset") ||
                msg.contains("connection abort") ||
                msg.contains("network is unreachable") ||
                msg.contains("software caused connection abort")
        }
        else -> false
    }

    private fun isTimeoutThrowable(t: Throwable?): Boolean {
        if (t == null) return false
        if (t is SocketTimeoutException) return true
        val msg = t.message.orEmpty().lowercase()
        return msg.contains("timed out") || msg.contains("timeout")
    }

    fun classify(
        attempts: List<AttemptRecord>,
        hasCookies: Boolean,
        uncaughtError: Throwable? = null,
        ytcfgLoggedIn: Boolean? = null
    ): VerdictResult {
        // 1. APP_BUG
        val bugThrowable = when {
            isAppBugThrowable(uncaughtError) -> uncaughtError
            else -> attempts.firstOrNull { isAppBugThrowable(it.throwable) }?.throwable
        }
        if (bugThrowable != null) {
            return VerdictResult(
                verdict = PlaybackVerdict.APP_BUG,
                persianMessage = persianMessageFor(PlaybackVerdict.APP_BUG, hasCookies),
                reason = "${bugThrowable.javaClass.simpleName}: ${bugThrowable.message.orEmpty()}".trim(),
                stackTrace = bugThrowable.stackTraceToString(),
                requiresYouTubeSignIn = false
            )
        }

        // 2. ACCOUNT — ONLY when a request that ACTUALLY sent cookies reported logged_in=0
        val cookieConfirmedValid = ytcfgLoggedIn == true ||
            attempts.any { it.cookiesSent && it.loggedIn == true }
        val cookieConfirmedLoggedOut = (hasCookies && ytcfgLoggedIn == false) ||
            attempts.any { it.cookiesSent && it.loggedIn == false }
        if (cookieConfirmedLoggedOut && !cookieConfirmedValid) {
            return VerdictResult(
                verdict = PlaybackVerdict.ACCOUNT,
                persianMessage = persianMessageFor(PlaybackVerdict.ACCOUNT, hasCookies),
                reason = "Cookie-authenticated request returned logged_in=0",
                requiresYouTubeSignIn = true
            )
        }

        // 3. IP_MISMATCH — media probe/playback 403 or connect failure with mismatched URL vs connected IP family
        // Ignore synthetic mismatches from secondary opposite-family retries ([IPv6 only]/[IPv4 only]) if cipher failed
        val hasPrimaryCipherFailure = attempts.any { a ->
            !a.ok && a.stage == DiagnosticStage.CIPHER && !a.client.contains("[")
        }
        val mismatch = attempts.firstOrNull { a ->
            !a.ok &&
                (a.stage == DiagnosticStage.PROBE || a.stage == DiagnosticStage.PLAYBACK) &&
                (!hasPrimaryCipherFailure || !a.client.contains("[")) &&
                a.urlIpFamily != IpFamily.UNKNOWN &&
                a.connectedFamily != IpFamily.UNKNOWN &&
                a.urlIpFamily != a.connectedFamily &&
                (a.httpCode == 403 || isNetworkThrowable(a.throwable))
        }
        if (mismatch != null) {
            return VerdictResult(
                verdict = PlaybackVerdict.IP_MISMATCH,
                persianMessage = persianMessageFor(PlaybackVerdict.IP_MISMATCH, hasCookies),
                reason = "${mismatch.client} ${mismatch.stage.wireName} HTTP ${mismatch.httpLabel} with urlIp=${mismatch.urlIpFamily.label} vs connected=${mismatch.connectedFamily.label}",
                requiresYouTubeSignIn = false
            )
        }

        // 4. NETWORK — DNS/socket failures preventing YouTube reachability (no HTTP responses reached)
        val hasNetworkErrors = attempts.any {
            !it.ok && (isNetworkThrowable(it.throwable) ||
                it.detail.contains("UnknownHostException", ignoreCase = true) ||
                it.detail.contains("ConnectException", ignoreCase = true) ||
                it.detail.contains("SocketException", ignoreCase = true))
        }
        val anyHttpReached = attempts.any { it.httpCode != null && it.httpCode in 200..599 }
        if (hasNetworkErrors && !anyHttpReached) {
            val firstNet = attempts.first { !it.ok && (isNetworkThrowable(it.throwable) || it.detail.contains("Exception")) }
            return VerdictResult(
                verdict = PlaybackVerdict.NETWORK,
                persianMessage = persianMessageFor(PlaybackVerdict.NETWORK, hasCookies),
                reason = "${firstNet.client} network failure: ${firstNet.detail.ifBlank { firstNet.throwable?.javaClass?.simpleName.orEmpty() }}",
                requiresYouTubeSignIn = false
            )
        }

        // 5. CIPHER_TOKEN — cipher/EJS or PO token failure blocking extraction
        val cipherOrTokenFailure = attempts.firstOrNull { a ->
            !a.ok && (a.stage == DiagnosticStage.CIPHER || a.stage == DiagnosticStage.TOKEN)
        }
        val cookieClientWorkedPastCipher = attempts.any { a ->
            a.cookiesSent && a.stage == DiagnosticStage.PROBE && !a.timedOut && a.httpCode == 403 &&
                (a.urlIpFamily == IpFamily.UNKNOWN || a.urlIpFamily == a.connectedFamily)
        }
        if (cipherOrTokenFailure != null && !cookieClientWorkedPastCipher) {
            return VerdictResult(
                verdict = PlaybackVerdict.CIPHER_TOKEN,
                persianMessage = persianMessageFor(PlaybackVerdict.CIPHER_TOKEN, hasCookies),
                reason = "${cipherOrTokenFailure.client} ${cipherOrTokenFailure.stage.wireName} failed: ${cipherOrTokenFailure.detail}",
                requiresYouTubeSignIn = false
            )
        }

        // 6. TIMEOUT — one or more attempts timed out (never mislabeled as HTTP 408)
        val timedOutAttempt = attempts.firstOrNull {
            !it.ok && (it.timedOut || isTimeoutThrowable(it.throwable))
        }
        if (timedOutAttempt != null) {
            return VerdictResult(
                verdict = PlaybackVerdict.TIMEOUT,
                persianMessage = persianMessageFor(PlaybackVerdict.TIMEOUT, hasCookies),
                reason = "${timedOutAttempt.client} ${timedOutAttempt.stage.wireName} timed out after ${timedOutAttempt.durationMs}ms",
                requiresYouTubeSignIn = false
            )
        }

        // 7. CIPHER_TOKEN secondary check (if cipher failed alongside 403 on another client)
        if (cipherOrTokenFailure != null) {
            return VerdictResult(
                verdict = PlaybackVerdict.CIPHER_TOKEN,
                persianMessage = persianMessageFor(PlaybackVerdict.CIPHER_TOKEN, hasCookies),
                reason = "${cipherOrTokenFailure.client} ${cipherOrTokenFailure.stage.wireName} failed: ${cipherOrTokenFailure.detail}",
                requiresYouTubeSignIn = false
            )
        }

        // 8. IP_BLOCKED — anonymous bot check or authenticated media 403 on matching IP family
        val botCheck = attempts.firstOrNull { a ->
            !a.ok && (a.detail.contains("LOGIN_REQUIRED", ignoreCase = true) ||
                a.detail.contains("not a bot", ignoreCase = true) ||
                a.detail.contains("SignInConfirmNotBot", ignoreCase = true))
        }
        if (botCheck != null) {
            return VerdictResult(
                verdict = PlaybackVerdict.IP_BLOCKED,
                persianMessage = persianMessageFor(PlaybackVerdict.IP_BLOCKED, hasCookies),
                reason = "YouTube bot check on VPN IP (${botCheck.client}): ${botCheck.detail.take(100)}",
                requiresYouTubeSignIn = !hasCookies
            )
        }

        val media403 = attempts.firstOrNull { !it.ok && it.httpCode == 403 }
        if (media403 != null) {
            return VerdictResult(
                verdict = PlaybackVerdict.IP_BLOCKED,
                persianMessage = persianMessageFor(PlaybackVerdict.IP_BLOCKED, hasCookies),
                reason = "${media403.client} ${media403.stage.wireName} rejected with HTTP 403",
                requiresYouTubeSignIn = false
            )
        }

        // 9. NETWORK secondary check (mixed partial network failures)
        if (hasNetworkErrors) {
            return VerdictResult(
                verdict = PlaybackVerdict.NETWORK,
                persianMessage = persianMessageFor(PlaybackVerdict.NETWORK, hasCookies),
                reason = "Network transport error during playback resolution",
                requiresYouTubeSignIn = false
            )
        }

        // 10. UNKNOWN
        val detail = attempts.lastOrNull { !it.ok }?.detail?.takeIf { it.isNotBlank() }
            ?: uncaughtError?.message
            ?: "Unclassified playback failure"
        return VerdictResult(
            verdict = PlaybackVerdict.UNKNOWN,
            persianMessage = persianMessageFor(PlaybackVerdict.UNKNOWN, hasCookies),
            reason = detail,
            requiresYouTubeSignIn = false
        )
    }

    private val URL_IP_REGEX = Regex("""urlIp=([^\s]+)""")
    private val DNS_FAMILY_REGEX = Regex("""dns=(IPv4|IPv6)""", RegexOption.IGNORE_CASE)
    private val CONN_FAMILY_REGEX = Regex("""conn=(IPv4|IPv6)""", RegexOption.IGNORE_CASE)
    private val DURATION_REGEX = Regex("""(\d+)ms""")
    private val HTTP_CODE_REGEX = Regex("""http=(\d{3}|TIMEOUT)""")

    /**
     * Classifies a single playback failure session directly from exported device log lines
     * (used by Diagnostics and unit tests against real SM-G986B logs).
     */
    fun classifyFromLogLines(lines: List<String>, hasCookies: Boolean = true): VerdictResult {
        val text = lines.joinToString("\n")
        val attempts = mutableListOf<AttemptRecord>()
        var ytcfgLoggedIn: Boolean? = null

        for (line in lines) {
            if (line.contains("NetworkOnMainThreadException") ||
                line.contains("NullPointerException") ||
                line.contains("[CRASH]")
            ) {
                return VerdictResult(
                    verdict = PlaybackVerdict.APP_BUG,
                    persianMessage = persianMessageFor(PlaybackVerdict.APP_BUG, hasCookies),
                    reason = line.trim().take(180),
                    stackTrace = line.trim(),
                    requiresYouTubeSignIn = false
                )
            }

            if (line.contains("[YTCFG]")) {
                when {
                    line.contains("logged_in=true") -> ytcfgLoggedIn = true
                    line.contains("logged_in=false") -> ytcfgLoggedIn = false
                }
            }

            val client = Regex("""client=([a-zA-Z0-9_]+)""").find(line)?.groupValues?.getOrNull(1) ?: "unknown"
            val isCookieClient = client in setOf("web_safari", "web_safari_auth", "tv_downgraded", "tv_auth", "mweb", "web", "web_auth")
            val loggedIn = when {
                line.contains("logged_in=1") || line.contains("logged_in=true") -> true
                line.contains("logged_in=0") || line.contains("logged_in=false") -> false
                else -> null
            }
            val durMs = DURATION_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val httpToken = HTTP_CODE_REGEX.find(line)?.groupValues?.getOrNull(1)
            val httpCode = httpToken?.toIntOrNull()
            val isTimeoutToken = httpToken == "TIMEOUT" || httpCode == 408

            val rawUrlIp = URL_IP_REGEX.find(line)?.groupValues?.getOrNull(1)
            val urlIpFamily = when {
                rawUrlIp.equals("IPv4", ignoreCase = true) -> IpFamily.IPV4
                rawUrlIp.equals("IPv6", ignoreCase = true) -> IpFamily.IPV6
                else -> NetDiag.detectIpFamily(rawUrlIp)
            }
            val connLabel = CONN_FAMILY_REGEX.find(line)?.groupValues?.getOrNull(1)
                ?: DNS_FAMILY_REGEX.find(line)?.groupValues?.getOrNull(1)
            val connFamily = when {
                connLabel.equals("IPv4", ignoreCase = true) -> IpFamily.IPV4
                connLabel.equals("IPv6", ignoreCase = true) -> IpFamily.IPV6
                else -> IpFamily.UNKNOWN
            }

            when {
                line.contains("[VIDEO_HTTP]") || line.contains("[HLS_CHUNK]") -> {
                    val code = httpCode ?: Regex("""HTTP (\d{3})""").find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    attempts += AttemptRecord(
                        client = client,
                        stage = if (line.contains("[VIDEO_HTTP]")) DiagnosticStage.PLAYBACK else DiagnosticStage.PROBE,
                        cookiesSent = isCookieClient && hasCookies,
                        loggedIn = loggedIn,
                        httpCode = code,
                        durationMs = durMs,
                        urlIpFamily = urlIpFamily,
                        connectedFamily = connFamily,
                        ok = code != null && code in 200..299,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("[CIPHER_COMPILE_ERR]") || line.contains("[CIPHER_ERR]") ||
                    (line.contains("[CIPHER_READY]") && line.contains("compiled=false")) -> {
                    attempts += AttemptRecord(
                        client = client,
                        stage = DiagnosticStage.CIPHER,
                        cookiesSent = isCookieClient && hasCookies,
                        ok = false,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("[POT_INIT_ERR]") || line.contains("[POT_WV_ERR]") ||
                    (line.contains("[POT]") && line.contains("mint=none")) -> {
                    attempts += AttemptRecord(
                        client = client,
                        stage = DiagnosticStage.TOKEN,
                        cookiesSent = isCookieClient && hasCookies,
                        ok = false,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("[IT_HLS]") && line.contains("fail") -> {
                    val timedOut = isTimeoutToken || durMs >= 3950L
                    attempts += AttemptRecord(
                        client = client,
                        stage = DiagnosticStage.PROBE,
                        cookiesSent = isCookieClient && hasCookies,
                        loggedIn = loggedIn,
                        timedOut = timedOut,
                        durationMs = durMs,
                        urlIpFamily = urlIpFamily,
                        connectedFamily = connFamily,
                        ok = false,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("[IT_BUDGET]") || line.contains("[IT_TIMEOUT]") || line.contains("[NP_TIMEOUT]") ||
                    line.contains("[HLS_PROBE_ERR]") && line.contains("SocketTimeoutException") ||
                    line.contains("[WATCHDOG]") && line.contains("Buffering stall") ||
                    isTimeoutToken -> {
                    attempts += AttemptRecord(
                        client = client,
                        stage = DiagnosticStage.PROBE,
                        cookiesSent = isCookieClient && hasCookies,
                        loggedIn = loggedIn,
                        timedOut = true,
                        durationMs = durMs,
                        ok = false,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("[IT_PLAYER_ERR]") || line.contains("[HTTP_ERR]") ||
                    (line.contains("[NP_ERR]") && (line.contains("UnknownHostException") || line.contains("ConnectException"))) -> {
                    attempts += AttemptRecord(
                        client = client,
                        stage = DiagnosticStage.PLAYER,
                        cookiesSent = isCookieClient && hasCookies,
                        durationMs = durMs,
                        ok = false,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("[IT_PLAYABILITY]") || line.contains("[NP_ERR]") -> {
                    attempts += AttemptRecord(
                        client = client,
                        stage = DiagnosticStage.PLAYER,
                        cookiesSent = isCookieClient && hasCookies,
                        loggedIn = loggedIn,
                        httpCode = httpCode,
                        durationMs = durMs,
                        ok = false,
                        detail = line.substringAfter("] ").take(160)
                    )
                }
                line.contains("stage=") && line.contains("client=") -> {
                    val stageStr = Regex("""stage=([a-z]+)""").find(line)?.groupValues?.getOrNull(1)
                    val stage = DiagnosticStage.entries.firstOrNull { it.wireName == stageStr } ?: DiagnosticStage.PLAYER
                    val cookiesSent = line.contains("cookies=true")
                    attempts += AttemptRecord(
                        client = client,
                        stage = stage,
                        cookiesSent = cookiesSent,
                        loggedIn = loggedIn,
                        httpCode = if (isTimeoutToken) null else httpCode,
                        timedOut = isTimeoutToken,
                        durationMs = durMs,
                        urlIpFamily = urlIpFamily,
                        connectedFamily = connFamily,
                        ok = line.contains("ok=true"),
                        detail = line.substringAfter("| ", "")
                    )
                }
            }
        }

        // Preserve any explicit cookies=false hint in [EXTRACT_START]
        val effectiveHasCookies = when {
            text.contains("cookies=false") && !text.contains("cookies=true") -> false
            else -> hasCookies
        }
        return classify(attempts = attempts, hasCookies = effectiveHasCookies, ytcfgLoggedIn = ytcfgLoggedIn)
    }
}
