package io.redpotify.app.core.network

import io.redpotify.app.domain.model.ProxyConfig
import io.redpotify.app.domain.model.ProxyMode
import io.redpotify.app.domain.model.ProxyProtocol
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.concurrent.TimeUnit

enum class NetworkTarget {
    SPOTIFY,
    AUDIO
}

/**
 * Exponential backoff retry interceptor for idempotent requests and transient VPN drops.
 * Does NOT retry non-idempotent POST writes unless explicitly retried at the caller layer.
 */
class RetryBackoffInterceptor(
    private val maxRetries: Int = 2,
    private val initialDelayMs: Long = 350L,
    private val sleepFn: (Long) -> Unit = { Thread.sleep(it) }
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val isIdempotent = request.method in setOf("GET", "HEAD", "OPTIONS")
        var attempt = 0
        var lastException: IOException? = null

        while (attempt <= maxRetries) {
            try {
                val response = chain.proceed(request)
                val retryableStatus = response.code == 429 || response.code in 502..504
                if (!retryableStatus || !isIdempotent || attempt == maxRetries) {
                    return response
                }
                val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
                response.close()
                val waitMs = if (retryAfterSec != null) {
                    (retryAfterSec * 1000L).coerceIn(300L, 4000L)
                } else {
                    initialDelayMs * (1L shl attempt)
                }
                sleepFn(waitMs)
            } catch (e: IOException) {
                lastException = e
                if (!isIdempotent || attempt == maxRetries) {
                    throw e
                }
                sleepFn(initialDelayMs * (1L shl attempt))
            }
            attempt++
        }
        throw lastException ?: IOException("Request failed after $maxRetries retries")
    }
}

/**
 * Central OkHttp factory applying RedpotifyDns, proxy routing (Direct / System / Manual / Split),
 * SOCKS5/HTTP authentication, and retry backoff across Spotify, YouTube, lyrics, images, and updater.
 */
class NetworkFactory(
    val dns: RedpotifyDns = RedpotifyDns()
) {
    private val lock = Any()
    private var currentConfig: ProxyConfig = ProxyConfig()
    private var spotifyClientCache: OkHttpClient? = null
    private var audioClientCache: OkHttpClient? = null
    private var audioClientNoRetryCache: OkHttpClient? = null

    fun updateProxyConfig(config: ProxyConfig) {
        synchronized(lock) {
            if (currentConfig == config && spotifyClientCache != null && audioClientCache != null) return
            currentConfig = config
            spotifyClientCache?.connectionPool?.evictAll()
            audioClientCache?.connectionPool?.evictAll()
            audioClientNoRetryCache?.connectionPool?.evictAll()
            spotifyClientCache = null
            audioClientCache = null
            audioClientNoRetryCache = null
            configureSocksAuthenticator(config)
        }
    }

    fun getConfig(): ProxyConfig = synchronized(lock) { currentConfig }

    fun spotifyClient(): OkHttpClient = synchronized(lock) {
        spotifyClientCache ?: buildClient(currentConfig, NetworkTarget.SPOTIFY).also {
            spotifyClientCache = it
        }
    }

    fun audioClient(): OkHttpClient = synchronized(lock) {
        audioClientCache ?: buildClient(currentConfig, NetworkTarget.AUDIO).also {
            audioClientCache = it
        }
    }

    fun audioClientNoRetry(): OkHttpClient = synchronized(lock) {
        audioClientNoRetryCache ?: stripRetryInterceptor(audioClient()).also {
            audioClientNoRetryCache = it
        }
    }

    fun resetConnections() {
        synchronized(lock) {
            dns.clear()
            spotifyClientCache?.connectionPool?.evictAll()
            audioClientCache?.connectionPool?.evictAll()
            audioClientNoRetryCache?.connectionPool?.evictAll()
        }
    }

    fun rotateAddressFamily(): String {
        val label = dns.rotate()
        resetConnections()
        return label
    }

    fun buildClient(config: ProxyConfig, target: NetworkTarget): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .dns(dns)
            .eventListenerFactory {
                object : okhttp3.EventListener() {
                    override fun connectEnd(
                        call: okhttp3.Call,
                        inetSocketAddress: InetSocketAddress,
                        proxy: Proxy,
                        protocol: okhttp3.Protocol?
                    ) {
                        NetDiag.noteConnected(call.request().url.host, inetSocketAddress.address)
                    }
                }
            }
            .connectionPool(ConnectionPool(8, 90, TimeUnit.SECONDS))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(if (target == NetworkTarget.AUDIO) 30 else 20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(RetryBackoffInterceptor(maxRetries = 2))

        if (target == NetworkTarget.SPOTIFY) {
            builder.callTimeout(25, TimeUnit.SECONDS)
        }

        applyProxy(builder, config, target)
        return builder.build()
    }

    companion object {
        fun stripRetryInterceptor(base: OkHttpClient): OkHttpClient {
            val builder = base.newBuilder()
            builder.interceptors().removeAll { it is RetryBackoffInterceptor }
            builder.retryOnConnectionFailure(false)
            return builder.build()
        }

        fun unwrapRedpotifyDns(dns: okhttp3.Dns): RedpotifyDns? = when (dns) {
            is RedpotifyDns -> dns
            is FamilyOverrideDns -> dns.delegate
            else -> null
        }

        /**
         * Returns a derived [OkHttpClient] bound to [overrideMode] (IPv4-only or IPv6-only) when
         * [base] uses [RedpotifyDns] (including nested [FamilyOverrideDns]), with a fresh
         * connection pool so stale opposite-family sockets are never reused.
         */
        fun withFamilyMode(base: OkHttpClient, overrideMode: FamilyMode?): OkHttpClient {
            if (overrideMode == null) return base
            val customDns = unwrapRedpotifyDns(base.dns) ?: return base
            return base.newBuilder()
                .dns(customDns.forFamily(overrideMode))
                .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
                .build()
        }

        fun withIpFamily(base: OkHttpClient, family: IpFamily): OkHttpClient =
            withFamilyMode(base, family.toFamilyMode())
    }

    private fun applyProxy(
        builder: OkHttpClient.Builder,
        config: ProxyConfig,
        target: NetworkTarget
    ) {
        when (config.mode) {
            ProxyMode.DIRECT -> {
                builder.proxy(Proxy.NO_PROXY)
            }
            ProxyMode.SYSTEM -> {
                // Inherit Android system / VPN / v2rayNG TUN routing
            }
            ProxyMode.MANUAL -> {
                val useSplitAudio = target == NetworkTarget.AUDIO && config.splitRouting
                if (useSplitAudio && config.audioProxyDirect) {
                    builder.proxy(Proxy.NO_PROXY)
                    return
                }
                val proto = if (useSplitAudio && config.audioProxyHost.isNotBlank()) {
                    config.audioProxyProtocol
                } else {
                    config.protocol
                }
                val host = if (useSplitAudio && config.audioProxyHost.isNotBlank()) {
                    config.audioProxyHost.trim()
                } else {
                    config.host.trim()
                }
                val port = if (useSplitAudio && config.audioProxyHost.isNotBlank()) {
                    config.audioProxyPort
                } else {
                    config.port
                }

                if (host.isNotEmpty() && port in 1..65535) {
                    val proxyType = when (proto) {
                        ProxyProtocol.HTTP -> Proxy.Type.HTTP
                        ProxyProtocol.SOCKS5 -> Proxy.Type.SOCKS
                    }
                    // createUnresolved preserves remote hostname DNS resolution over SOCKS5
                    val addr = InetSocketAddress.createUnresolved(host, port)
                    builder.proxy(Proxy(proxyType, addr))
                    if (proto == ProxyProtocol.HTTP && config.username.isNotBlank()) {
                        val cred = Credentials.basic(config.username, config.password)
                        builder.proxyAuthenticator(Authenticator { _, response ->
                            if (response.request.header("Proxy-Authorization") != null) return@Authenticator null
                            response.request.newBuilder()
                                .header("Proxy-Authorization", cred)
                                .build()
                        })
                    }
                }
            }
        }
    }

    private fun configureSocksAuthenticator(config: ProxyConfig) {
        if (config.mode == ProxyMode.MANUAL &&
            config.protocol == ProxyProtocol.SOCKS5 &&
            config.username.isNotBlank()
        ) {
            java.net.Authenticator.setDefault(object : java.net.Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication {
                    return PasswordAuthentication(config.username, config.password.toCharArray())
                }
            })
        } else {
            java.net.Authenticator.setDefault(null)
        }
    }
}
