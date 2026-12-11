package com.ecosync.app.network

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.ecosync.app.data.KeystoreCredentialStore
import com.ecosync.app.data.PairedMacCredentials
import com.ecosync.app.protocol.EnvelopeBuilder
import com.ecosync.app.protocol.EnvelopeHeader
import com.ecosync.app.protocol.ErrorPayload
import com.ecosync.app.protocol.PairOkPayload
import com.ecosync.app.protocol.PairingQrPayload
import com.ecosync.app.security.EcoSyncLogger
import com.ecosync.app.security.PinnedFingerprintTrustManager
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

sealed class SpikeConnectionState {
    data object Idle : SpikeConnectionState()
    data object PermissionMissing : SpikeConnectionState()
    data class Connecting(val target: String) : SpikeConnectionState()
    data class PinnedTlsOk(val target: String) : SpikeConnectionState()
    data class Paired(val macName: String, val reconnectedWithSecret: Boolean) : SpikeConnectionState()
    data class Error(val reason: String) : SpikeConnectionState()
}

class SpikeClient(
    private val context: Context,
    private val store: KeystoreCredentialStore,
    private val onStateChange: (SpikeConnectionState) -> Unit,
    private val onEventLog: (String) -> Unit,
) {
    private var activeSocket: WebSocket? = null
    private var activeClient: OkHttpClient? = null

    fun hasLocalNetworkPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 37) return true
        return ContextCompat.checkSelfPermission(
            context,
            LOCAL_NETWORK_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun pairWithQr(qr: PairingQrPayload) {
        if (!hasLocalNetworkPermission()) {
            onEventLog("ACCESS_LOCAL_NETWORK missing; transitioning to PERMISSION_MISSING")
            onStateChange(SpikeConnectionState.PermissionMissing)
            return
        }

        val androidId = store.getOrCreateAndroidDeviceId()
        val androidName = Build.MODEL ?: "Android Device"

        connectInternal(
            host = qr.host,
            port = qr.port,
            fingerprint = qr.certFingerprint,
            onOpenSendHello = { ws ->
                val hello = EnvelopeBuilder.buildHello(
                    deviceId = androidId,
                    deviceName = androidName,
                    appVersion = "0.1.0",
                    pairToken = qr.pairToken,
                )
                EcoSyncLogger.logEnvelope("SEND", "hello", "initial")
                onEventLog("Sent initial hello (pairToken redacted)")
                ws.send(hello)
            },
            onPairOk = { ws, pairOk ->
                val secret = pairOk.deviceSecret
                if (secret.isNullOrEmpty()) {
                    onStateChange(SpikeConnectionState.Error("Mac did not issue deviceSecret"))
                    ws.close(1002, "missing secret")
                    return@connectInternal
                }
                val creds = PairedMacCredentials(
                    macDeviceId = pairOk.deviceId,
                    macDeviceName = pairOk.deviceName,
                    host = qr.host,
                    port = qr.port,
                    certFingerprint = qr.certFingerprint,
                    androidDeviceId = androidId,
                    deviceSecret = secret,
                )
                store.savePairedCredentials(creds)
                onEventLog("Stored deviceSecret in Keystore-backed Tink store")
                onStateChange(SpikeConnectionState.Paired(pairOk.deviceName, reconnectedWithSecret = false))
                ws.close(1000, "initial pair complete")

                // Immediately verify reconnect using deviceId + deviceSecret only
                onEventLog("Verifying reconnect using deviceId + deviceSecret...")
                reconnectSaved()
            },
        )
    }

    fun reconnectSaved() {
        if (!hasLocalNetworkPermission()) {
            onEventLog("ACCESS_LOCAL_NETWORK missing; transitioning to PERMISSION_MISSING")
            onStateChange(SpikeConnectionState.PermissionMissing)
            return
        }
        val creds = store.loadPairedCredentials()
        if (creds == null) {
            onStateChange(SpikeConnectionState.Error("No saved pairing credentials"))
            return
        }
        val androidName = Build.MODEL ?: "Android Device"

        connectInternal(
            host = creds.host,
            port = creds.port,
            fingerprint = creds.certFingerprint,
            onOpenSendHello = { ws ->
                val hello = EnvelopeBuilder.buildHello(
                    deviceId = creds.androidDeviceId,
                    deviceName = androidName,
                    appVersion = "0.1.0",
                    deviceSecret = creds.deviceSecret,
                )
                EcoSyncLogger.logEnvelope("SEND", "hello", "reconnect")
                onEventLog("Sent reconnect hello (deviceSecret redacted)")
                ws.send(hello)
            },
            onPairOk = { _, pairOk ->
                onEventLog("Reconnect succeeded with deviceSecret!")
                onStateChange(SpikeConnectionState.Paired(pairOk.deviceName, reconnectedWithSecret = true))
            },
        )
    }

    fun disconnect() {
        activeSocket?.close(1000, "user_disconnect")
        activeSocket = null
        activeClient?.dispatcher?.executorService?.shutdown()
        activeClient = null
    }

    private fun connectInternal(
        host: String,
        port: Int,
        fingerprint: String,
        onOpenSendHello: (WebSocket) -> Unit,
        onPairOk: (WebSocket, PairOkPayload) -> Unit,
    ) {
        disconnect()
        val target = "$host:$port"
        onStateChange(SpikeConnectionState.Connecting(target))
        onEventLog("Connecting to wss://$target")

        val trustManager = PinnedFingerprintTrustManager(fingerprint) {
            onEventLog("Pinned TLS certificate verified")
            onStateChange(SpikeConnectionState.PinnedTlsOk(target))
        }
        val sslFactory = PinnedFingerprintTrustManager.createPinnedSslSocketFactory(trustManager)

        val client = OkHttpClient.Builder()
            .sslSocketFactory(sslFactory, trustManager)
            .hostnameVerifier(PinnedFingerprintTrustManager.pinnedHostnameVerifier)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        activeClient = client

        val request = Request.Builder()
            .url("wss://$target")
            .build()

        activeSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onOpenSendHello(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val header = EnvelopeHeader.parse(text)
                    EcoSyncLogger.logEnvelope("RECV", header.type, header.id)
                    onEventLog("Received type=${header.type} id=${header.id}")
                    when (header.type) {
                        "pair_ok" -> {
                            val pairOk = PairOkPayload.fromJson(header.payload)
                            onPairOk(webSocket, pairOk)
                        }
                        "error" -> {
                            val err = ErrorPayload.fromJson(header.payload)
                            onStateChange(SpikeConnectionState.Error("${err.code}: ${err.message}"))
                            if (err.fatal) webSocket.close(1002, err.code)
                        }
                    }
                } catch (e: Exception) {
                    onStateChange(SpikeConnectionState.Error("Malformed server message: ${e.message}"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // On Android 17+, a TCP timeout may mean ACCESS_LOCAL_NETWORK is missing/revoked.
                if (t is SocketTimeoutException || !hasLocalNetworkPermission()) {
                    if (!hasLocalNetworkPermission()) {
                        onEventLog("Timeout/failure with ACCESS_LOCAL_NETWORK missing -> PERMISSION_MISSING")
                        onStateChange(SpikeConnectionState.PermissionMissing)
                        return
                    }
                }
                val msg = t.message ?: t.javaClass.simpleName
                onEventLog("Connection failure: $msg")
                onStateChange(SpikeConnectionState.Error(msg))
            }
        })
    }

    companion object {
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
