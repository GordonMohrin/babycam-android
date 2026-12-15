package de.mohrin.babyphone.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface

object NetUtils {
    /**
     * Local IPv4 addresses that a parent on the same LAN could use, Wi-Fi interfaces first.
     * Blocking-free but does some work: call off the main thread.
     */
    fun localIpv4Addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else if (it.name.startsWith("eth")) 1 else 2 }
            .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { it.hostAddress ?: "" } }
            .filter { it.isNotEmpty() && !it.startsWith("127.") }
            .distinct()
    } catch (e: Exception) {
        Log.w("NetUtils", "listing interfaces failed", e)
        emptyList()
    }

    /** Like [localIpv4Addresses], with the prefix length (for "different Wi-Fi?" checks). */
    fun localIpv4WithPrefix(): List<LocalAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif ->
                nif.interfaceAddresses.orEmpty().mapNotNull { ia ->
                    val a = ia.address as? Inet4Address ?: return@mapNotNull null
                    val s = a.hostAddress ?: return@mapNotNull null
                    if (s.startsWith("127.")) null else LocalAddress(s, ia.networkPrefixLength.toInt())
                }
            }
    } catch (e: Exception) {
        Log.w("NetUtils", "listing interfaces failed", e)
        emptyList()
    }
}

/**
 * Wake lock + Wi-Fi lock(s) held while a unit is active. Idempotent acquire/release.
 *
 * Wi-Fi: HIGH_PERF keeps Wi-Fi out of power save with the screen off up to Android 13; on 14+
 * it is mapped to LOW_LATENCY, which only works with the screen on and the app in front.
 * We hold both where available; the continuous media stream keeps the radio busy anyway.
 */
class KeepAwakeLocks(context: Context, private val tag: String) {
    private val app = context.applicationContext
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiHighPerf: WifiManager.WifiLock? = null
    private var wifiLowLatency: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    /**
     * Acquires the requested locks. Never throws: a lock that cannot be taken (SecurityException,
     * too many locks, missing system service) is logged and skipped, so the unit degrades
     * instead of crashing with camera/microphone already in the foreground.
     * Returns false if any requested lock is missing.
     */
    @SuppressLint("WakelockTimeout")
    @Synchronized
    fun acquire(cpu: Boolean, wifi: Boolean, multicast: Boolean): Boolean {
        var ok = true
        if (cpu && wakeLock == null) {
            wakeLock = tryLock("wake") {
                val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "babyphone:$tag").apply {
                    setReferenceCounted(false)
                    acquire() // released in release(); the unit must run all night.
                }
            }
            ok = ok && wakeLock != null
        }
        val wm = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi && wifiHighPerf == null) {
            wifiHighPerf = tryLock("wifi high-perf") {
                @Suppress("DEPRECATION")
                wm!!.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "babyphone:$tag-hp").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            ok = ok && wifiHighPerf != null
        }
        if (wifi && wifiLowLatency == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            wifiLowLatency = tryLock("wifi low-latency") {
                wm!!.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "babyphone:$tag-ll").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            ok = ok && wifiLowLatency != null
        }
        if (multicast && multicastLock == null) {
            multicastLock = tryLock("multicast") {
                wm!!.createMulticastLock("babyphone:$tag-mc").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            ok = ok && multicastLock != null
        }
        return ok
    }

    private inline fun <T> tryLock(what: String, create: () -> T): T? = try {
        create()
    } catch (e: Exception) {
        // SecurityException, UnsupportedOperationException (too many locks), NPE (no Wi-Fi service)
        Log.w("KeepAwakeLocks", "[$tag] could not acquire $what lock", e)
        null
    }

    @Synchronized
    fun release() {
        quietly { wakeLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
        quietly { wifiHighPerf?.let { if (it.isHeld) it.release() } }
        wifiHighPerf = null
        quietly { wifiLowLatency?.let { if (it.isHeld) it.release() } }
        wifiLowLatency = null
        quietly { multicastLock?.let { if (it.isHeld) it.release() } }
        multicastLock = null
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.w("KeepAwakeLocks", "[$tag] release failed", e)
        }
    }

    @Synchronized
    fun describe(): String =
        "wake=${wakeLock?.isHeld == true} wifiHP=${wifiHighPerf?.isHeld == true} wifiLL=${wifiLowLatency?.isHeld == true}" +
            " multicast=${multicastLock?.isHeld == true}"
}
