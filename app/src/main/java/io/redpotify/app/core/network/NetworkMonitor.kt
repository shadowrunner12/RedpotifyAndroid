package io.redpotify.app.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetworkStatus(
    val isConnected: Boolean = true,
    val isWifi: Boolean = false,
    val isVpnActive: Boolean = false
)

/**
 * Observes Android ConnectivityManager network switches (Wi-Fi <-> Mobile <-> VPN)
 * so active playback can flush stale sockets and automatically resume.
 */
class NetworkMonitor(context: Context) {

    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _status = MutableStateFlow(readCurrentStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val _networkChangedEvents = MutableSharedFlow<NetworkStatus>(extraBufferCapacity = 4)
    val networkChangedEvents: SharedFlow<NetworkStatus> = _networkChangedEvents.asSharedFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshAndNotify()
        override fun onLost(network: Network) = refreshAndNotify()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshAndNotify()
    }

    init {
        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, callback)
        }
    }

    fun readCurrentStatus(): NetworkStatus {
        val active = cm.activeNetwork ?: return NetworkStatus(isConnected = false)
        val caps = cm.getNetworkCapabilities(active) ?: return NetworkStatus(isConnected = false)
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        return NetworkStatus(isConnected = connected, isWifi = wifi, isVpnActive = vpn)
    }

    private fun refreshAndNotify() {
        val next = readCurrentStatus()
        val prev = _status.value
        _status.value = next
        if (next != prev) {
            _networkChangedEvents.tryEmit(next)
        }
    }
}
