package com.ecosync.app.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.ecosync.app.diagnostics.DiagnosticsLog
import java.net.ServerSocket
import java.util.UUID

data class NearbyMac(val name: String, val id: String, val host: String, val port: Int, val fingerprint: String) {
    val identity get() = fingerprint.replace(":", "").take(12).uppercase()
    val supportsCode get() = port in 1..65535 && host.isNotBlank() &&
        Regex("([0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}").matches(fingerprint)
}

object NearbyProtocol {
    const val PHONE_TYPE = NsdMatcher.SERVICE_TYPE
    const val PREFIX = "EcoSync/1 reconnect "
    fun accepts(message: String, savedMac: String?): Boolean =
        !savedMac.isNullOrBlank() && message == PREFIX + savedMac

    fun phoneName(model: String, suffix: String): String {
        val label = model.filter { it in ' '..'~' }.trim().take(42).ifEmpty { "Android" }
        return "$label - $suffix"
    }
}

// Independent of the background paired-device resolver. All mutations run on main.
@Suppress("DEPRECATION")
class NearbyMacBrowser(context: Context, private val publish: (List<NearbyMac>, String?) -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val found = mutableMapOf<String, NsdServiceInfo>()
    private val resolved = mutableMapOf<String, NearbyMac>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var running = false

    private fun emit() = publish(resolved.values.distinctBy { it.id }.sortedBy { it.name }, null)

    private fun next() {
        if (!running || resolving) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        fun finish(result: NsdServiceInfo?) {
            main.post {
                if (!running) return@post
                resolving = false
                val id = result?.let { NsdMatcher.decodeDeviceId(it.attributes) }
                if (id != null && found[info.serviceName] === info) {
                    val address = if (Build.VERSION.SDK_INT >= 34) {
                        result.hostAddresses.firstOrNull { it is java.net.Inet4Address } ?: result.hostAddresses.firstOrNull()
                    } else result.host
                    val host = address?.hostAddress.orEmpty()
                    resolved[info.serviceName] = NearbyMac(info.serviceName, id,
                        if (host.contains(':')) "[$host]" else host, result.port,
                        result.attributes["fp"]?.toString(Charsets.UTF_8).orEmpty())
                    DiagnosticsLog.record("Nearby", "Resolved Mac; visible count=${resolved.size}")
                    emit()
                }
                next()
            }
        }
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, code: Int) = finish(null)
                override fun onServiceResolved(service: NsdServiceInfo) = finish(service)
            })
        } catch (_: RuntimeException) { finish(null) }
    }

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) {
            main.post { if (running) publish(emptyList(), "Scan unavailable. Try again.") }
        }
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (!running || found.size >= 64) return@post
                found[info.serviceName] = info
                queue.removeAll { it.serviceName == info.serviceName }
                queue.addLast(info)
                next()
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
                if (!running) return@post
                found.remove(info.serviceName)
                queue.removeAll { it.serviceName == info.serviceName }
                resolved.remove(info.serviceName)
                emit()
            }
        }
    }

    fun start() {
        running = true
        try {
            nsd.discoverServices(NsdMatcher.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: RuntimeException) { publish(emptyList(), "Check local network access.") }
    }

    fun stop() {
        running = false
        runCatching { nsd.stopServiceDiscovery(listener) }
    }
}

// A discovery request can only prompt a retry of the existing, pinned connection.
// Never use its sender address as a destination or send any reply.
class PhoneAdvertisement(
    context: Context,
    private val onState: (String?) -> Unit,
    private val onHint: (String) -> Unit,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var socket: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null

    @Synchronized fun start() {
        if (socket != null) return
        val channel = try { ServerSocket(0, 4) } catch (_: Exception) { onState(null); return }
        socket = channel
        val info = NsdServiceInfo().apply {
            serviceName = NearbyProtocol.phoneName(Build.MODEL, UUID.randomUUID().toString().take(6))
            serviceType = NearbyProtocol.PHONE_TYPE
            setAttribute("role", "phone")
            port = channel.localPort
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(service: NsdServiceInfo) {
                main.post {
                    if (socket === channel) {
                        DiagnosticsLog.record("Nearby", "Phone visible via Bonjour")
                        onState(service.serviceName)
                    }
                }
            }
            override fun onRegistrationFailed(service: NsdServiceInfo, code: Int) {
                main.post {
                    if (socket === channel) {
                        DiagnosticsLog.record("Nearby", "Phone registration failed code=$code")
                        stop()
                    }
                }
            }
            override fun onServiceUnregistered(service: NsdServiceInfo) {}
            override fun onUnregistrationFailed(service: NsdServiceInfo, code: Int) {}
        }
        registration = listener
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: RuntimeException) { stop(); return }
        kotlin.concurrent.thread(name = "EcoSync-nearby", isDaemon = true) {
            val buffer = ByteArray(128)
            var nextAllowed = 0L
            try {
                while (!channel.isClosed) {
                    val peer = channel.accept()
                    val message = try {
                        peer.use {
                            it.soTimeout = 1000
                            val input = it.getInputStream()
                            val deadline = SystemClock.elapsedRealtime() + 1000L
                            var length = 0
                            while (length < buffer.size && SystemClock.elapsedRealtime() < deadline) {
                                val byte = input.read()
                                if (byte < 0 || byte == 10) break
                                buffer[length++] = byte.toByte()
                            }
                            String(buffer, 0, length, Charsets.UTF_8)
                        }
                    } catch (_: java.io.IOException) { continue }
                    val now = SystemClock.elapsedRealtime()
                    if (now < nextAllowed) continue
                    if (!message.startsWith(NearbyProtocol.PREFIX)) continue
                    nextAllowed = now + 5_000L
                    main.post { if (socket === channel) onHint(message) }
                }
            } catch (_: java.io.IOException) {
                main.post { if (socket === channel) stop() }
            }
        }
    }

    @Synchronized fun stop() {
        socket?.close()
        socket = null
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        onState(null)
    }
}
