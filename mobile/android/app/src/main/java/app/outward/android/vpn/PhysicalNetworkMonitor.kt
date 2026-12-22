package app.outward.android.vpn

import android.content.Context
import android.net.*
import android.os.Handler
import android.os.Looper

/** Physical networks only. Callback objects are the source of truth; no synchronous
 * capability/link queries inside callbacks and no process-wide network binding. */
internal class PhysicalNetworkMonitor(context: Context, private val changed: (Selected?, String) -> Unit) {
    data class Selected(val network: Network, val links: LinkProperties, val caps: NetworkCapabilities) {
        val metered get() = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val key get() = listOf(network.networkHandle, links.interfaceName, links.linkAddresses, links.dnsServers, links.routes,
            links.mtu, metered).joinToString("|")
    }
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val caps = mutableMapOf<Network, NetworkCapabilities>()
    private val links = mutableMapOf<Network, LinkProperties>()
    @Volatile var current: Selected? = null
        private set
    @Volatile var unavailableReason: String = "NETWORK_UNAVAILABLE"
        private set
    private var registered = false
    private var requested = false
    private val demand = object : ConnectivityManager.NetworkCallback() {}
    private var delivered = ""
    private var pendingKey: String? = null
    private val deliver = Runnable {
        val chosen = current
        val reason = unavailableReason
        val key = chosen?.key ?: reason
        if (key != delivered) { delivered = key; changed(chosen, reason) }
    }
    private fun update() {
        unavailableReason = if (caps.values.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) }) "CAPTIVE_PORTAL" else "NETWORK_UNAVAILABLE"
        val candidates = caps.mapNotNull { (network, capabilities) -> links[network]?.let { Selected(network, it, capabilities) } }
            .filter { it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED) && !it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) &&
                it.links.interfaceName != null && it.links.linkAddresses.isNotEmpty() }
        current = candidates.sortedWith(compareByDescending<Selected> { it.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
            .thenByDescending { when { it.caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 3; it.caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 2; else -> 1 } }
            .thenBy { it.network.networkHandle }).firstOrNull()
        val key = current?.key ?: unavailableReason
        if (key == pendingKey) return // Signal/bandwidth updates cannot postpone a pending handover.
        pendingKey = key
        main.removeCallbacks(deliver)
        // Loss is immediate. A new link settles before resetting live connections.
        if (current == null) deliver.run() else main.postDelayed(deliver, 700)
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = Unit
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { caps[network] = NetworkCapabilities(capabilities); update() }
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) { links[network] = properties; update() }
        override fun onLost(network: Network) { caps.remove(network); links.remove(network); update() }
    }
    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (registered) return
        cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback, main)
        registered = true
        // A VPN can remain the system default while its old Wi-Fi is gone. Keep
        // one best physical INTERNET request so Android can bring cellular up;
        // a passive observer alone does not demand a replacement network.
        cm.requestNetwork(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), demand, main)
        requested = true
        cm.allNetworks.forEach { network ->
            cm.getNetworkCapabilities(network)?.let { caps[network] = NetworkCapabilities(it) }
            cm.getLinkProperties(network)?.let { links[network] = it }
        }
        update()
    }
    fun close() {
        main.removeCallbacks(deliver)
        if (registered) { cm.unregisterNetworkCallback(callback); registered = false }
        if (requested) { cm.unregisterNetworkCallback(demand); requested = false }
        caps.clear(); links.clear(); current = null; pendingKey = null; delivered = ""
    }
}
