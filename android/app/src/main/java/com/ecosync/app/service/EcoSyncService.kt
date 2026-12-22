package com.ecosync.app.service

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ecosync.app.BuildConfig
import com.ecosync.app.MainActivity
import com.ecosync.app.data.ClipboardSyncHelper
import com.ecosync.app.data.DeviceControlManager
import com.ecosync.app.data.KeystoreCredentialStore
import com.ecosync.app.network.ConnectSingleFlightGuard
import com.ecosync.app.network.PhoneAdvertisement
import com.ecosync.app.network.NearbyProtocol
import com.ecosync.app.data.PairedMacCredentials
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.diagnostics.HeartbeatSummaryTracker
import com.ecosync.app.diagnostics.HotspotDetector
import com.ecosync.app.diagnostics.ProcessExitFormatter
import com.ecosync.app.diagnostics.SocketFailureClassifier
import com.ecosync.app.network.AndroidFileTransferManager
import com.ecosync.app.network.BackoffSchedule
import com.ecosync.app.network.ErrorActionPolicy
import com.ecosync.app.network.ErrorRecoveryAction
import com.ecosync.app.network.HeartbeatTracker
import com.ecosync.app.network.NsdDiscovery
import com.ecosync.app.network.NsdPolicy
import com.ecosync.app.network.ReconnectRetryState
import com.ecosync.app.network.TransferProgress
import com.ecosync.app.protocol.CallActionPayload
import com.ecosync.app.protocol.ClipSetPayload
import com.ecosync.app.protocol.DeviceControlPayload
import com.ecosync.app.protocol.DeviceControlResultPayload
import com.ecosync.app.protocol.DeviceStatePayload
import com.ecosync.app.protocol.EnvelopeBuilder
import com.ecosync.app.protocol.EnvelopeHeader
import com.ecosync.app.protocol.ErrorPayload
import com.ecosync.app.protocol.FileCompletePayload
import com.ecosync.app.protocol.FileOfferPayload
import com.ecosync.app.protocol.LaunchAppPayload
import com.ecosync.app.protocol.NotifDismissPayload
import com.ecosync.app.protocol.NotifPostPayload
import com.ecosync.app.protocol.NotifReplyPayload
import com.ecosync.app.protocol.PairOkPayload
import com.ecosync.app.protocol.PairingQrPayload
import com.ecosync.app.security.EcoSyncLogger
import com.ecosync.app.security.PinnedFingerprintTrustManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory

enum class ConnectionPhase {
    IDLE,
    PERMISSION_MISSING,
    DISCOVERING,
    CONNECTING,
    PINNED_TLS_OK,
    CONNECTED,
    DISCONNECTED,
    ERROR,
}

data class ServiceStatusSnapshot(
    val phase: ConnectionPhase = ConnectionPhase.IDLE,
    val detail: String = "Not paired yet",
    val pairedMacName: String? = null,
    val lastHeartbeatMs: Long? = null,
    val lastLatencyMs: Long? = null,
    val backoffAttempt: Int = 0,
    val autoSyncClipboard: Boolean = false,
    val mirrorNotifications: Boolean = false,
    val transferProgress: TransferProgress? = null,
    val lastReceivedFileName: String? = null,
    val lastCompletedFileIsOutbound: Boolean = false,
    val lastReceivedFileAtMs: Long? = null,
    val macVolume: Double? = null,
    val macMuted: Boolean = false,
    val macBrightness: Double? = null,
    val macBatteryPercent: Int? = null,
    val macIsCharging: Boolean = false,
    val deviceControlError: String? = null,
    val isUnreachable: Boolean = false,
    val macEndpoint: String? = null,
    val mdnsEndpoint: String? = null,
    val isPaused: Boolean = false,
    val autoReconnectEnabled: Boolean = true,
    val androidDeviceName: String = "",
)

class EcoSyncService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): EcoSyncService = this@EcoSyncService
    }

    private val binder = LocalBinder()
    private lateinit var store: KeystoreCredentialStore
    private lateinit var nsdDiscovery: NsdDiscovery
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var clipboardHelper: ClipboardSyncHelper
    private lateinit var deviceControlManager: DeviceControlManager
    private lateinit var fileTransferManager: AndroidFileTransferManager
    private lateinit var notificationFilterStore: NotificationFilterStore
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var wifiManager: WifiManager? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var telephonyManager: TelephonyManager? = null
    private var callStateCallback: Any? = null
    private var audioReceiverRegistered = false
    private var lastSentDeviceState: DeviceStatePayload? = null

    private val audioStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ws = authenticatedSocket ?: return
            val state = deviceControlManager.currentState()
            if (state != lastSentDeviceState) {
                lastSentDeviceState = state
                ws.send(EnvelopeBuilder.buildDeviceState(state, nearbyName.value))
            }
        }
    }

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val heartbeat = HeartbeatTracker(pingIntervalMs = 15_000L, pongTimeoutMs = 10_000L)
    private val heartbeatSummary = HeartbeatSummaryTracker(windowDurationMs = 60_000L)

    @Volatile
    private var activeSocket: WebSocket? = null
    // OkHttp queues sends even before onOpen. Only publish the socket after pair_ok.
    @Volatile
    private var authenticatedSocket: WebSocket? = null
    private var activeClient: OkHttpClient? = null
    private var pingFuture: ScheduledFuture<*>? = null
    private var pongTimeoutFuture: ScheduledFuture<*>? = null
    private var reconnectFuture: ScheduledFuture<*>? = null
    private var statusLogFuture: ScheduledFuture<*>? = null

    @Volatile
    private var activeWifiNetwork: Network? = null
    private val retryState = ReconnectRetryState()
    private val connectGuard = ConnectSingleFlightGuard()
    private val socketLock = Any()
    private var outageStartMs = 0L
    private var lastNsdWindowStartMs = 0L
    @Volatile
    private var isNsdRunning = false
    @Volatile
    private var currentAttemptTarget: String? = null
    private var isStopping = false
    private var pendingQrPair: PairingQrPayload? = null

    private val _status = MutableStateFlow(ServiceStatusSnapshot())
    val status: StateFlow<ServiceStatusSnapshot> = _status.asStateFlow()

    val nearbyName = MutableStateFlow<String?>(null)
    val nearbyEnabled = MutableStateFlow(true)
    private val phoneAdvertisement by lazy {
        PhoneAdvertisement(applicationContext, onState = { name ->
            nearbyName.value = name
            authenticatedSocket?.send(EnvelopeBuilder.buildDeviceState(deviceControlManager.currentState(), name))
        }, onHint = { message ->
            val status = _status.value
            if (!isStopping && !status.isPaused && status.autoReconnectEnabled &&
                activeSocket == null && pendingQrPair == null &&
                NearbyProtocol.accepts(message, store.loadPairedCredentials()?.macDeviceId)
            ) {
                DiagnosticsLog.record("Nearby", "Retrying saved Mac after discovery hint")
                reconnectNow()
            }
        })
    }

    fun savedMacId() = store.loadPairedCredentials()?.macDeviceId

    fun setNearbyEnabled(enabled: Boolean) {
        nearbyEnabled.value = enabled
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean("nearby_visible", enabled).apply()
        refreshVisibility()
    }

    fun refreshVisibility() {
        if (!isStopping && nearbyEnabled.value && hasLocalNetworkPermission()) phoneAdvertisement.start()
        else phoneAdvertisement.stop()
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val now = System.currentTimeMillis()
            val prevNetwork = activeWifiNetwork
            val changed = prevNetwork != network
            activeWifiNetwork = network
            val reset = retryState.onNetworkAvailable(network.networkHandle, now)
            if (changed || reset) {
                DiagnosticsLog.record("Net", "Wi-Fi available net=${network.networkHandle}; resetting backoff")
                outageStartMs = now
                lastNsdWindowStartMs = 0L
                if (store.loadPairedCredentials() != null && !isStopping && !_status.value.isPaused) {
                    val networkSwitched = prevNetwork != null && changed
                    val shouldPreempt = networkSwitched || connectGuard.shouldPreemptForNetwork(network.networkHandle)
                    if (!shouldPreempt && (connectGuard.isInFlight() || activeSocket != null)) {
                        DiagnosticsLog.record(
                            "Conn",
                            "Skipping duplicate connect (network_available): attempt already in flight or active for net=${network.networkHandle}",
                        )
                    } else {
                        if (shouldPreempt) {
                            closeActiveSocket(1001, "wifi_switched")
                            connectGuard.reset()
                        }
                        scheduleReconnect(immediate = true, reason = "network_available")
                    }
                }
            }
        }

        override fun onLost(network: Network) {
            if (activeWifiNetwork == network) {
                activeWifiNetwork = null
                retryState.onNetworkLost(network.networkHandle)
                DiagnosticsLog.record("Net", "Wi-Fi lost net=${network.networkHandle}")
                reconnectFuture?.cancel(false)
                reconnectFuture = null
                nsdDiscovery.stop()
                isNsdRunning = false
                closeActiveSocket(code = 1001, reason = "wifi_lost")
                connectGuard.reset()
                updateStatus(
                    phase = ConnectionPhase.DISCONNECTED,
                    detail = "Wi-Fi disconnected; waiting for network",
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        DiagnosticsLog.init(applicationContext)
        NotificationBridgeBus.serviceRef = WeakReference(this)
        store = KeystoreCredentialStore(applicationContext)
        nsdDiscovery = NsdDiscovery(applicationContext)
        clipboardHelper = ClipboardSyncHelper(store.getOrCreateAndroidDeviceId())
        deviceControlManager = DeviceControlManager(applicationContext)
        notificationFilterStore = NotificationFilterStore(applicationContext)
        ioExecutor.execute {
            val installed = NotificationFilterStore.loadInstalledApps(applicationContext)
            notificationFilterStore.syncInstalledApps(installed.map { it.packageName to it.appName })
        }
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedAutoSyncClip = prefs.getBoolean(KEY_AUTO_SYNC_CLIPBOARD, false)
        val savedMirrorNotif = prefs.getBoolean(KEY_MIRROR_NOTIFICATIONS, false)
        val savedAutoReconnect = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        val savedPaused = prefs.getBoolean("paused", false)
        updateStatus(
            autoSyncClipboard = savedAutoSyncClip,
            mirrorNotifications = savedMirrorNotif,
            autoReconnectEnabled = savedAutoReconnect,
            isPaused = savedPaused,
            androidDeviceName = resolveAndroidDeviceName(),
        )
        fileTransferManager = AndroidFileTransferManager(
            context = applicationContext,
            onProgress = { progress ->
                updateStatus(transferProgress = progress)
            },
            onFileSaved = { fileName ->
                updateStatus(
                    transferProgress = null,
                    lastReceivedFileName = fileName,
                    lastCompletedFileIsOutbound = false,
                    lastReceivedFileAtMs = System.currentTimeMillis(),
                )
            },
            onFileSent = { fileName ->
                updateStatus(
                    transferProgress = null,
                    lastReceivedFileName = fileName,
                    lastCompletedFileIsOutbound = true,
                    lastReceivedFileAtMs = System.currentTimeMillis(),
                )
            },
        )
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        telephonyManager = applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

        nearbyEnabled.value = prefs.getBoolean("nearby_visible", true)
        refreshVisibility()
        createNotificationChannel()
        logServiceStartupDiagnostics("onCreate")
        registerWifiCallback()
        registerCallStateCallbackIfPermitted()
        registerAudioStateReceiver()
        android.app.WallpaperManager.getInstance(this).addOnColorsChangedListener(wallpaperListener, mainHandler)
        startPeriodicStatusLogging()

        val saved = store.loadPairedCredentials()
        if (saved != null) {
            updateStatus(
                phase = ConnectionPhase.DISCONNECTED,
                detail = "Saved pairing for ${saved.macDeviceName}",
                pairedMacName = saved.macDeviceName,
                macEndpoint = "${saved.host}:${saved.port}",
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        logServiceStartupDiagnostics("onStartCommand")
        if (authenticatedSocket != null) {
            startAsConnectedDeviceForeground(connectedNotificationText())
            return START_STICKY
        }
        startAsConnectedDeviceForeground("Waiting to connect")
        if (!hasLocalNetworkPermission()) {
            updateStatus(
                phase = ConnectionPhase.PERMISSION_MISSING,
                detail = "Local Network permission is required on Android 17",
                pairedMacName = store.loadPairedCredentials()?.macDeviceName,
            )
            return START_STICKY
        }

        if (pendingQrPair == null && store.loadPairedCredentials() != null && activeSocket == null && !connectGuard.isInFlight() && !_status.value.isPaused) {
            connectWithDiscovery(isReconnect = true)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        isStopping = true
        phoneAdvertisement.stop()
        statusLogFuture?.cancel(false)
        statusLogFuture = null
        heartbeatSummary.flush()?.let { DiagnosticsLog.record("Ping", it.formatMessage()) }
        cancelTimers()
        nsdDiscovery.stop()
        try {
            connectivityManager.unregisterNetworkCallback(wifiCallback)
        } catch (_: Exception) {
        }
        unregisterCallStateCallback()
        android.app.WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallpaperListener)
        unregisterAudioStateReceiver()
        closeActiveSocket(1000, "service_destroyed")
        connectGuard.reset()
        releaseWifiLock()
        NotificationBridgeBus.serviceRef = null
        fileTransferManager.cancelAll()
        ioExecutor.shutdownNow()
        scheduler.shutdownNow()
        super.onDestroy()
    }

    // MARK: - Public Controls

    fun hasLocalNetworkPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 37) return true
        return ContextCompat.checkSelfPermission(
            this,
            LOCAL_NETWORK_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun onPermissionGranted() {
        refreshVisibility()
        if (store.loadPairedCredentials() != null) {
            if (activeSocket != null) return
            retryState.onConnectSuccess()
            connectWithDiscovery(isReconnect = true)
        } else {
            updateStatus(phase = ConnectionPhase.IDLE, detail = "Ready to pair")
        }
    }

    fun onPhonePermissionGranted() {
        registerCallStateCallbackIfPermitted()
    }

    fun startNearbyPairing(qr: PairingQrPayload) {
        startAsConnectedDeviceForeground("Pairing with ${qr.deviceName}")
        if (!hasLocalNetworkPermission()) {
            updateStatus(ConnectionPhase.PERMISSION_MISSING, "Local Network permission required")
            return
        }
        cancelTimers()
        nsdDiscovery.stop()
        pendingQrPair = qr
        retryState.onConnectSuccess()
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean("paused", false).apply()
        updateStatus(isPaused = false, macEndpoint = "${qr.host}:${qr.port}")
        openWebSocket(
            host = qr.host,
            port = qr.port,
            fingerprint = qr.certFingerprint,
            macName = qr.deviceName,
            pairToken = qr.pairToken,
            deviceSecret = null,
            preempt = true,
        )
    }

    fun reconnectNow() {
        if (!hasLocalNetworkPermission()) {
            updateStatus(
                phase = ConnectionPhase.PERMISSION_MISSING,
                detail = "Local Network permission required",
                pairedMacName = store.loadPairedCredentials()?.macDeviceName,
            )
            return
        }
        if (store.loadPairedCredentials() == null) {
            updateStatus(phase = ConnectionPhase.IDLE, detail = "Not paired yet", isPaused = false)
            return
        }
        // A scan must never disconnect a healthy or authenticating session.
        if (activeSocket != null || connectGuard.isInFlight()) return
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean("paused", false).apply()
        updateStatus(isPaused = false, mdnsEndpoint = null)
        retryState.onConnectSuccess()
        nsdDiscovery.stop()
        isNsdRunning = false
        outageStartMs = 0L
        lastNsdWindowStartMs = 0L
        DiagnosticsLog.record("NSD", "Scanning for paired Mac")
        connectWithDiscovery(isReconnect = true)
    }

    fun setPaused(paused: Boolean) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean("paused", paused).apply()
        if (paused) {
            DiagnosticsLog.record("Conn", "Connection paused by user")
            updateStatus(
                phase = ConnectionPhase.DISCONNECTED,
                detail = "Paused",
                isPaused = true,
                isUnreachable = false,
                backoffAttempt = 0,
            )
            cancelTimers()
            nsdDiscovery.stop()
            isNsdRunning = false
            closeActiveSocket(1000, "paused")
            connectGuard.reset()
            releaseWifiLock()
            updateNotification("Paused")
        } else {
            DiagnosticsLog.record("Conn", "Connection resumed by user")
            updateStatus(isPaused = false)
            if (store.loadPairedCredentials() != null) {
                reconnectNow()
            }
        }
    }

    fun setAutoReconnect(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_RECONNECT, enabled)
            .apply()
        updateStatus(autoReconnectEnabled = enabled)
        DiagnosticsLog.record("Conn", "Auto re-connect set to $enabled")
        if (enabled && !_status.value.isPaused && activeSocket == null && !connectGuard.isInFlight() && store.loadPairedCredentials() != null) {
            scheduleReconnect(immediate = true, reason = "auto_reconnect_enabled")
        }
    }

    fun setCustomDeviceName(name: String) {
        val trimmed = name.trim().take(64)
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_DEVICE_NAME, trimmed)
            .apply()
        val resolved = resolveAndroidDeviceName()
        updateStatus(androidDeviceName = resolved)
        DiagnosticsLog.record("Device", "Updated Android display name")
    }

    private fun resolveAndroidDeviceName(): String {
        val custom = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_DEVICE_NAME, "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (custom != null) return custom
        val systemName = try {
            android.provider.Settings.Global.getString(
                contentResolver,
                android.provider.Settings.Global.DEVICE_NAME,
            )?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
        return systemName ?: Build.MODEL ?: "Android Device"
    }

    fun unpair() {
        DiagnosticsLog.record("Pair", "User requested unpair")
        statusLogFuture?.cancel(false)
        statusLogFuture = null
        heartbeatSummary.flush()?.let { DiagnosticsLog.record("Ping", it.formatMessage()) }
        cancelTimers()
        connectGuard.reset()
        nsdDiscovery.stop()
        pendingQrPair = null
        val ws = authenticatedSocket
        if (ws != null) {
            try {
                val msg = EnvelopeBuilder.buildUnpair("user_requested")
                EcoSyncLogger.logEnvelope("SEND", "unpair", "local")
                ws.send(msg)
            } catch (_: Exception) {
            }
        }
        closeActiveSocket(1000, "unpaired")
        clearCredentialsWithDiagnostics(reason = "user_unpair")
        fileTransferManager.cancelAll()
        releaseWifiLock()
        retryState.onConnectSuccess()
        updateStatus(
            phase = ConnectionPhase.IDLE,
            detail = "Unpaired",
            pairedMacName = null,
            macEndpoint = null,
            mdnsEndpoint = null,
            isPaused = false,
            lastHeartbeatMs = null,
            lastLatencyMs = null,
            backoffAttempt = 0,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    fun setAutoSyncClipboard(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SYNC_CLIPBOARD, enabled)
            .apply()
        updateStatus(autoSyncClipboard = enabled)
    }

    fun isNotificationMirroringEnabled(): Boolean = _status.value.mirrorNotifications

    fun isNotificationPackageMuted(packageName: String, isCall: Boolean): Boolean {
        if (!::notificationFilterStore.isInitialized) return false
        return notificationFilterStore.isPackageMuted(packageName, isCall)
    }

    fun getNotificationFilterStore(): NotificationFilterStore? {
        return if (::notificationFilterStore.isInitialized) notificationFilterStore else null
    }

    fun setMirrorNotifications(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MIRROR_NOTIFICATIONS, enabled)
            .apply()
        updateStatus(mirrorNotifications = enabled)
    }

    fun setMacVolume(value: Double) {
        val clamped = value.coerceIn(0.0, 1.0)
        updateStatus(macVolume = clamped, deviceControlError = null)
        authenticatedSocket?.send(EnvelopeBuilder.buildDeviceControl(DeviceControlPayload(target = "volume", value = clamped)))
    }

    fun setMacMuted(muted: Boolean) {
        updateStatus(macMuted = muted, deviceControlError = null)
        authenticatedSocket?.send(EnvelopeBuilder.buildDeviceControl(DeviceControlPayload(target = "mute", boolValue = muted)))
    }

    fun setMacBrightness(value: Double) {
        val clamped = value.coerceIn(0.0, 1.0)
        updateStatus(macBrightness = clamped, deviceControlError = null)
        authenticatedSocket?.send(EnvelopeBuilder.buildDeviceControl(DeviceControlPayload(target = "brightness", value = clamped)))
    }

    private val wallpaperListener = android.app.WallpaperManager.OnColorsChangedListener { _, which ->
        if (which and android.app.WallpaperManager.FLAG_SYSTEM != 0) syncWallpaperNow()
    }

    fun syncWallpaperNow() {
        val ws = authenticatedSocket ?: return
        ioExecutor.execute {
            val wp = deviceControlManager.readWallpaperSyncPayload() ?: return@execute
            EcoSyncLogger.logEnvelope("SEND", "wallpaper_sync", wp.sha256.take(8))
            if (ws === authenticatedSocket && ws.send(EnvelopeBuilder.buildWallpaperSync(wp))) {
                DiagnosticsLog.record("Wallpaper", "Sent source=${wp.source} digest=${wp.sha256.take(12)}")
            }
        }
    }

    fun syncInstalledAppsNow() {
        val ws = authenticatedSocket ?: return
        ioExecutor.execute {
            val batches = deviceControlManager.readInstalledLauncherAppBatches(batchSize = 10)
            for (batch in batches) {
                ws.send(EnvelopeBuilder.buildAppsList(batch))
            }
            DiagnosticsLog.record("Apps", "Synced ${batches.sumOf { it.apps.size }} phone apps in ${batches.size} batches")
        }
    }

    fun sendMirroredNotification(notif: NotifPostPayload) {
        val ws = authenticatedSocket ?: return
        val msg = EnvelopeBuilder.buildNotifPost(notif)
        EcoSyncLogger.logEnvelope("SEND", "notif_post", notif.packageName)
        if (ws.send(msg)) {
            DiagnosticsLog.record("Notif", "Mirrored pkg=${notif.packageName} isCall=${notif.isCall}")
        }
    }

    fun sendMirroredDismiss(notifId: String) {
        val ws = authenticatedSocket ?: return
        val msg = EnvelopeBuilder.buildNotifDismiss(notifId)
        EcoSyncLogger.logEnvelope("SEND", "notif_dismiss", "sync")
        ws.send(msg)
    }

    fun sendCurrentClipboard() {
        val ws = authenticatedSocket ?: return
        mainHandler.post {
                val clip = clipboardHelper.readSystemClipboard(applicationContext) ?: return@post
                val msg = EnvelopeBuilder.buildClipSet(clip)
                EcoSyncLogger.logEnvelope("SEND", "clip_set", "clip")
                if (ws.send(msg)) {
                    DiagnosticsLog.record("Clip", "Sent clipboard type=${clip.mimeType} bytes=${clip.text.toByteArray(Charsets.UTF_8).size}")
                }
        }
    }

    fun sendTextToMac(text: String) {
        val ws = authenticatedSocket ?: return
        val clip = clipboardHelper.prepareLocalClip(text) ?: return
        val msg = EnvelopeBuilder.buildClipSet(clip)
        EcoSyncLogger.logEnvelope("SEND", "clip_set", "share")
        if (ws.send(msg)) {
            DiagnosticsLog.record("Clip", "Shared text (${clip.text.length} chars)")
        }
    }

    fun sendFileUri(uri: android.net.Uri) {
        val ws = authenticatedSocket ?: return
        ioExecutor.execute {
            val offer = fileTransferManager.prepareOutbound(uri)
            if (offer == null) {
                DiagnosticsLog.record("File", "Failed to read selected file (or >500 MB)")
                return@execute
            }
            val msg = EnvelopeBuilder.buildFileOffer(offer)
            EcoSyncLogger.logEnvelope("SEND", "file_offer", offer.transferId)
            ws.send(msg)
        }
    }

    // MARK: - Discovery & Connection

    private fun connectWithDiscovery(isReconnect: Boolean) {
        if (_status.value.isPaused) return
        val creds = store.loadPairedCredentials() ?: return
        if (!hasLocalNetworkPermission()) {
            updateStatus(ConnectionPhase.PERMISSION_MISSING, "Local Network permission required", creds.macDeviceName)
            return
        }

        if (activeWifiNetwork == null) {
            val active = connectivityManager.activeNetwork
            val caps = active?.let { connectivityManager.getNetworkCapabilities(it) }
            if (active != null && caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                activeWifiNetwork = active
                retryState.onNetworkAvailable(active.networkHandle, System.currentTimeMillis())
                DiagnosticsLog.record("Net", "Recovered Wi-Fi net=${active.networkHandle} via activeNetwork")
            }
        }

        val attemptGen = connectGuard.tryBegin(
            hasActiveSocket = activeSocket != null,
            networkHandle = activeWifiNetwork?.networkHandle,
            preempt = false,
        )
        if (attemptGen == null) {
            DiagnosticsLog.record("Conn", "Skipping duplicate connect: attempt already in flight or active")
            return
        }
        reconnectFuture?.cancel(false)
        reconnectFuture = null

        val nowMs = System.currentTimeMillis()
        if (outageStartMs == 0L) {
            outageStartMs = nowMs
        }
        val outageDurationMs = nowMs - outageStartMs
        val msSinceLastNsd = if (lastNsdWindowStartMs == 0L) Long.MAX_VALUE else (nowMs - lastNsdWindowStartMs)

        // Probe saved host:port immediately on the normal backoff schedule
        openWebSocket(
            host = creds.host,
            port = creds.port,
            fingerprint = creds.certFingerprint,
            macName = creds.macDeviceName,
            pairToken = null,
            deviceSecret = creds.deviceSecret,
            claimedGeneration = attemptGen,
        )

        // Run NSD in parallel under the battery-safe NSD policy (continuous first 60s, then 7s/min)
        if (NsdPolicy.shouldStartNsdWindow(outageDurationMs, msSinceLastNsd, isNsdRunning)) {
            isNsdRunning = true
            lastNsdWindowStartMs = nowMs
            val windowMs = NsdPolicy.windowDurationMs(outageDurationMs)
            nsdDiscovery.discoverMac(creds.macDeviceId, timeoutMs = windowMs) { discovered ->
                isNsdRunning = false
                if (isStopping || authenticatedSocket != null || _status.value.isPaused || discovered == null || pendingQrPair != null || store.loadPairedCredentials()?.macDeviceId != creds.macDeviceId) {
                    return@discoverMac
                }
                store.updateHostPort(discovered.host, discovered.port)
                val newTarget = "${discovered.host}:${discovered.port}"
                updateStatus(mdnsEndpoint = newTarget, macEndpoint = newTarget)
                if (_status.value.phase != ConnectionPhase.CONNECTED && !_status.value.isPaused && (currentAttemptTarget != newTarget || activeSocket == null)) {
                    DiagnosticsLog.record("Conn", "NSD resolved $newTarget in parallel; switching immediately")
                    openWebSocket(
                        host = discovered.host,
                        port = discovered.port,
                        fingerprint = creds.certFingerprint,
                        macName = creds.macDeviceName,
                        pairToken = null,
                        deviceSecret = creds.deviceSecret,
                        preempt = true,
                    )
                }
            }
        }
    }

    private fun openWebSocket(
        host: String,
        port: Int,
        fingerprint: String,
        macName: String,
        pairToken: String?,
        deviceSecret: String?,
        preempt: Boolean = false,
        claimedGeneration: Long? = null,
    ) {
        val attemptGen = claimedGeneration ?: connectGuard.tryBegin(
            hasActiveSocket = activeSocket != null,
            networkHandle = activeWifiNetwork?.networkHandle,
            preempt = preempt,
        ) ?: run {
            DiagnosticsLog.record("Conn", "Skipping duplicate openWebSocket($host:$port): attempt already in flight or active")
            return
        }

        val target = "$host:$port"
        val netId = activeWifiNetwork?.networkHandle?.toString() ?: "none"
        val connectTimeoutMs = retryState.nextConnectTimeoutMs(
            nowMs = System.currentTimeMillis(),
            isInitialQrPair = pairToken != null,
        )

        try {
            synchronized(socketLock) {
                if (!connectGuard.owns(attemptGen)) return
                if (pairToken == null && (authenticatedSocket != null || _status.value.isPaused || isStopping)) {
                    connectGuard.release(attemptGen)
                    return
                }
                closeActiveSocket(1000, "reconnecting")
                heartbeat.reset()
                currentAttemptTarget = target
                updateStatus(ConnectionPhase.CONNECTING, "Connecting to $target", macName)
                DiagnosticsLog.record("WS", "Connecting to wss://$target (net=$netId, timeout=${connectTimeoutMs}ms)")

                val trustManager = PinnedFingerprintTrustManager(fingerprint) {
                    DiagnosticsLog.record("TLS", "Pinned leaf cert verified")
                    updateStatus(ConnectionPhase.PINNED_TLS_OK, "Pinned TLS verified for $target", macName)
                }
                val sslFactory = createBoundSslSocketFactory(trustManager, activeWifiNetwork)

                val clientBuilder = OkHttpClient.Builder()
                    .sslSocketFactory(sslFactory, trustManager)
                    .hostnameVerifier(PinnedFingerprintTrustManager.pinnedHostnameVerifier)
                    .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)

                activeWifiNetwork?.let { wifiNet ->
                    clientBuilder.socketFactory(wifiNet.socketFactory)
                }

                val client = clientBuilder.build()
                activeClient = client

                val request = Request.Builder().url("wss://$target").build()
                val androidId = store.getOrCreateAndroidDeviceId()
                val androidName = resolveAndroidDeviceName()

                activeSocket = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val hello = EnvelopeBuilder.buildHello(
                            deviceId = androidId,
                            deviceName = androidName,
                            appVersion = "0.1.0",
                            pairToken = pairToken,
                            deviceSecret = deviceSecret,
                        )
                        EcoSyncLogger.logEnvelope("SEND", "hello", if (pairToken != null) "initial" else "reconnect")
                        DiagnosticsLog.record("WS", "Connected; sent hello")
                        webSocket.send(hello)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        synchronized(socketLock) {
                            handleInboundMessage(webSocket, text, host, port, fingerprint, androidId, attemptGen)
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (webSocket !== authenticatedSocket) return
                        fileTransferManager.handleBinaryChunk(bytes.toByteArray())
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        DiagnosticsLog.record("WS", "Closing code=$code reason=$reason")
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = synchronized(socketLock) {
                        if (activeSocket !== webSocket) return
                        DiagnosticsLog.record("WS", "Closed [class=closed] code=$code reason=$reason target=$target net=$netId")
                        handleDisconnect("Closed ($code)", attemptGeneration = attemptGen)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = synchronized(socketLock) {
                        if (activeSocket !== webSocket) return
                        if ((t is SocketTimeoutException || !hasLocalNetworkPermission()) && !hasLocalNetworkPermission()) {
                            DiagnosticsLog.record("Perm", "Socket failure with ACCESS_LOCAL_NETWORK missing")
                            cancelTimers()
                            closeActiveSocket(1000, "permission_missing")
                            connectGuard.reset()
                            releaseWifiLock()
                            updateStatus(
                                phase = ConnectionPhase.PERMISSION_MISSING,
                                detail = "Local Network permission missing or revoked",
                                pairedMacName = store.loadPairedCredentials()?.macDeviceName,
                            )
                            return
                        }
                        val failureClass = SocketFailureClassifier.classify(t)
                        val causes = SocketFailureClassifier.describeCauseChain(t)
                        DiagnosticsLog.record("WS", "Failure [class=$failureClass] target=$target net=$netId causes=$causes")
                        handleDisconnect(
                            "$failureClass: ${t.message ?: t.javaClass.simpleName}",
                            failureClass = failureClass,
                            attemptGeneration = attemptGen,
                        )
                    }
                })
            }
        } catch (t: Throwable) {
            val failureClass = SocketFailureClassifier.classify(t)
            DiagnosticsLog.record("WS", "Failed to start socket [class=$failureClass] target=$target: ${t.message}")
            handleDisconnect(
                "$failureClass: ${t.message ?: t.javaClass.simpleName}",
                failureClass = failureClass,
                attemptGeneration = attemptGen,
            )
        }
    }

    private fun handleInboundMessage(
        webSocket: WebSocket,
        text: String,
        host: String,
        port: Int,
        fingerprint: String,
        androidId: String,
        attemptGeneration: Long,
    ) {
        if (activeSocket !== webSocket) return
        try {
            val header = EnvelopeHeader.parse(text)
            EcoSyncLogger.logEnvelope("RECV", header.type, header.id)

            if (webSocket !== authenticatedSocket && header.type !in setOf("pair_ok", "error")) return
            when (header.type) {
                "pair_ok" -> {
                    val pairOk = PairOkPayload.fromJson(header.payload)
                    val issuedSecret = pairOk.deviceSecret
                    if (issuedSecret != null) {
                        store.savePairedCredentials(
                            PairedMacCredentials(
                                macDeviceId = pairOk.deviceId,
                                macDeviceName = pairOk.deviceName,
                                host = host,
                                port = port,
                                certFingerprint = fingerprint,
                                androidDeviceId = androidId,
                                deviceSecret = issuedSecret,
                            ),
                        )
                        pendingQrPair = null
                        DiagnosticsLog.record("Pair", "Initial pair_ok; stored deviceSecret")
                    } else {
                        store.updateHostPort(host, port)
                        DiagnosticsLog.record("Pair", "Reconnect pair_ok from ${pairOk.deviceName} ($host:$port)")
                    }
                    authenticatedSocket = webSocket
                    retryState.onConnectSuccess()
                    connectGuard.release(attemptGeneration)
                    outageStartMs = 0L
                    lastNsdWindowStartMs = 0L
                    nsdDiscovery.stop()
                    isNsdRunning = false
                    acquireWifiLock()
                    updateStatus(
                        phase = ConnectionPhase.CONNECTED,
                        detail = "Connected to ${pairOk.deviceName}",
                        pairedMacName = pairOk.deviceName,
                        macEndpoint = "$host:$port",
                        isPaused = false,
                        backoffAttempt = 0,
                        deviceControlError = null,
                        isUnreachable = false,
                    )
                    updateConnectedNotification()
                    val initialState = deviceControlManager.currentState()
                    lastSentDeviceState = initialState
                    webSocket.send(EnvelopeBuilder.buildDeviceState(initialState, nearbyName.value))
                    syncWallpaperNow()
                    syncInstalledAppsNow()
                    startHeartbeatLoop(webSocket)
                }

                "pong" -> {
                    val seq = header.payload.getInt("seq")
                    val now = System.currentTimeMillis()
                    val latency = heartbeat.onPongReceived(seq, now)
                    if (latency != null) {
                        pongTimeoutFuture?.cancel(false)
                        pongTimeoutFuture = null
                        heartbeatSummary.recordPong(seq, latency, now)?.let { summary ->
                            DiagnosticsLog.record("Ping", summary.formatMessage())
                        }
                        updateStatus(
                            phase = ConnectionPhase.CONNECTED,
                            detail = "Connected (${latency}ms)",
                            pairedMacName = _status.value.pairedMacName,
                            lastHeartbeatMs = now,
                            lastLatencyMs = latency,
                        )
                    }
                }

                "unpair" -> {
                    val unpairReason = header.payload.optString("reason").trim().ifEmpty { null }
                    clearCredentialsWithDiagnostics(
                        reason = "mac_unpair",
                        errorCode = "none",
                        macMessage = unpairReason,
                    )
                    cancelTimers()
                    closeActiveSocket(1000, "remote_unpair")
                    connectGuard.reset()
                    releaseWifiLock()
                    updateStatus(ConnectionPhase.IDLE, "Unpaired by Mac", pairedMacName = null)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }

                "error" -> {
                    pendingQrPair = null
                    val err = ErrorPayload.fromJson(header.payload)
                    DiagnosticsLog.record("Proto", "Server error ${err.code} (fatal=${err.fatal}): ${err.message}")
                    val action = ErrorActionPolicy.decide(
                        code = err.code,
                        message = err.message,
                        fatal = err.fatal,
                        hasStoredSecret = store.loadPairedCredentials() != null,
                    )
                    when (action) {
                        ErrorRecoveryAction.ClearCredentialsAndStop -> {
                            clearCredentialsWithDiagnostics(
                                reason = "error:${err.code}",
                                errorCode = err.code,
                                macMessage = err.message,
                            )
                            cancelTimers()
                            closeActiveSocket(1002, err.code)
                            connectGuard.reset()
                            releaseWifiLock()
                            updateStatus(ConnectionPhase.ERROR, "Unauthorized: pairing revoked by Mac", null)
                        }

                        is ErrorRecoveryAction.StopWithFatalMessage -> {
                            cancelTimers()
                            closeActiveSocket(1002, err.code)
                            connectGuard.reset()
                            releaseWifiLock()
                            updateStatus(
                                ConnectionPhase.ERROR,
                                action.message,
                                store.loadPairedCredentials()?.macDeviceName,
                            )
                        }

                        is ErrorRecoveryAction.Reconnect -> {
                            cancelTimers()
                            closeActiveSocket(1002, err.code)
                            connectGuard.release(attemptGeneration)
                            releaseWifiLock()
                            scheduleReconnect(
                                immediate = false,
                                reason = "${action.reason}: ${err.message}",
                                failureClass = "server_${action.reason}",
                                overrideDelayMs = action.fastDelayMs,
                            )
                        }

                        ErrorRecoveryAction.IgnoreNonFatal -> Unit
                    }
                }

                "clip_set" -> {
                    if (!_status.value.autoSyncClipboard) return
                    val clip = ClipSetPayload.fromJson(header.payload)
                    mainHandler.post {
                        if (clipboardHelper.applyToSystemClipboard(applicationContext, clip)) {
                            DiagnosticsLog.record("Clip", "Applied Mac clipboard type=${clip.mimeType} bytes=${clip.text.toByteArray(Charsets.UTF_8).size}")
                        }
                    }
                }

                "file_offer" -> {
                    val offer = FileOfferPayload.fromJson(header.payload)
                    val (accepted, rejectReason) = fileTransferManager.handleOffer(offer)
                    if (accepted) {
                        webSocket.send(EnvelopeBuilder.buildFileAccept(offer.transferId))
                    } else {
                        webSocket.send(EnvelopeBuilder.buildFileReject(offer.transferId, rejectReason ?: "rejected"))
                    }
                }

                "file_accept" -> {
                    val transferId = header.payload.getString("transferId")
                    ioExecutor.execute {
                        fileTransferManager.streamOutbound(
                            transferId = transferId,
                            sendBinary = { frame -> webSocket.send(frame.toByteString()) },
                            sendComplete = { sha, ok ->
                                webSocket.send(EnvelopeBuilder.buildFileComplete(transferId, sha, ok))
                            },
                        )
                    }
                }

                "file_reject" -> {
                    val transferId = header.payload.getString("transferId")
                    fileTransferManager.cancelOutbound(transferId)
                    DiagnosticsLog.record("File", "Mac rejected transfer $transferId")
                }

                "file_complete" -> {
                    val complete = FileCompletePayload.fromJson(header.payload)
                    fileTransferManager.handleComplete(complete)
                }

                "notif_reply" -> {
                    val reply = NotifReplyPayload.fromJson(header.payload)
                    val listener = NotificationBridgeBus.listenerRef?.get()
                    val (ok, err) = listener?.replyFromMac(reply.notifId, reply.replyText)
                        ?: (false to "Notification listener not active")
                    DiagnosticsLog.record("Notif", "Executed quick reply ok=$ok")
                    webSocket.send(EnvelopeBuilder.buildNotifReplyResult(reply.notifId, ok, err))
                }

                "notif_dismiss" -> {
                    val dismiss = NotifDismissPayload.fromJson(header.payload)
                    NotificationBridgeBus.listenerRef?.get()?.dismissFromMac(dismiss.notifId)
                    DiagnosticsLog.record("Notif", "Dismissed notification from Mac")
                }

                "call_action" -> {
                    val callAction = CallActionPayload.fromJson(header.payload)
                    val (ok, err) = NotificationBridgeBus.listenerRef?.get()
                        ?.handleCallAction(callAction.notifId, callAction.action)
                        ?: (false to "Notification listener not active")
                    DiagnosticsLog.record("Call", "Executed call action=${callAction.action} ok=$ok err=${err ?: "none"}")
                    EcoSyncLogger.logEnvelope("SEND", "call_action_result", if (ok) "ok" else "err")
                    webSocket.send(EnvelopeBuilder.buildCallActionResult(callAction.notifId, callAction.action, ok, err))
                }

                "device_state" -> {
                    val state = DeviceStatePayload.fromJson(header.payload)
                    updateStatus(
                        macVolume = state.volume,
                        macMuted = state.muted,
                        macBrightness = state.brightness ?: _status.value.macBrightness,
                        macBatteryPercent = state.batteryPercent ?: _status.value.macBatteryPercent,
                        macIsCharging = state.isCharging ?: _status.value.macIsCharging,
                    )
                    if (_status.value.phase == ConnectionPhase.CONNECTED) {
                        updateConnectedNotification()
                    }
                }

                "device_control" -> {
                    val ctrl = DeviceControlPayload.fromJson(header.payload)
                    val (updated, err) = deviceControlManager.applyControl(ctrl)
                    webSocket.send(EnvelopeBuilder.buildDeviceState(updated, nearbyName.value))
                    if (err != null) {
                        DiagnosticsLog.record("Device", "Control ${ctrl.target} failed: $err")
                        webSocket.send(EnvelopeBuilder.buildDeviceControlResult(ctrl.target, ok = false, error = err))
                    }
                }

                "device_control_result" -> {
                    val res = DeviceControlResultPayload.fromJson(header.payload)
                    updateStatus(deviceControlError = if (res.ok) null else (res.error ?: "Mac control failed"))
                }

                "launch_app" -> {
                    val launch = LaunchAppPayload.fromJson(header.payload)
                    try {
                        val intent = packageManager.getLaunchIntentForPackage(launch.packageName)?.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (intent != null) {
                            startActivity(intent)
                            DiagnosticsLog.record("Apps", "startActivity dispatched for ${launch.packageName}")
                            webSocket.send(EnvelopeBuilder.buildLaunchAppResult(launch.packageName, ok = true))
                        } else {
                            val reason = "No launch intent for ${launch.packageName}"
                            DiagnosticsLog.record("Apps", reason)
                            webSocket.send(EnvelopeBuilder.buildLaunchAppResult(launch.packageName, ok = false, error = reason))
                        }
                    } catch (e: Exception) {
                        val reason = "${e::class.java.simpleName}: ${e.message ?: "Launch failed"}"
                        DiagnosticsLog.record("Apps", "Launch failed for ${launch.packageName}: $reason")
                        webSocket.send(EnvelopeBuilder.buildLaunchAppResult(launch.packageName, ok = false, error = reason))
                    }
                }
            }
        } catch (e: Exception) {
            DiagnosticsLog.record("Proto", "Failed to parse message: ${e.message}")
        }
    }

    private fun startHeartbeatLoop(webSocket: WebSocket) {
        pingFuture?.cancel(false)
        pongTimeoutFuture?.cancel(false)
        heartbeat.reset()

        pingFuture = scheduler.scheduleWithFixedDelay(
            {
                if (activeSocket !== webSocket || isStopping) return@scheduleWithFixedDelay
                val seq = heartbeat.startPing(System.currentTimeMillis())
                val pingMsg = EnvelopeBuilder.buildPing(seq)
                EcoSyncLogger.logEnvelope("SEND", "ping", "seq-$seq")
                val sent = webSocket.send(pingMsg)
                if (!sent) {
                    DiagnosticsLog.record("Ping", "Send failed for seq=$seq")
                    synchronized(socketLock) {
                        if (activeSocket === webSocket) {
                            closeActiveSocket(1001, "ping_failed")
                            handleDisconnect("Heartbeat send failed")
                        }
                    }
                    return@scheduleWithFixedDelay
                }
                pongTimeoutFuture?.cancel(false)
                pongTimeoutFuture = scheduler.schedule(
                    {
                        if (activeSocket === webSocket && heartbeat.isPongTimedOut(System.currentTimeMillis())) {
                            DiagnosticsLog.record("Ping", "Pong timeout (10s) for seq=$seq; closing & reconnecting")
                            closeActiveSocket(1001, "pong_timeout")
                            handleDisconnect("Pong timeout (10s)")
                        }
                    },
                    heartbeat.pongTimeoutMs,
                    TimeUnit.MILLISECONDS,
                )
            },
            heartbeat.pingIntervalMs,
            heartbeat.pingIntervalMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun handleDisconnect(
        reason: String,
        failureClass: String = "other",
        attemptGeneration: Long? = null,
    ) {
        pingFuture?.cancel(false)
        pongTimeoutFuture?.cancel(false)
        heartbeatSummary.flush()?.let { summary ->
            DiagnosticsLog.record("Ping", summary.formatMessage())
        }
        synchronized(socketLock) {
            authenticatedSocket = null
            activeSocket = null
        }
        if (attemptGeneration != null) {
            connectGuard.release(attemptGeneration)
        } else {
            connectGuard.reset()
        }
        releaseWifiLock()

        val creds = store.loadPairedCredentials()
        if (creds == null) {
            pendingQrPair = null
            updateStatus(ConnectionPhase.ERROR, reason, null)
            return
        }
        scheduleReconnect(immediate = false, reason = reason, failureClass = failureClass)
    }

    private fun scheduleReconnect(
        immediate: Boolean,
        reason: String,
        failureClass: String = "other",
        overrideDelayMs: Long? = null,
    ) {
        if (isStopping || connectGuard.isInFlight() || activeSocket != null) return
        if (_status.value.isPaused) {
            updateStatus(phase = ConnectionPhase.DISCONNECTED, detail = "Paused", isUnreachable = false)
            return
        }
        if (!_status.value.autoReconnectEnabled && !immediate) {
            val creds = store.loadPairedCredentials() ?: return
            updateNotification("Disconnected from ${creds.macDeviceName}")
            updateStatus(
                phase = ConnectionPhase.DISCONNECTED,
                detail = "Disconnected ($reason)",
                pairedMacName = creds.macDeviceName,
                backoffAttempt = 0,
                isUnreachable = false,
            )
            return
        }
        reconnectFuture?.cancel(false)
        val (attempt, delayMs) = if (immediate) {
            retryState.backoffAttempt to 0L
        } else {
            retryState.recordFailureAndNextDelayMs(
                failureClass = failureClass,
                nowMs = System.currentTimeMillis(),
                overrideDelayMs = overrideDelayMs,
            )
        }
        val creds = store.loadPairedCredentials() ?: return
        DiagnosticsLog.record("Backoff", "Reconnect in ${delayMs}ms (attempt=$attempt, reason=$reason)")
        updateNotification("Reconnecting to ${creds.macDeviceName}…")
        updateStatus(
            phase = ConnectionPhase.DISCONNECTED,
            detail = "Disconnected ($reason). Retrying in ${delayMs / 1000}s",
            pairedMacName = creds.macDeviceName,
            backoffAttempt = attempt,
            isUnreachable = attempt >= 3,
        )

        reconnectFuture = scheduler.schedule(
            {
                if (!isStopping && store.loadPairedCredentials() != null) {
                    connectWithDiscovery(isReconnect = true)
                }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    // MARK: - Helpers

    private fun createBoundSslSocketFactory(
        trustManager: PinnedFingerprintTrustManager,
        network: Network?,
    ): SSLSocketFactory {
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(trustManager), SecureRandom())
        val baseFactory = sslContext.socketFactory
        if (network == null) return baseFactory

        return object : SSLSocketFactory() {
            override fun getDefaultCipherSuites(): Array<String> = baseFactory.defaultCipherSuites
            override fun getSupportedCipherSuites(): Array<String> = baseFactory.supportedCipherSuites

            override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
                baseFactory.createSocket(s, host, port, autoClose)

            override fun createSocket(host: String?, port: Int): Socket {
                val raw = network.socketFactory.createSocket(host, port)
                return baseFactory.createSocket(raw, host, port, true)
            }

            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket {
                val raw = network.socketFactory.createSocket(host, port, localHost, localPort)
                return baseFactory.createSocket(raw, host, port, true)
            }

            override fun createSocket(host: InetAddress?, port: Int): Socket {
                val raw = network.socketFactory.createSocket(host, port)
                return baseFactory.createSocket(raw, host?.hostAddress, port, true)
            }

            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket {
                val raw = network.socketFactory.createSocket(address, port, localAddress, localPort)
                return baseFactory.createSocket(raw, address?.hostAddress, port, true)
            }
        }
    }

    private fun registerWifiCallback() {
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        try {
            connectivityManager.registerNetworkCallback(req, wifiCallback)
        } catch (e: Exception) {
            DiagnosticsLog.record("Net", "registerNetworkCallback failed: ${e.message}")
        }
    }

    private fun registerAudioStateReceiver() {
        if (audioReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(this, audioStateReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            audioReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterAudioStateReceiver() {
        if (!audioReceiverRegistered) return
        audioReceiverRegistered = false
        try {
            unregisterReceiver(audioStateReceiver)
        } catch (_: Exception) {
        }
    }

    private fun registerCallStateCallbackIfPermitted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (callStateCallback != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            NotificationBridgeBus.updateTelephonyState(null)
            DiagnosticsLog.record("Call", "READ_PHONE_STATE missing; TelephonyCallback disabled (notification fallback active)")
            return
        }
        val tm = telephonyManager ?: return
        try {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    val nowMs = System.currentTimeMillis()
                    NotificationBridgeBus.updateTelephonyState(state, nowMs)
                    DiagnosticsLog.record("Call", "Telephony state changed -> ${TelephonyCallState.name(state)}")
                    NotificationBridgeBus.listenerRef?.get()?.onTelephonyCallStateChanged(state, nowMs)
                }
            }
            tm.registerTelephonyCallback(mainExecutor, cb)
            callStateCallback = cb
            DiagnosticsLog.record("Call", "Registered TelephonyCallback for call state sync")
        } catch (e: Exception) {
            NotificationBridgeBus.updateTelephonyState(null)
            DiagnosticsLog.record("Call", "TelephonyCallback registration failed: ${e.message}")
        }
    }

    private fun unregisterCallStateCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cb = callStateCallback as? TelephonyCallback ?: return
        callStateCallback = null
        try {
            telephonyManager?.unregisterTelephonyCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun acquireWifiLock() {
        try {
            if (wifiLock == null) {
                wifiLock = wifiManager?.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "EcoSyncWifiLock",
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (e: Exception) {
            DiagnosticsLog.record("Net", "WifiLock acquire failed: ${e.message}")
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun clearCredentialsWithDiagnostics(
        reason: String,
        errorCode: String? = null,
        macMessage: String? = null,
    ) {
        DiagnosticsLog.recordCredentialsCleared(
            reason = reason,
            errorCode = errorCode,
            macMessage = macMessage,
        )
        store.clearPairedCredentials()
    }

    private fun closeActiveSocket(code: Int, reason: String) {
        synchronized(socketLock) {
            activeSocket?.let { ws ->
                authenticatedSocket = null
                activeSocket = null
                try {
                    ws.close(code, reason)
                } catch (_: Exception) {
                }
            }
            activeClient?.dispatcher?.executorService?.shutdown()
            activeClient = null
        }
    }

    private fun cancelTimers() {
        pingFuture?.cancel(false)
        pingFuture = null
        pongTimeoutFuture?.cancel(false)
        pongTimeoutFuture = null
        reconnectFuture?.cancel(false)
        reconnectFuture = null
    }

    private fun updateStatus(
        phase: ConnectionPhase = _status.value.phase,
        detail: String = _status.value.detail,
        pairedMacName: String? = _status.value.pairedMacName,
        lastHeartbeatMs: Long? = _status.value.lastHeartbeatMs,
        lastLatencyMs: Long? = _status.value.lastLatencyMs,
        backoffAttempt: Int = _status.value.backoffAttempt,
        autoSyncClipboard: Boolean = _status.value.autoSyncClipboard,
        mirrorNotifications: Boolean = _status.value.mirrorNotifications,
        transferProgress: TransferProgress? = _status.value.transferProgress,
        lastReceivedFileName: String? = _status.value.lastReceivedFileName,
        lastCompletedFileIsOutbound: Boolean = _status.value.lastCompletedFileIsOutbound,
        lastReceivedFileAtMs: Long? = _status.value.lastReceivedFileAtMs,
        macVolume: Double? = _status.value.macVolume,
        macMuted: Boolean = _status.value.macMuted,
        macBrightness: Double? = _status.value.macBrightness,
        macBatteryPercent: Int? = _status.value.macBatteryPercent,
        macIsCharging: Boolean = _status.value.macIsCharging,
        deviceControlError: String? = _status.value.deviceControlError,
        isUnreachable: Boolean = _status.value.isUnreachable,
        macEndpoint: String? = _status.value.macEndpoint,
        mdnsEndpoint: String? = _status.value.mdnsEndpoint,
        isPaused: Boolean = _status.value.isPaused,
        autoReconnectEnabled: Boolean = _status.value.autoReconnectEnabled,
        androidDeviceName: String = _status.value.androidDeviceName,
    ) {
        _status.value = ServiceStatusSnapshot(
            phase = phase,
            detail = detail,
            pairedMacName = pairedMacName,
            lastHeartbeatMs = lastHeartbeatMs,
            lastLatencyMs = lastLatencyMs,
            backoffAttempt = backoffAttempt,
            autoSyncClipboard = autoSyncClipboard,
            mirrorNotifications = mirrorNotifications,
            transferProgress = transferProgress,
            lastReceivedFileName = lastReceivedFileName,
            lastCompletedFileIsOutbound = lastCompletedFileIsOutbound,
            lastReceivedFileAtMs = lastReceivedFileAtMs,
            macVolume = macVolume,
            macMuted = macMuted,
            macBrightness = macBrightness,
            macBatteryPercent = macBatteryPercent,
            macIsCharging = macIsCharging,
            deviceControlError = deviceControlError,
            isUnreachable = isUnreachable,
            macEndpoint = macEndpoint,
            mdnsEndpoint = mdnsEndpoint,
            isPaused = isPaused,
            autoReconnectEnabled = autoReconnectEnabled,
            androidDeviceName = androidDeviceName,
        )
    }

    private fun startAsConnectedDeviceForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateConnectedNotification() = updateNotification(connectedNotificationText())

    private fun connectedNotificationText(): String {
        val snap = _status.value
        val macName = snap.pairedMacName ?: "Mac"
        val batteryText = snap.macBatteryPercent?.let { pct ->
            val charging = if (snap.macIsCharging) " ⚡" else ""
            " · Mac $pct%$charging"
        }.orEmpty()
        return "Connected to $macName$batteryText"
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Orbit")
            .setContentText(text)
            .setSmallIcon(
                if (_status.value.phase == ConnectionPhase.CONNECTED) com.ecosync.app.R.drawable.ic_connected_laptop
                else android.R.drawable.stat_notify_sync
            )
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun detectHotspotActive(): Boolean {
        val net = activeWifiNetwork ?: connectivityManager.activeNetwork
        val ifaceName = net?.let {
            runCatching { connectivityManager.getLinkProperties(it)?.interfaceName }.getOrNull()
        }
        return HotspotDetector.detectActiveHotspot(activeWifiInterfaceName = ifaceName)
    }

    private fun startPeriodicStatusLogging() {
        statusLogFuture?.cancel(false)
        statusLogFuture = scheduler.scheduleWithFixedDelay(
            {
                if (isStopping) return@scheduleWithFixedDelay
                logPeriodicStatusSnapshot()
            },
            300_000L,
            300_000L,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun logPeriodicStatusSnapshot() {
        val snap = _status.value
        val connected = snap.phase == ConnectionPhase.CONNECTED
        val lastPongMs = snap.lastHeartbeatMs
        val secSincePong = if (lastPongMs != null) {
            ((System.currentTimeMillis() - lastPongMs) / 1000L).coerceAtLeast(0L).toString()
        } else {
            "never"
        }
        val (battPct, isCharging) = deviceControlManager.readBatterySnapshot()
        val hotspotActive = detectHotspotActive()
        DiagnosticsLog.record(
            "Status",
            "5m check: connected=$connected lastPongAgeSec=$secSincePong batteryPct=${battPct ?: -1} charging=${isCharging ?: false} hotspot=$hotspotActive",
        )
    }

    private fun logServiceStartupDiagnostics(trigger: String = "onCreate") {
        val startedAt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
            .format(java.util.Date())
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(packageName) == true
        val powerSave = pm?.isPowerSaveMode == true
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val bucketName = when (val bucket = usm?.appStandbyBucket) {
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "ACTIVE"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "WORKING_SET"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "FREQUENT"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "RARE"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "RESTRICTED"
            null -> "UNKNOWN"
            else -> "BUCKET_$bucket"
        }
        val (battPct, isCharging) = deviceControlManager.readBatterySnapshot()
        val hotspotActive = detectHotspotActive()
        val prevExitSummary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val reasons = am?.getHistoricalProcessExitReasons(packageName, 0, 3).orEmpty()
                if (reasons.isEmpty()) {
                    "none"
                } else {
                    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    reasons.joinToString("; ") { info ->
                        val rName = ProcessExitFormatter.reasonName(info.reason)
                        val t = fmt.format(java.util.Date(info.timestamp))
                        val desc = info.description?.replace('\n', ' ')?.take(80) ?: "none"
                        "$rName(${info.reason},status=${info.status},imp=${info.importance},at=$t,desc=$desc)"
                    }
                }
            }.getOrElse { "err:${it.javaClass.simpleName}" }
        } else {
            "api<30"
        }
        DiagnosticsLog.record(
            "Service",
            "Started ($trigger) at $startedAt | build=${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA}) | batteryPct=${battPct ?: -1} | charging=${isCharging ?: false} | powerSave=$powerSave | batteryExempt=$ignoringBattery | standbyBucket=$bucketName | hotspot=$hotspotActive | prevExit=[$prevExitSummary]",
        )
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Orbit Connection",
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val CHANNEL_ID = "ecosync_connection"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "ecosync_prefs"
        private const val KEY_AUTO_SYNC_CLIPBOARD = "auto_sync_clipboard"
        private const val KEY_MIRROR_NOTIFICATIONS = "mirror_notifications"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_CUSTOM_DEVICE_NAME = "custom_device_name"
    }
}
