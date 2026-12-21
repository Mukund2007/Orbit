package com.ecosync.app.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.ecosync.app.diagnostics.DiagnosticsLog
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredHost(
    val host: String,
    val port: Int,
)

object NsdMatcher {
    const val SERVICE_TYPE = "_ecosync._tcp."

    fun decodeDeviceId(txtAttributes: Map<String, ByteArray?>): String? {
        if (txtAttributes["role"]?.toString(Charsets.UTF_8) == "phone") return null
        val raw = txtAttributes["deviceId"] ?: return null
        return String(raw, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }

    fun matchesDeviceId(txtAttributes: Map<String, ByteArray?>, expectedMacDeviceId: String): Boolean {
        val value = decodeDeviceId(txtAttributes) ?: return false
        return value.equals(expectedMacDeviceId.trim(), ignoreCase = true)
    }
}

interface NsdDiscoveryTransport {
    fun startDiscovery(
        onStarted: () -> Unit,
        onServiceFound: (name: String, type: String, resolve: ((DiscoveredHost?) -> Unit) -> Unit) -> Unit,
        onStartFailed: (errorCode: Int) -> Unit,
    )
    fun stopDiscovery()
}

class NsdDiscoveryCoordinator(
    private val transport: NsdDiscoveryTransport,
) {
    private val timeoutScheduler = Executors.newSingleThreadScheduledExecutor()
    private val callbackExecutor = Executors.newCachedThreadPool()
    private val isRunning = AtomicBoolean(false)
    private var timeoutFuture: ScheduledFuture<*>? = null

    private var currentScan: AtomicBoolean? = null

    @Synchronized
    fun discover(
        timeoutMs: Long,
        onResult: (DiscoveredHost?) -> Unit,
    ) {
        stop()
        isRunning.set(true)
        val completed = AtomicBoolean(false)
        currentScan = completed

        fun finish(result: DiscoveredHost?) {
            synchronized(this@NsdDiscoveryCoordinator) {
                if (completed.get()) return
                stop()
            }
            onResult(result)
        }

        timeoutFuture = timeoutScheduler.schedule(
            {
                if (!completed.get()) {
                    DiagnosticsLog.record("NSD", "Discovery timed out after ${timeoutMs}ms; using saved host fallback")
                    finish(null)
                }
            },
            timeoutMs,
            TimeUnit.MILLISECONDS,
        )

        transport.startDiscovery(
            onStarted = {
                DiagnosticsLog.record("NSD", "Discovery started for ${NsdMatcher.SERVICE_TYPE}")
            },
            onServiceFound = { name, type, resolve ->
                if (!isRunning.get() || completed.get()) return@startDiscovery
                DiagnosticsLog.record("NSD", "Service found name=$name type=$type")
                callbackExecutor.execute {
                    resolve { match ->
                        if (match != null) {
                            DiagnosticsLog.record("NSD", "Matched Mac deviceId via mDNS -> ${match.host}:${match.port}")
                            finish(match)
                        }
                    }
                }
            },
            onStartFailed = { errorCode ->
                DiagnosticsLog.record("NSD", "Start discovery failed code=$errorCode")
                finish(null)
            },
        )
    }

    @Synchronized
    fun stop() {
        currentScan?.set(true)
        currentScan = null
        isRunning.set(false)
        timeoutFuture?.cancel(false)
        timeoutFuture = null
        transport.stopDiscovery()
    }
}

class NsdDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val callbackExecutor = Executors.newCachedThreadPool()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var activeListener: NsdManager.DiscoveryListener? = null
    private var activeServiceInfoCallback: NsdManager.ServiceInfoCallback? = null

    private val coordinator = NsdDiscoveryCoordinator(
        object : NsdDiscoveryTransport {
            override fun startDiscovery(
                onStarted: () -> Unit,
                onServiceFound: (name: String, type: String, resolve: ((DiscoveredHost?) -> Unit) -> Unit) -> Unit,
                onStartFailed: (errorCode: Int) -> Unit,
            ) {
                try {
                    multicastLock = wifiManager?.createMulticastLock("EcoSyncNsdLock")?.apply {
                        setReferenceCounted(true)
                        acquire()
                    }
                } catch (e: Exception) {
                    DiagnosticsLog.record("NSD", "MulticastLock acquire failed: ${e.message}")
                }

                val expectedId = currentExpectedMacDeviceId
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) = onStarted()

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        onServiceFound(serviceInfo.serviceName, serviceInfo.serviceType) { onMatch ->
                            resolveService(serviceInfo, expectedId, onMatch)
                        }
                    }

                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = onStartFailed(errorCode)
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                }
                activeListener = listener
                try {
                    nsdManager.discoverServices(NsdMatcher.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
                } catch (e: Exception) {
                    DiagnosticsLog.record("NSD", "discoverServices threw: ${e.message}")
                    onStartFailed(-1)
                }
            }

            override fun stopDiscovery() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    activeServiceInfoCallback?.let { cb ->
                        try {
                            nsdManager.unregisterServiceInfoCallback(cb)
                        } catch (_: Exception) {
                        }
                    }
                    activeServiceInfoCallback = null
                }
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
        },
    )

    @Volatile
    private var currentExpectedMacDeviceId: String = ""

    fun discoverMac(
        expectedMacDeviceId: String,
        timeoutMs: Long = 3_500L,
        onResult: (DiscoveredHost?) -> Unit,
    ) {
        currentExpectedMacDeviceId = expectedMacDeviceId
        coordinator.discover(timeoutMs = timeoutMs, onResult = onResult)
    }

    @Suppress("DEPRECATION")
    private fun resolveService(
        serviceInfo: NsdServiceInfo,
        expectedMacDeviceId: String,
        onMatch: (DiscoveredHost?) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = object : NsdManager.ServiceInfoCallback {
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
            }
            activeServiceInfoCallback = cb
            nsdManager.registerServiceInfoCallback(serviceInfo, callbackExecutor, cb)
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
        coordinator.stop()
    }
}
