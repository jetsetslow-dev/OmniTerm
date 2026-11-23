package com.jetsetslow.omniterm.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap

/**
 * The phone's Wi-Fi and Ethernet networks as Android reports them, for [LanNetwork]: each one's
 * IPv4 address and prefix length, and whether it is the network Android routes the app over. A
 * VPN is never listed, and mobile data is not asked for. Read once, when a scan starts.
 */
object AndroidLanLinks {
    /** How long Android has to report the networks it has: it does at once, on registering. */
    private const val REPORT_MS = 300L

    suspend fun read(context: Context): List<LanNetwork.Link> {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val kinds = ConcurrentHashMap<Network, LanNetwork.Kind>()
        val links = ConcurrentHashMap<Network, LinkProperties>()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            // A LAN without internet access is still the LAN to scan.
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                kinds[network] = kind(capabilities)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                links[network] = linkProperties
            }
        }
        val registered = runCatching { connectivity.registerNetworkCallback(request, callback) }.isSuccess
        if (registered) {
            try {
                delay(REPORT_MS)
            } finally {
                runCatching { connectivity.unregisterNetworkCallback(callback) }
            }
        }
        val active = connectivity.activeNetwork
        return links.flatMap { (network, properties) ->
            val kind = kinds[network] ?: return@flatMap emptyList()
            properties.linkAddresses.filter { it.address is Inet4Address }.mapNotNull { address ->
                address.address.hostAddress?.let { LanNetwork.Link(kind, it, address.prefixLength, active = network == active) }
            }
        }
    }

    private fun kind(capabilities: NetworkCapabilities): LanNetwork.Kind = when {
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> LanNetwork.Kind.VPN
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> LanNetwork.Kind.CELLULAR
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> LanNetwork.Kind.ETHERNET
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> LanNetwork.Kind.WIFI
        else -> LanNetwork.Kind.OTHER
    }
}
