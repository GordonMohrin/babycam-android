package de.mohrin.babyphone.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log

/**
 * Watches the default network. [onChange] is called (on a ConnectivityManager thread) whenever
 * a network becomes available or its addresses change, so the parent can retry at once instead
 * of waiting for its backoff. [usable] is true while the default network is Wi-Fi or Ethernet.
 */
class NetworkWatch(context: Context, private val onChange: (reason: String) -> Unit) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    @Volatile var usable: Boolean = true
        private set
    @Volatile var transport: String = "unknown"
        private set
    private var lastNetwork: Network? = null
    private var lastAddresses: String = ""
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val changed = synchronized(this@NetworkWatch) {
                val c = network != lastNetwork
                lastNetwork = network
                c
            }
            if (changed) {
                Log.i(TAG, "network available: $network")
                onChange("network available")
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            synchronized(this@NetworkWatch) { if (lastNetwork == null) lastNetwork = network }
            val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                else -> "other"
            }
            if (wifi != usable) {
                usable = wifi
                Log.i(TAG, "default network is now $transport")
                if (wifi) onChange("wifi back")
            }
        }

        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
            val addrs = lp.linkAddresses.joinToString(",") { it.toString() }
            val reason = synchronized(this@NetworkWatch) {
                val r = classifyAddressChange(lastAddresses, addrs)
                lastAddresses = addrs
                r
            }
            if (reason != null) {
                Log.i(TAG, "$reason: $addrs")
                onChange(reason)
            }
        }

        override fun onLost(network: Network) {
            // Only the loss of the CURRENT default network makes this phone offline: a late
            // onLost for the previous network after a Wi-Fi to Wi-Fi handover must not.
            val current = synchronized(this@NetworkWatch) {
                val c = network == lastNetwork || lastNetwork == null
                if (c) {
                    lastNetwork = null
                    lastAddresses = ""
                }
                c
            }
            Log.i(TAG, "network lost: $network (current=$current)")
            if (!current) return
            usable = false
            transport = "none"
        }
    }

    fun start() {
        if (registered || cm == null) return
        try {
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            usable = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            transport = if (caps == null) "none" else if (usable) "wifi" else "other"
        } catch (e: RuntimeException) {
            Log.w(TAG, "initial network state unknown", e)
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            registered = true
        } catch (e: RuntimeException) {
            // e.g. TooManyRequestsException / SecurityException: keep working without callbacks.
            Log.w(TAG, "registerDefaultNetworkCallback failed", e)
        }
    }

    fun stop() {
        if (!registered) return
        registered = false
        try {
            cm?.unregisterNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "unregisterNetworkCallback failed", e)
        }
    }

    companion object {
        private const val TAG = "NetworkWatch"

        /** A link address was removed or replaced: existing sockets may be dead. */
        const val REASON_ADDRESSES_CHANGED = "addresses changed"
        /** Link addresses were only added (e.g. IPv6 after IPv4): existing sockets keep working. */
        const val REASON_ADDRESSES_ADDED = "addresses added"

        /**
         * Compares two comma-separated address lists. Null = nothing to report (no previous list,
         * or no change). Pure, unit-tested.
         */
        fun classifyAddressChange(old: String, new: String): String? {
            if (old.isEmpty() || old == new) return null
            val before = old.split(',').filter { it.isNotBlank() }.toSet()
            val after = new.split(',').filter { it.isNotBlank() }.toSet()
            if (before == after) return null
            return if (after.containsAll(before)) REASON_ADDRESSES_ADDED else REASON_ADDRESSES_CHANGED
        }
    }
}
