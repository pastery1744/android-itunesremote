package app.musicremote.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/** Bonjour via NsdManager: advertise `_touch-remote._tcp` for pairing, find Music's `_touch-able._tcp`. */
class Nsd(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val resolveLock = Mutex()

    data class Endpoint(val host: String, val port: Int)

    /** Advertise this phone as a Remote. Returns a handle; call [Advert.stop] when pairing ends. */
    fun advertiseRemote(pairId: String, port: Int, deviceName: String): Advert {
        val info = NsdServiceInfo().apply {
            serviceName = pairId
            serviceType = "_touch-remote._tcp"
            setPort(port)
            setAttribute("txtvers", "1")
            setAttribute("DvNm", deviceName)
            setAttribute("RemV", "10000")
            setAttribute("DvTy", "iPod")
            setAttribute("RemN", "Remote")
            setAttribute("Pair", pairId)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "remote advert registered") }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { Log.w(TAG, "advert failed $code") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return Advert { runCatching { nsd.unregisterService(listener) } }
    }

    fun interface Advert { fun stop() }

    /**
     * Browse `_touch-able._tcp` for up to [timeoutMs] and resolve the instance named [serviceName]
     * (the library id Music sent during pairing). Null if it is not on the network: computer asleep or
     * off, Music closed, or a different network.
     */
    suspend fun findLibrary(serviceName: String, timeoutMs: Long = 6000): Endpoint? {
        val found = CompletableDeferred<NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) { found.completeExceptionally(IllegalStateException("discovery failed $code")) }
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName.equals(serviceName, ignoreCase = true)) found.complete(info)
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
        }
        nsd.discoverServices("_touch-able._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        return try {
            val info = withTimeoutOrNull(timeoutMs) { runCatching { found.await() }.getOrNull() } ?: return null
            withTimeoutOrNull(timeoutMs) { resolve(info) }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    @Suppress("DEPRECATION") // resolveService is the API available on every supported version.
    private suspend fun resolve(info: NsdServiceInfo): Endpoint? = resolveLock.withLock {
        suspendCancellableCoroutine { cont ->
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { if (cont.isActive) cont.resume(null) }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val addrs = if (android.os.Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
                    val addr = addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull()
                    val ep = addr?.hostAddress?.let { Endpoint(it, i.port) }
                    if (cont.isActive) cont.resume(ep)
                }
            })
        }
    }

    private companion object { const val TAG = "Nsd" }
}
