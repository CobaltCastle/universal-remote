package io.github.rakiir.universalremote.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import io.github.rakiir.universalremote.core.MdnsBrowser
import io.github.rakiir.universalremote.core.MdnsService
import io.github.rakiir.universalremote.diagnostics.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** mDNS / DNS-SD through Android's own service, which needs no extra permission. */
class NsdBrowser(private val context: Context) : MdnsBrowser {
    /** Android resolves one service at a time and rejects a second request. */
    private val resolving = Mutex()

    override fun browse(serviceType: String, timeoutMillis: Long): Flow<MdnsService> = callbackFlow {
        val nsd = context.getSystemService(NsdManager::class.java)
        if (nsd == null) {
            close(); return@callbackFlow
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLog.w("mDNS discovery failed to start: $errorCode"); close()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                launch { resolving.withLock { resolve(nsd, serviceInfo) }?.let { trySend(it) } }
            }
        }
        nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        val timer = launch {
            kotlinx.coroutines.delay(timeoutMillis)
            close()
        }
        awaitClose {
            timer.cancel()
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    @Suppress("DEPRECATION") // resolveService is the API available on every supported version.
    private suspend fun resolve(nsd: NsdManager, service: NsdServiceInfo): MdnsService? {
        val result = CompletableDeferred<MdnsService?>()
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { result.complete(null) }
            override fun onServiceResolved(info: NsdServiceInfo) {
                result.complete(info.host?.let { MdnsService(info.serviceName, it, info.port, attributes(info)) })
            }
        })
        return withTimeoutOrNull(RESOLVE_TIMEOUT_MILLIS) { result.await() }
    }

    private fun attributes(info: NsdServiceInfo): Map<String, String> =
        info.attributes.orEmpty().mapNotNull { (key, value) -> value?.let { key.lowercase() to String(it) } }.toMap()

    /** Whether the phone is on a network where devices can be found at all. */
    fun isOnLocalNetwork(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private companion object {
        const val RESOLVE_TIMEOUT_MILLIS = 2_000L
    }
}
