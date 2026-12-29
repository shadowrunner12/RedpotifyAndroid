package io.redpotify.app.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLDecoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class IpFamily(val label: String) {
    IPV4("IPv4"),
    IPV6("IPv6"),
    UNKNOWN("unknown");

    fun oppositeFamilyMode(): FamilyMode? = when (this) {
        IPV4 -> FamilyMode.IPV6_ONLY
        IPV6 -> FamilyMode.IPV4_ONLY
        UNKNOWN -> null
    }

    fun toFamilyMode(): FamilyMode? = when (this) {
        IPV4 -> FamilyMode.IPV4_ONLY
        IPV6 -> FamilyMode.IPV6_ONLY
        UNKNOWN -> null
    }
}

object NetDiag {
    private val resolved = ConcurrentHashMap<String, String>()
    private val connectedFamilies = ConcurrentHashMap<String, IpFamily>()

    @Volatile
    var lastFailure: String? = null

    fun noteResolved(host: String, source: String, addresses: List<InetAddress>) {
        val lower = host.lowercase()
        resolved[lower] = "$source ${addresses.take(2).joinToString { it.hostAddress.orEmpty() }}"
        val first = addresses.firstOrNull()
        if (first != null && !connectedFamilies.containsKey(lower)) {
            connectedFamilies[lower] = addressToFamily(first)
        }
    }

    fun noteConnected(host: String, address: InetAddress?) {
        if (address == null) return
        connectedFamilies[host.lowercase()] = addressToFamily(address)
    }

    fun noteConnectedFamily(host: String, family: IpFamily) {
        if (family != IpFamily.UNKNOWN) {
            connectedFamilies[host.lowercase()] = family
        }
    }

    fun connectedFamilyFor(host: String): IpFamily =
        connectedFamilies[host.lowercase()] ?: IpFamily.UNKNOWN

    fun resolvedFor(host: String): String = resolved[host.lowercase()] ?: "?"

    fun snapshot(): Map<String, String> = resolved.toMap()

    fun clear() {
        resolved.clear()
        connectedFamilies.clear()
        lastFailure = null
    }

    fun addressToFamily(address: InetAddress?): IpFamily = when (address) {
        is Inet4Address -> IpFamily.IPV4
        is Inet6Address -> IpFamily.IPV6
        else -> IpFamily.UNKNOWN
    }

    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    fun detectIpFamily(rawIp: String?): IpFamily {
        if (rawIp.isNullOrBlank()) return IpFamily.UNKNOWN
        val decoded = runCatching { URLDecoder.decode(rawIp.trim(), "UTF-8") }
            .getOrDefault(rawIp.trim())
            .removePrefix("[")
            .removeSuffix("]")
        return when {
            decoded.contains(":") -> IpFamily.IPV6
            IPV4_REGEX.matches(decoded) -> IpFamily.IPV4
            else -> IpFamily.UNKNOWN
        }
    }
}

enum class FamilyMode(val label: String) {
    IPV4_ONLY("IPv4 only"),
    IPV6_ONLY("IPv6 only"),
    AUTO("IPv4 first")
}

class FamilyOverrideDns(
    val delegate: RedpotifyDns,
    val overrideMode: FamilyMode
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        delegate.lookupWithFamily(hostname, overrideMode)
}

/**
 * Iran/VPN-resilient DNS resolver ported from RedTube's GoogleVideoDns and applied across
 * Spotify, YouTube/googlevideo, LRCLIB, SponsorBlock, Coil images, and GitHub Releases:
 * 1. Preserves v2rayNG / sing-box FakeDNS (`198.18.0.0/15`, `fc00::/18`) untouched when active.
 * 2. Filters poisoned / private / bogon answers (e.g. Iran `10.10.34.34-36` in `10.0.0.0/8`,
 *    RFC-1918, CGNAT `100.64.0.0/10`, loopback) and falls back to DoH on any host.
 * 3. For `*.googlevideo.com` (when FakeDNS is inactive), queries domain-based DoH first so
 *    V2Ray split-routing tunnels the DNS lookup and returns foreign edge nodes.
 * 4. Supports per-host IP family pinning (matching `ip=` in googlevideo URLs) and per-request
 *    address-family overrides (`forFamily`) for opposite-family player retry without mutating
 *    global user DNS preferences.
 */
class RedpotifyDns(
    private val systemDns: Dns = Dns.SYSTEM,
    private val dohFetcher: ((host: String, ipv6: Boolean) -> List<InetAddress>)? = null
) : Dns {

    @Volatile
    var mode: FamilyMode = FamilyMode.IPV4_ONLY
        private set

    fun rotate(): String {
        mode = when (mode) {
            FamilyMode.IPV4_ONLY -> FamilyMode.IPV6_ONLY
            FamilyMode.IPV6_ONLY -> FamilyMode.AUTO
            FamilyMode.AUTO -> FamilyMode.IPV4_ONLY
        }
        cache.clear()
        return mode.label
    }

    fun setMode(newMode: FamilyMode) {
        mode = newMode
        cache.clear()
    }

    private data class HostPin(val mode: FamilyMode, val expiresAtMs: Long)
    private val pinnedHostFamilies = ConcurrentHashMap<String, HostPin>()

    /**
     * Pins a media host (e.g. `rr3---sn-xxx.googlevideo.com`) to match the IP family encoded in
     * the stream/HLS URL's `ip=` parameter so ExoPlayer and probes avoid IP family mismatch 403s.
     */
    fun pinHostFamily(host: String, family: IpFamily, ttlMs: Long = HOST_PIN_TTL_MS) {
        val m = family.toFamilyMode() ?: return
        pinnedHostFamilies[host.lowercase()] = HostPin(m, System.currentTimeMillis() + ttlMs)
    }

    fun pinnedModeFor(host: String): FamilyMode? {
        val lower = host.lowercase()
        val pin = pinnedHostFamilies[lower] ?: return null
        if (pin.expiresAtMs <= System.currentTimeMillis()) {
            pinnedHostFamilies.remove(lower)
            return null
        }
        return pin.mode
    }

    /** Returns a lightweight [Dns] delegating to this resolver with a fixed [overrideMode]. */
    fun forFamily(overrideMode: FamilyMode): Dns = FamilyOverrideDns(this, overrideMode)

    private fun List<InetAddress>.byMode(effectiveMode: FamilyMode): List<InetAddress> = when (effectiveMode) {
        FamilyMode.IPV4_ONLY -> filterIsInstance<Inet4Address>().ifEmpty { this }
        FamilyMode.IPV6_ONLY -> filterIsInstance<Inet6Address>().ifEmpty { this }
        FamilyMode.AUTO -> sortedBy { if (it is Inet4Address) 0 else 1 }
    }

    private fun List<InetAddress>.strictForMode(effectiveMode: FamilyMode): List<InetAddress> = when (effectiveMode) {
        FamilyMode.IPV4_ONLY -> filterIsInstance<Inet4Address>()
        FamilyMode.IPV6_ONLY -> filterIsInstance<Inet6Address>()
        FamilyMode.AUTO -> sortedBy { if (it is Inet4Address) 0 else 1 }
    }

    private class Entry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    private val bootstrapDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val raw = runCatching { systemDns.lookup(hostname) }.getOrElse { emptyList() }
            val fake = raw.filter { isFakeDns(it) }
            if (fake.isNotEmpty()) {
                return fake.distinct().byMode(mode)
            }
            val clean = raw.filterNot { isPoisonedOrPrivate(it) }
            val fallbacks = BOOTSTRAP_IPS[hostname.lowercase()].orEmpty().mapNotNull { ip ->
                runCatching { InetAddress.getByName(ip) }.getOrNull()
            }
            val combined = (clean + fallbacks).distinct().byMode(mode)
            if (combined.isEmpty()) throw UnknownHostException(hostname)
            return combined
        }
    }

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(bootstrapDns)
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> =
        lookupWithFamily(hostname, pinnedModeFor(hostname))

    fun lookupWithFamily(hostname: String, overrideMode: FamilyMode?): List<InetAddress> {
        val lowerHost = hostname.lowercase()
        val effectiveMode = overrideMode ?: mode
        val strictOverride = overrideMode != null && overrideMode != FamilyMode.AUTO

        // Never block explicit localhost (manual proxy / MockWebServer in tests)
        if (lowerHost == "localhost" || lowerHost == "127.0.0.1" || lowerHost == "::1") {
            return systemDns.lookup(hostname)
        }

        val isGoogleVideo = lowerHost == "googlevideo.com" || lowerHost.endsWith(".googlevideo.com")
        val rawSystem = runCatching { systemDns.lookup(hostname) }.getOrElse { emptyList() }

        // 1. Preserve FakeDNS untouched (unless an explicit opposite-family override requires real A/AAAA via DoH)
        val fakeIps = rawSystem.filter { isFakeDns(it) }
        if (fakeIps.isNotEmpty()) {
            val strictFake = fakeIps.distinct().strictForMode(effectiveMode)
            if (!strictOverride || strictFake.isNotEmpty()) {
                val filtered = fakeIps.distinct().byMode(effectiveMode)
                NetDiag.noteResolved(lowerHost, "${effectiveMode.label}/fakedns", filtered)
                return filtered
            }
        }

        // 2. Strip poisoned / private / bogon IPs (e.g. Iran 10.10.34.x)
        val cleanSystem = rawSystem.filterNot { isPoisonedOrPrivate(it) }.distinct()

        // 3. For *.googlevideo.com (or explicit family override when system lacks that family) query DoH first
        val systemHasDesiredFamily = cleanSystem.strictForMode(effectiveMode).isNotEmpty()
        val canUseDoh = dohFetcher != null || systemDns === Dns.SYSTEM
        val shouldUseDohFirst = canUseDoh && (isGoogleVideo || (strictOverride && !systemHasDesiredFamily))
        if (shouldUseDohFirst) {
            val remote = resolveOverHttps(lowerHost, effectiveMode, allowOtherFamilyFallback = !strictOverride)
            if (remote.isNotEmpty()) {
                val filtered = remote.distinct().byMode(effectiveMode)
                NetDiag.noteResolved(lowerHost, "${effectiveMode.label}/doh", filtered)
                return filtered
            }
        }

        if (cleanSystem.isNotEmpty()) {
            val strictSys = cleanSystem.strictForMode(effectiveMode)
            if (!strictOverride || strictSys.isNotEmpty()) {
                val filtered = if (strictSys.isNotEmpty()) strictSys else cleanSystem.byMode(effectiveMode)
                NetDiag.noteResolved(lowerHost, "${effectiveMode.label}/system", filtered)
                return filtered
            }
        }

        // 4. System DNS failed or returned only poisoned IPs: fall back to DoH for ANY host
        val remoteFallback = if (canUseDoh) {
            resolveOverHttps(lowerHost, effectiveMode, allowOtherFamilyFallback = true)
        } else {
            emptyList()
        }
        val all = remoteFallback.distinct().byMode(effectiveMode)
        if (all.isEmpty()) {
            if (cleanSystem.isNotEmpty()) {
                val fallback = cleanSystem.byMode(effectiveMode)
                NetDiag.noteResolved(lowerHost, "${effectiveMode.label}/system", fallback)
                return fallback
            }
            throw UnknownHostException(hostname)
        }
        NetDiag.noteResolved(lowerHost, "${effectiveMode.label}/doh", all)
        return all
    }

    private fun resolveOverHttps(
        host: String,
        effectiveMode: FamilyMode,
        allowOtherFamilyFallback: Boolean
    ): List<InetAddress> {
        val now = System.currentTimeMillis()
        val wantV6 = effectiveMode == FamilyMode.IPV6_ONLY
        val key = if (wantV6) "$host#6" else "$host#4"
        cache[key]?.takeIf { it.expiresAtMs > now }?.let { return it.addresses }

        val custom = dohFetcher
        if (custom != null) {
            val primary = runCatching { custom(host, wantV6) }.getOrNull().orEmpty()
                .filterNot { isPoisonedOrPrivate(it) }
            if (primary.isNotEmpty()) {
                cache[key] = Entry(primary, now + CACHE_MS)
                return primary
            }
            if (!allowOtherFamilyFallback) return emptyList()
            val secondary = runCatching { custom(host, !wantV6) }.getOrNull().orEmpty()
                .filterNot { isPoisonedOrPrivate(it) }
            if (secondary.isNotEmpty()) {
                cache[key] = Entry(secondary, now + CACHE_MS)
                return secondary
            }
            return emptyList()
        }

        for (endpoint in ENDPOINTS) {
            val found = runCatching { queryDoh(endpoint, host, wantV6) }.getOrNull().orEmpty()
                .filterNot { isPoisonedOrPrivate(it) }
            if (found.isNotEmpty()) {
                cache[key] = Entry(found, now + CACHE_MS)
                return found
            }
        }
        if (!allowOtherFamilyFallback) return emptyList()
        for (endpoint in ENDPOINTS) {
            val found = runCatching { queryDoh(endpoint, host, !wantV6) }.getOrNull().orEmpty()
                .filterNot { isPoisonedOrPrivate(it) }
            if (found.isNotEmpty()) {
                cache[key] = Entry(found, now + CACHE_MS)
                return found
            }
        }
        return emptyList()
    }

    private fun queryDoh(endpoint: String, host: String, ipv6: Boolean): List<InetAddress> {
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("name", host)
            .addQueryParameter("type", if (ipv6) "AAAA" else "A")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .header("User-Agent", "Mozilla/5.0")
            .build()
        dohClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val root = Json.parseToJsonElement(response.body?.string().orEmpty()) as? JsonObject
                ?: return emptyList()
            val answers = root["Answer"] as? JsonArray ?: return emptyList()
            return answers.mapNotNull { element ->
                val record = element as? JsonObject ?: return@mapNotNull null
                if (record["type"]?.jsonPrimitive?.intOrNull != (if (ipv6) 28 else 1)) return@mapNotNull null
                val ip = record["data"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                runCatching { InetAddress.getByName(ip) }.getOrNull()
            }
        }
    }

    fun clear() {
        cache.clear()
        pinnedHostFamilies.clear()
    }

    companion object {
        private const val CACHE_MS = 5 * 60 * 1000L
        private const val HOST_PIN_TTL_MS = 10 * 60 * 1000L

        private val ENDPOINTS = listOf(
            "https://dns.google/resolve",
            "https://cloudflare-dns.com/dns-query"
        )

        private val BOOTSTRAP_IPS = mapOf(
            "dns.google" to listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888"),
            "cloudflare-dns.com" to listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111")
        )

        /** Detects Xray / v2rayNG / sing-box FakeDNS pools (`198.18.0.0/15` and `fc00::/18`). */
        fun isFakeDns(address: InetAddress): Boolean {
            val raw = address.address
            return when (raw.size) {
                4 -> (raw[0].toInt() and 0xFF) == 198 && ((raw[1].toInt() and 0xFF) and 0xFE) == 18
                16 -> (raw[0].toInt() and 0xFF) == 0xFC && ((raw[1].toInt() and 0xFF) and 0xC0) == 0
                else -> false
            }
        }

        /** Detects poisoned / private / non-public DNS answers (e.g. Iran `10.10.34.34-36`). */
        fun isPoisonedOrPrivate(address: InetAddress): Boolean {
            if (isFakeDns(address)) return false
            if (address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            val raw = address.address
            if (raw.size == 4) {
                val b0 = raw[0].toInt() and 0xFF
                val b1 = raw[1].toInt() and 0xFF
                if (b0 == 0) return true
                if (b0 == 100 && (b1 and 0xC0) == 64) return true
            }
            return false
        }
    }
}
