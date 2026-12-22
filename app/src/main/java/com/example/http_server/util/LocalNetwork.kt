package com.example.http_server.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * This phone's address on the home network, kept up to date while the Wi-Fi changes.
 *
 * Only networks a TV can be on count: Wi-Fi, then a cable, then the phone's own
 * hotspot. Mobile data and VPNs have private addresses too, but no TV can reach them.
 */
object LocalNetwork {

    private class Link(var wifi: Boolean = false, var address: String? = null)

    private val _address = MutableStateFlow<String?>(null)
    val address: StateFlow<String?> = _address.asStateFlow()

    private val links = LinkedHashMap<Network, Link>()
    private var watching = false

    @Synchronized
    fun watch(context: Context) {
        update()
        if (watching) return
        watching = true
        val app = context.applicationContext
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        try {
            app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, callback)
        } catch (_: RuntimeException) {
            // refused on a few Android 11 phones; the list of interfaces below still works
        }
        // Android has no public event for its own hotspot, but it does send this one
        ContextCompat.registerReceiver(
            app, hotspot, IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"), ContextCompat.RECEIVER_EXPORTED,
        )
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
            change(network) { wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = change(network) {
            address = properties.linkAddresses.map { it.address }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }

        override fun onLost(network: Network) = synchronized(LocalNetwork) {
            links.remove(network)
            update()
        }
    }

    private val hotspot = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // the address is given out shortly after the hotspot is on
            Handler(Looper.getMainLooper()).postDelayed({ update() }, 2_000)
        }
    }

    @Synchronized
    private fun change(network: Network, block: Link.() -> Unit) {
        links.getOrPut(network) { Link() }.block()
        update()
    }

    @Synchronized
    private fun update() {
        val connected = links.values.filter { it.address != null }
        _address.value = (connected.firstOrNull { it.wifi } ?: connected.firstOrNull())?.address ?: ownHotspot()
    }

    private fun ownHotspot(): String? = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && HOTSPOT.containsMatchIn(it.name) }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    /** What phone makers call their Wi-Fi, USB and Bluetooth sharing. */
    private val HOTSPOT = Regex("^(wlan|swlan|softap|ap|wifi|rndis|ncm|bt-pan|br)")
}
