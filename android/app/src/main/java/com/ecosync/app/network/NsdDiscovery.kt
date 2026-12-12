package com.ecosync.app.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.ecosync.app.diagnostics.DiagnosticsLog
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredHost(
    val host: String,
    val port: Int,
)

object NsdMatcher {
    const val SERVICE_TYPE = "_ecosync._tcp."

    fun decodeDeviceId(txtAttributes: Map<String, ByteArray?>): String? {
        val raw = txtAttributes["deviceId"] ?: return null
        return String(raw, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }

    fun matchesDeviceId(txtAttributes: Map<String, ByteArray?>, expectedMacDeviceId: String): Boolean {
        val value = decodeDeviceId(txtAttributes) ?: return false
        return value.equals(expectedMacDeviceId.trim(), ignoreCase = true)
    }
}

class NsdDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val executor = Executors.newSingleThreadExecutor()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var activeListener: NsdManager.DiscoveryListener? = null
    private val isRunning = AtomicBoolean(false)

    fun discoverMac(
        expectedMacDeviceId: String,
        timeoutMs: Long = 3_500L,
        onResult: (DiscoveredHost?) -> Unit,
    ) {
        stop()
        isRunning.set(true)
        val completed = AtomicBoolean(false)

        fun finish(result: DiscoveredHost?) {
            if (completed.compareAndSet(false, true)) {
                stop()
                onResult(result)
            }
        }

        try {
            multicastLock = wifiManager?.createMulticastLock("EcoSyncNsdLock")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (e: Exception) {
            DiagnosticsLog.record("NSD", "MulticastLock acquire failed: ${e.message}")
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                DiagnosticsLog.record("NSD", "Discovery started for $regType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!isRunning.get() || completed.get()) return
                DiagnosticsLog.record(
                    "NSD",
                    "Service found name=${serviceInfo.serviceName} type=${serviceInfo.serviceType}",
                )
                resolveService(serviceInfo, expectedMacDeviceId) { match ->
                    if (match != null) {
                        DiagnosticsLog.record("NSD", "Matched Mac deviceId via mDNS -> ${match.host}:${match.port}")
                        finish(match)
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                DiagnosticsLog.record("NSD", "Start discovery failed code=$errorCode")
                finish(null)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        activeListener = listener
        try {
            nsdManager.discoverServices(NsdMatcher.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            DiagnosticsLog.record("NSD", "discoverServices threw: ${e.message}")
            finish(null)
            return
        }

        executor.execute {
            try {
                Thread.sleep(timeoutMs)
                if (!completed.get()) {
                    DiagnosticsLog.record("NSD", "Discovery timed out after ${timeoutMs}ms; using saved host fallback")
                    finish(null)
                }
            } catch (_: InterruptedException) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveService(
        serviceInfo: NsdServiceInfo,
        expectedMacDeviceId: String,
        onMatch: (DiscoveredHost?) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            nsdManager.registerServiceInfoCallback(
                serviceInfo,
                executor,
                object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                        DiagnosticsLog.record("NSD", "ServiceInfoCallback registration failed code=$errorCode")
                        onMatch(null)
                    }

                    override fun onServiceUpdated(updated: NsdServiceInfo) {
                        val attrs = updated.attributes
                        val hostAddr = updated.hostAddresses.firstOrNull { !it.isLoopbackAddress }?.hostAddress
                        val port = updated.port
                        val decodedId = NsdMatcher.decodeDeviceId(attrs)
                        val isMatch = NsdMatcher.matchesDeviceId(attrs, expectedMacDeviceId)
                        DiagnosticsLog.record(
                            "NSD",
                            "Resolved(API34+) host=${hostAddr ?: "null"} port=$port txtKeys=${attrs.keys.sorted()} decodedId=${decodedId?.take(8) ?: "null"} expected=${expectedMacDeviceId.take(8)} match=$isMatch",
                        )
                        try {
                            nsdManager.unregisterServiceInfoCallback(this)
                        } catch (_: Exception) {
                        }
                        if (isMatch && hostAddr != null && port > 0) {
                            onMatch(DiscoveredHost(hostAddr, port))
                        } else {
                            onMatch(null)
                        }
                    }

                    override fun onServiceLost() {}
                    override fun onServiceInfoCallbackUnregistered() {}
                },
            )
        } else {
            nsdManager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        DiagnosticsLog.record("NSD", "Resolve failed name=${info.serviceName} code=$errorCode")
                        onMatch(null)
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val hostAddr = resolved.host?.hostAddress
                        val port = resolved.port
                        val decodedId = NsdMatcher.decodeDeviceId(resolved.attributes)
                        val isMatch = NsdMatcher.matchesDeviceId(resolved.attributes, expectedMacDeviceId)
                        DiagnosticsLog.record(
                            "NSD",
                            "Resolved(legacy) host=${hostAddr ?: "null"} port=$port txtKeys=${resolved.attributes.keys.sorted()} decodedId=${decodedId?.take(8) ?: "null"} expected=${expectedMacDeviceId.take(8)} match=$isMatch",
                        )
                        if (isMatch && hostAddr != null && port > 0) {
                            onMatch(DiscoveredHost(hostAddr, port))
                        } else {
                            onMatch(null)
                        }
                    }
                },
            )
        }
    }

    fun stop() {
        isRunning.set(false)
        activeListener?.let { listener ->
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        activeListener = null
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }
}
