package app.cleantorrent

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/** Pauses everything when "Wi-Fi only" is on and the phone is on mobile data. */
object NetworkWatcher {
    private var registered = false
    private var lastCaps: NetworkCapabilities? = null
    private lateinit var appContext: Context

    fun start(context: Context) {
        if (registered) return
        appContext = context.applicationContext
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        lastCaps = cm.getNetworkCapabilities(cm.activeNetwork)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                lastCaps = caps; evaluate()
            }
            override fun onLost(network: Network) {
                lastCaps = null; evaluate()
            }
        })
        registered = true
        evaluate()
    }

    /** Re-check after the setting changes. */
    fun evaluate() {
        if (!registered) return
        val caps = lastCaps
        val onWifi = caps != null && (
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            )
        val allowed = !Prefs(appContext).wifiOnly || onWifi
        TorrentEngine.setNetworkAllowed(allowed)
    }
}
