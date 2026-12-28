package io.redpotify.app.data.youtube.potoken

import android.content.Context
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

data class WebPoTokens(
    val playerPoToken: String,
    val streamingPoToken: String,
    val sessionBinding: String
)

/**
 * Caches and refreshes BotGuard PO Tokens from a hidden [PoTokenWebView].
 * - Binds the streaming/GVS PO token to `dataSyncId` when signed in, or `visitorData` when logged out.
 * - Binds the player PO token to `videoId`.
 * - Implements NewPipeExtractor's [PoTokenProvider] so NewPipe's own WEB/MWEB fallback receives valid PO tokens.
 */
class RedpotifyPoTokenProvider(
    private val appContext: Context?,
    private val clientProvider: () -> OkHttpClient
) : PoTokenProvider {

    private val mutex = Mutex()

    @Volatile
    private var webViewBroken = false

    @Volatile
    private var generator: PoTokenWebView? = null

    @Volatile
    private var cachedSessionBinding: String? = null

    @Volatile
    private var cachedStreamingPot: String? = null

    suspend fun getPoTokens(
        videoId: String,
        sessionBinding: String,
        forceRecreate: Boolean = false
    ): WebPoTokens? {
        val ctx = appContext ?: return null
        if (webViewBroken || sessionBinding.isBlank()) return null

        val (gen, streamingPot, wasRecreated) = try {
            mutex.withLock {
                val needNewGen = generator == null || forceRecreate || generator!!.isExpired()
                if (needNewGen) {
                    generator?.closeAsync()
                    generator = PoTokenWebView.create(ctx, clientProvider)
                    cachedSessionBinding = null
                    cachedStreamingPot = null
                }
                val activeGen = generator!!
                if (cachedStreamingPot == null || cachedSessionBinding != sessionBinding) {
                    cachedStreamingPot = activeGen.generatePoToken(sessionBinding)
                    cachedSessionBinding = sessionBinding
                }
                Triple(activeGen, cachedStreamingPot!!, needNewGen)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: BadWebViewException) {
            webViewBroken = true
            PlaybackDiagnosticsLog.logError("POT_BROKEN_WV", e)
            return null
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("POT_ERR", t)
            return null
        }

        return try {
            val playerPot = gen.generatePoToken(videoId)
            WebPoTokens(
                playerPoToken = playerPot,
                streamingPoToken = streamingPot,
                sessionBinding = sessionBinding
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!wasRecreated) {
                PlaybackDiagnosticsLog.log("POT_RETRY", "Recreating PoTokenWebView after mint error")
                getPoTokens(videoId, sessionBinding, forceRecreate = true)
            } else {
                PlaybackDiagnosticsLog.logError("POT_MINT_FAIL", t)
                null
            }
        }
    }

    fun invalidate() {
        cachedSessionBinding = null
        cachedStreamingPot = null
    }

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        if (appContext == null || webViewBroken) return null
        return runCatching {
            val info = InnertubeClientRequestInfo.ofWebClient()
            info.clientInfo.clientVersion = YoutubeParsingHelper.getClientVersion()
            val visitorData = YoutubeParsingHelper.getVisitorDataFromInnertube(
                info,
                NewPipe.getPreferredLocalization(),
                NewPipe.getPreferredContentCountry(),
                YoutubeParsingHelper.getYouTubeHeaders(),
                YoutubeParsingHelper.YOUTUBEI_V1_URL,
                null,
                false
            )
            val tokens = runBlocking { getPoTokens(videoId, visitorData) } ?: return null
            PoTokenResult(visitorData, tokens.playerPoToken, tokens.streamingPoToken)
        }.onFailure {
            PlaybackDiagnosticsLog.logError("NP_POT_ERR", it)
        }.getOrNull()
    }
}
