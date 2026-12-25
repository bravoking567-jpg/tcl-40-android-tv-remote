package com.tclremote.app.protocol

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

data class DiscoveredTv(
    val name: String,
    val host: String,
    val port: Int = 6466
)

/**
 * Discovers Android TV / Google TV devices on the local Wi-Fi network advertising
 * `_androidtvremote2._tcp.` via NsdManager (mDNS).
 */
class TvDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val found = ConcurrentHashMap<String, DiscoveredTv>()
    private var isDiscovering = false

    fun start(onUpdated: (List<DiscoveredTv>) -> Unit, onError: (String) -> Unit = {}) {
        stop()
        found.clear()

        try {
            multicastLock = wifiManager.createMulticastLock("tcl_remote_mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            // Non-fatal on devices that restrict multicast locks
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                isDiscovering = false
                mainHandler.post { onError("Wi-Fi scan start nahi hua (code $errorCode)") }
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                isDiscovering = false
            }

            override fun onDiscoveryStarted(serviceType: String?) {
                isDiscovering = true
            }

            override fun onDiscoveryStopped(serviceType: String?) {
                isDiscovering = false
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("androidtvremote2", ignoreCase = true)) return
                @Suppress("DEPRECATION")
                nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val hostAddress = info.host?.hostAddress ?: return
                        if (hostAddress.contains(":")) return // prefer IPv4
                        val cleanName = info.serviceName
                            ?.replace("\\032", " ")
                            ?.trim()
                            ?.ifEmpty { "TCL Android TV" }
                            ?: "TCL Android TV"
                        found[hostAddress] = DiscoveredTv(
                            name = cleanName,
                            host = hostAddress,
                            port = info.port.takeIf { it > 0 } ?: 6466
                        )
                        val snapshot = found.values.sortedBy { it.name.lowercase() }
                        mainHandler.post { onUpdated(snapshot) }
                    }
                })
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val cleanName = serviceInfo.serviceName?.replace("\\032", " ")?.trim()
                val removed = found.entries.removeIf { it.value.name == cleanName }
                if (removed) {
                    val snapshot = found.values.sortedBy { it.name.lowercase() }
                    mainHandler.post { onUpdated(snapshot) }
                }
            }
        }

        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            isDiscovering = false
            onError(e.message ?: "Scan error")
        }
    }

    fun stop() {
        val listener = discoveryListener
        discoveryListener = null
        if (listener != null && isDiscovering) {
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        isDiscovering = false
        try {
            multicastLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    companion object {
        const val SERVICE_TYPE = "_androidtvremote2._tcp."
    }
}
