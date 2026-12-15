package de.mohrin.babyphone.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.mohrin.babyphone.protocol.Protocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Registers the baby unit as `_babyphone._tcp` on the LAN.
 *
 * A failed registration (internal error at boot, Wi-Fi not up yet, ...) is retried with backoff
 * on [scheduler] for as long as the registration is wanted. [reRegister] redoes the
 * registration after a network change. The current state is exposed via [registeredName] and
 * [lastError].
 */
class NsdAdvertiser(context: Context, private val scheduler: ScheduledExecutorService) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    /** TXT `id`: lets parent units show which discovered baby units they are paired with. */
    private val deviceId = de.mohrin.babyphone.pairing.BabyPairing.ownId(context)
    private var listener: NsdManager.RegistrationListener? = null
    private var wanted = false
    private var name = ""
    private var port = 0
    private var failures = 0
    private var retry: ScheduledFuture<*>? = null

    @Volatile var registeredName: String? = null
        private set
    /** Last registration problem, null while registered or not yet failed. */
    @Volatile var lastError: String? = null
        private set

    @Synchronized
    fun register(name: String, port: Int) {
        this.name = name
        this.port = port
        wanted = true
        failures = 0
        doRegister()
    }

    /** Drops the current registration (if any) and registers again, e.g. after a network change. */
    @Synchronized
    fun reRegister() {
        if (!wanted) return
        Log.i(TAG, "re-registering after network change")
        unregisterListener()
        failures = 0
        // Give the platform a moment to process the unregistration (avoids a name conflict).
        scheduleRetry(1_000)
    }

    @Synchronized
    fun unregister() {
        wanted = false
        retry?.cancel(false)
        retry = null
        unregisterListener()
    }

    @Synchronized
    private fun doRegister() {
        if (!wanted || listener != null) return
        retry = null
        // Local copies: inside apply {} a bare `port` would resolve to NsdServiceInfo.getPort()
        // (still 0), not to this class's field, and registration fails with "The port is missing".
        val serviceNameToUse = name
        val portToUse = port
        val info = NsdServiceInfo().apply {
            serviceName = serviceNameToUse
            serviceType = Protocol.SERVICE_TYPE
            setPort(portToUse)
            setAttribute("proto", Protocol.VERSION.toString())
            setAttribute("id", deviceId)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                synchronized(this@NsdAdvertiser) {
                    if (listener !== this) return
                    registeredName = info.serviceName
                    lastError = null
                    failures = 0
                }
                Log.i(TAG, "registered as ${info.serviceName}")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "registration failed: $errorCode")
                synchronized(this@NsdAdvertiser) {
                    if (listener !== this) return
                    listener = null
                    registeredName = null
                    onFailure("registration failed (code $errorCode)")
                }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.i(TAG, "unregistered")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "unregistration failed: $errorCode")
            }
        }
        listener = l
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: RuntimeException) {
            Log.w(TAG, "registerService threw", e)
            listener = null
            onFailure("registerService threw: ${e.message}")
        }
    }

    /** Must hold the lock. */
    private fun onFailure(message: String) {
        lastError = message
        failures++
        scheduleRetry(RETRY_DELAYS_MS[(failures - 1).coerceIn(0, RETRY_DELAYS_MS.lastIndex)])
    }

    /** Must hold the lock. */
    private fun scheduleRetry(delayMs: Long) {
        if (!wanted) return
        retry?.cancel(false)
        retry = try {
            scheduler.schedule({ doRegister() }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            null // service is stopping
        }
    }

    /** Must hold the lock. */
    private fun unregisterListener() {
        val l = listener ?: return
        listener = null
        registeredName = null
        try {
            nsd.unregisterService(l)
        } catch (e: RuntimeException) {
            Log.w(TAG, "unregisterService threw", e)
        }
    }

    companion object {
        private const val TAG = "NsdAdvertiser"
        private val RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 10_000, 30_000)
    }
}

/** [id]: the baby unit's device id from its TXT record (null: older baby unit / not reported). */
data class DiscoveredUnit(val serviceName: String, val host: String, val port: Int, val id: String? = null, val proto: Int? = null)

/**
 * Browses for baby units while started. Uses registerServiceInfoCallback on API 34+ and
 * (serialized) resolveService below. Results are exposed as a [StateFlow].
 *
 * NsdManager delivers callbacks (also late ones after unregistration) to the executor we pass
 * in, so that executor lives for the whole process ([callbackExecutor]) and is never shut down.
 * Every start() opens a new generation; callbacks and retries of older generations are ignored.
 */
class NsdBrowser(context: Context) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val locks = KeepAwakeLocks(app, "nsd")
    private val _units = MutableStateFlow<List<DiscoveredUnit>>(emptyList())
    val units: StateFlow<List<DiscoveredUnit>> = _units

    private var generation = 0
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val infoCallbacks = HashMap<String, Any>() // serviceName -> ServiceInfoCallback (API 34+)
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private val resolveAttempts = HashMap<String, Int>()
    private var resolving = false
    private val found = LinkedHashMap<String, DiscoveredUnit>()

    @Synchronized
    fun start() {
        if (discoveryListener != null) return
        generation++
        // Needed for multicast reception on older platforms; harmless elsewhere.
        locks.acquire(cpu = false, wifi = false, multicast = true)
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) { Log.i(TAG, "discovery started") }
            override fun onDiscoveryStopped(serviceType: String) { Log.i(TAG, "discovery stopped") }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "start discovery failed: $errorCode")
                synchronized(this@NsdBrowser) { if (discoveryListener === this) discoveryListener = null }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { Log.w(TAG, "stop discovery failed: $errorCode") }

            override fun onServiceFound(info: NsdServiceInfo) = onFound(this, info)
            override fun onServiceLost(info: NsdServiceInfo) = onLost(this, info.serviceName)
        }
        discoveryListener = l
        try {
            nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: RuntimeException) {
            Log.w(TAG, "discoverServices threw", e)
            discoveryListener = null
        }
    }

    @Synchronized
    fun stop() {
        generation++
        discoveryListener?.let {
            try {
                nsd.stopServiceDiscovery(it)
            } catch (e: RuntimeException) {
                Log.w(TAG, "stopServiceDiscovery threw", e)
            }
        }
        discoveryListener = null
        if (Build.VERSION.SDK_INT >= 34) {
            infoCallbacks.values.forEach { unregisterInfoCallback(it) }
        }
        infoCallbacks.clear()
        resolveQueue.clear()
        resolveAttempts.clear()
        resolving = false
        found.clear()
        _units.value = emptyList()
        locks.release()
    }

    @Synchronized
    private fun onFound(listener: NsdManager.DiscoveryListener, info: NsdServiceInfo) {
        if (discoveryListener !== listener) return
        Log.i(TAG, "found ${info.serviceName}")
        resolveAttempts.remove(info.serviceName)
        track(info)
    }

    /** Must hold the lock. Starts resolving / watching [info]. */
    private fun track(info: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= 34) {
            if (infoCallbacks.containsKey(info.serviceName)) return
            registerInfoCallback(info)
        } else {
            if (resolveQueue.any { it.serviceName == info.serviceName }) return
            resolveQueue.addLast(info)
            resolveNext()
        }
    }

    @Synchronized
    private fun onLost(listener: NsdManager.DiscoveryListener, name: String) {
        if (discoveryListener !== listener) return
        lost(name)
    }

    /** Must hold the lock. */
    private fun lost(name: String) {
        Log.i(TAG, "lost $name")
        if (Build.VERSION.SDK_INT >= 34) {
            infoCallbacks.remove(name)?.let { unregisterInfoCallback(it) }
        }
        resolveAttempts.remove(name)
        if (found.remove(name) != null) publish()
    }

    /** Must hold the lock. */
    private fun onResolved(name: String, addresses: List<InetAddress>, port: Int, attributes: Map<String, ByteArray?> = emptyMap()) {
        if (discoveryListener == null) return
        resolveAttempts.remove(name)
        val host = (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress
        if (host == null) {
            found.remove(name)
        } else {
            val id = attributes["id"]?.toString(Charsets.UTF_8)?.takeIf { de.mohrin.babyphone.pairing.PairingCrypto.isValidDeviceId(it) }
            val proto = attributes["proto"]?.toString(Charsets.UTF_8)?.toIntOrNull()
            found[name] = DiscoveredUnit(name, host, port, id, proto)
        }
        publish()
    }

    private fun publish() {
        _units.value = found.values.toList()
    }

    /**
     * Must hold the lock. Retries resolving [info] after a delay, at most [MAX_RESOLVE_ATTEMPTS]
     * times; returns false when giving up.
     */
    private fun retryLater(info: NsdServiceInfo): Boolean {
        val name = info.serviceName
        val attempts = (resolveAttempts[name] ?: 0) + 1
        if (attempts >= MAX_RESOLVE_ATTEMPTS) {
            Log.w(TAG, "giving up on $name after $attempts attempts (retried when found again)")
            resolveAttempts.remove(name)
            return false
        }
        resolveAttempts[name] = attempts
        val gen = generation
        try {
            callbackExecutor.schedule({
                synchronized(this) {
                    if (gen == generation && discoveryListener != null) track(info)
                }
            }, RESOLVE_RETRY_MS, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
        }
        return true
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun resolveNext() {
        if (resolving) return
        val next = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        val gen = generation
        try {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "resolve ${info.serviceName} failed: $errorCode")
                    synchronized(this@NsdBrowser) {
                        if (gen != generation) return
                        resolving = false
                        if (discoveryListener != null) retryLater(next)
                        resolveNext()
                    }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    synchronized(this@NsdBrowser) {
                        if (gen != generation) return
                        onResolved(info.serviceName, listOfNotNull(info.host), info.port, safeAttributes(info))
                        resolving = false
                        resolveNext()
                    }
                }
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "resolveService threw", e)
            resolving = false
            retryLater(next)
            // Do not leave the rest of the queue stuck; continue asynchronously (no recursion).
            try {
                callbackExecutor.execute { synchronized(this) { if (gen == generation) resolveNext() } }
            } catch (_: RejectedExecutionException) {
            }
        }
    }

    /** Must hold the lock. */
    @RequiresApi(34)
    private fun registerInfoCallback(info: NsdServiceInfo) {
        val name = info.serviceName
        val cb = object : NsdManager.ServiceInfoCallback {
            private fun isCurrent() = infoCallbacks[name] === this

            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "info callback for $name failed: $errorCode")
                synchronized(this@NsdBrowser) {
                    if (!isCurrent()) return
                    infoCallbacks.remove(name)
                    retryLater(info)
                }
            }

            override fun onServiceUpdated(updated: NsdServiceInfo) {
                synchronized(this@NsdBrowser) {
                    if (isCurrent()) onResolved(name, updated.hostAddresses, updated.port, safeAttributes(updated))
                }
            }

            override fun onServiceLost() {
                synchronized(this@NsdBrowser) { if (isCurrent()) lost(name) }
            }

            override fun onServiceInfoCallbackUnregistered() {}
        }
        infoCallbacks[name] = cb
        try {
            nsd.registerServiceInfoCallback(info, callbackExecutor, cb)
        } catch (e: RuntimeException) {
            Log.w(TAG, "registerServiceInfoCallback threw", e)
            infoCallbacks.remove(name)
            retryLater(info)
        }
    }

    @RequiresApi(34)
    private fun unregisterInfoCallback(cb: Any) {
        try {
            nsd.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "unregisterServiceInfoCallback threw", e)
        }
    }

    private fun safeAttributes(info: NsdServiceInfo): Map<String, ByteArray?> = try {
        info.attributes ?: emptyMap()
    } catch (e: RuntimeException) {
        emptyMap()
    }

    companion object {
        private const val TAG = "NsdBrowser"
        private const val MAX_RESOLVE_ATTEMPTS = 4
        private const val RESOLVE_RETRY_MS = 1_000L

        /**
         * Process-lifetime callback executor + retry timer. Deliberately never shut down:
         * NsdManager may still dispatch (e.g. onServiceInfoCallbackUnregistered) after stop(),
         * and a rejected dispatch would throw on NsdManager's internal thread.
         */
        private val callbackExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "nsd-browser").apply { isDaemon = true }
        }
    }
}
