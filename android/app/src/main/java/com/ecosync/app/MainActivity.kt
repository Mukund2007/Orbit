package com.ecosync.app

import android.Manifest
import android.app.DownloadManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ecosync.app.data.KeystoreCredentialStore
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.protocol.PairingQrPayload
import com.ecosync.app.service.ClipboardTileService
import com.ecosync.app.service.ConnectionPhase
import com.ecosync.app.service.EcoSyncService
import com.ecosync.app.service.ServiceStatusSnapshot
import com.ecosync.app.ui.components.EcoSyncIcons
import com.ecosync.app.ui.components.GlassBackdrop
import com.ecosync.app.ui.components.GlassCard
import com.ecosync.app.ui.components.GlassFloatingBottomBar
import com.ecosync.app.ui.components.segmentedGlassShape
import com.ecosync.app.ui.screens.SettingsTabScreen
import com.ecosync.app.ui.theme.EcoSyncColors
import com.ecosync.app.ui.theme.EcoSyncTheme
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var serviceState by mutableStateOf<EcoSyncService?>(null)
    private var isBound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceState = (binder as? EcoSyncService.LocalBinder)?.getService()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceState = null
        }
    }

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, EcoSyncService::class.java)
        val store = KeystoreCredentialStore(applicationContext)
        if (store.loadPairedCredentials() != null) {
            ContextCompat.startForegroundService(this, intent)
        }
        isBound = bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagnosticsLog.init(applicationContext)
        enableEdgeToEdge()
        setContent {
            EcoSyncTheme {
                EcoSyncAppScreen(
                    activity = this,
                    service = serviceState,
                )
            }
        }
    }
}

@Composable
private fun EcoSyncAppScreen(
    activity: ComponentActivity,
    service: EcoSyncService?,
) {
    val snapshot by (service?.status?.collectAsState() ?: remember { mutableStateOf(ServiceStatusSnapshot()) })
    var selectedTab by remember { mutableIntStateOf(0) }
    var showLocalNetRationale by remember { mutableStateOf(false) }
    var hasLocalNetPerm by remember { mutableStateOf(checkLocalNetPermission(activity)) }
    var hasNotifPerm by remember { mutableStateOf(checkNotifPermission(activity)) }
    var hasNotifAccess by remember { mutableStateOf(checkNotificationListenerEnabled(activity)) }
    var hasAnswerCallPerm by remember { mutableStateOf(checkAnswerCallPermission(activity)) }
    var hasPhoneStatePerm by remember { mutableStateOf(checkPhoneStatePermission(activity)) }
    var hasContactsPerm by remember { mutableStateOf(checkContactsPermission(activity)) }
    var isBatteryExempt by remember { mutableStateOf(checkBatteryExemption(activity)) }
    var isStandbyRestricted by remember { mutableStateOf(checkStandbyRestricted(activity)) }
    var qrError by remember { mutableStateOf<String?>(null) }

    val localNetLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasLocalNetPerm = granted
        if (granted) {
            service?.onPermissionGranted()
        } else {
            DiagnosticsLog.record("Perm", "ACCESS_LOCAL_NETWORK denied")
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotifPerm = granted
    }

    val callPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        hasAnswerCallPerm = results[Manifest.permission.ANSWER_PHONE_CALLS] ?: checkAnswerCallPermission(activity)
        hasPhoneStatePerm = results[Manifest.permission.READ_PHONE_STATE] ?: checkPhoneStatePermission(activity)
        hasContactsPerm = results[Manifest.permission.READ_CONTACTS] ?: checkContactsPermission(activity)
        if (hasPhoneStatePerm) {
            service?.onPhonePermissionGranted()
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            service?.sendFileUri(uri)
        }
    }

    val wallpaperPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            service?.setCustomWallpaperUri(uri)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, service) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocalNetPerm = checkLocalNetPermission(activity)
                hasNotifPerm = checkNotifPermission(activity)
                hasNotifAccess = checkNotificationListenerEnabled(activity)
                hasAnswerCallPerm = checkAnswerCallPermission(activity)
                hasPhoneStatePerm = checkPhoneStatePermission(activity)
                hasContactsPerm = checkContactsPermission(activity)
                isBatteryExempt = checkBatteryExemption(activity)
                isStandbyRestricted = checkStandbyRestricted(activity)
                if (hasLocalNetPerm && snapshot.phase == ConnectionPhase.PERMISSION_MISSING) {
                    service?.onPermissionGranted()
                }
                val fromTile = activity.intent?.getBooleanExtra(ClipboardTileService.EXTRA_SEND_CLIPBOARD, false) == true
                if (fromTile || snapshot.autoSyncClipboard) {
                    activity.intent?.removeExtra(ClipboardTileService.EXTRA_SEND_CLIPBOARD)
                    activity.window.decorView.post {
                        service?.sendCurrentClipboard()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showLocalNetRationale) {
        AlertDialog(
            onDismissRequest = { showLocalNetRationale = false },
            title = { Text("Local Network Access") },
            text = {
                Text(
                    "EcoSync connects directly to your Mac over Wi-Fi without cloud servers. " +
                        "Android 17 requires Local Network permission so your phone can discover and reach your Mac."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showLocalNetRationale = false
                    if (Build.VERSION.SDK_INT >= 37) {
                        localNetLauncher.launch(EcoSyncService.LOCAL_NETWORK_PERMISSION)
                    }
                }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLocalNetRationale = false }) {
                    Text("Not Now")
                }
            },
        )
    }

    val triggerQrScan: () -> Unit = {
        qrError = null
        if (!hasLocalNetPerm) {
            showLocalNetRationale = true
        } else {
            launchQrScanner(
                activity = activity,
                onSuccess = { qr ->
                    ContextCompat.startForegroundService(
                        activity,
                        Intent(activity, EcoSyncService::class.java),
                    )
                    service?.startQrPairing(qr)
                    selectedTab = 0
                },
                onError = { msg -> qrError = msg },
            )
        }
    }

    val isPaired = snapshot.pairedMacName != null || snapshot.phase == ConnectionPhase.CONNECTED

    GlassBackdrop {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            if (selectedTab == 0) {
                if (!isPaired) {
                    OnboardingScreen(
                        hasLocalNetPerm = hasLocalNetPerm,
                        hasNotifPerm = hasNotifPerm,
                        hasPhoneStatePerm = hasPhoneStatePerm,
                        hasAnswerCallPerm = hasAnswerCallPerm,
                        isBatteryExempt = isBatteryExempt,
                        snapshot = snapshot,
                        qrError = qrError,
                        onRequestLocalNet = { showLocalNetRationale = true },
                        onOpenAppSettings = { openAppSettings(activity) },
                        onRequestNotif = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onRequestCallPerms = {
                            callPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ANSWER_PHONE_CALLS,
                                    Manifest.permission.READ_PHONE_STATE,
                                    Manifest.permission.READ_CONTACTS,
                                ),
                            )
                        },
                        onRequestBatteryExemption = { openBatteryOptimizationSettings(activity) },
                        onScanQr = triggerQrScan,
                    )
                } else {
                    HomeGlassScreen(
                        snapshot = snapshot,
                        qrError = qrError,
                        hasLocalNetPerm = hasLocalNetPerm,
                        hasNotifAccess = hasNotifAccess,
                        hasAnswerCallPerm = hasAnswerCallPerm,
                        hasPhoneStatePerm = hasPhoneStatePerm,
                        hasContactsPerm = hasContactsPerm,
                        isBatteryExempt = isBatteryExempt,
                        isStandbyRestricted = isStandbyRestricted,
                        onOpenPermissions = { selectedTab = 1 },
                        onGrantPermission = { showLocalNetRationale = true },
                        onOpenAppSettings = { openAppSettings(activity) },
                        onOpenNotifListenerSettings = { openNotificationListenerSettings(activity) },
                        onRequestAnswerCallPerm = {
                            callPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ANSWER_PHONE_CALLS,
                                    Manifest.permission.READ_PHONE_STATE,
                                    Manifest.permission.READ_CONTACTS,
                                ),
                            )
                        },
                        onPickWallpaper = { wallpaperPickerLauncher.launch(arrayOf("image/*")) },
                        onRequestBatteryExemption = { openBatteryOptimizationSettings(activity) },
                        onSendClipboard = { service?.sendCurrentClipboard() },
                        onSendFile = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onToggleAutoReconnect = { enabled -> service?.setAutoReconnect(enabled) },
                        onToggleAutoSyncClipboard = { enabled -> service?.setAutoSyncClipboard(enabled) },
                        onToggleMirrorNotifications = { enabled ->
                            if (enabled && !hasNotifAccess) {
                                openNotificationListenerSettings(activity)
                            } else {
                                service?.setMirrorNotifications(enabled)
                            }
                        },
                        onSetMacVolume = { value -> service?.setMacVolume(value) },
                        onSetMacMuted = { muted -> service?.setMacMuted(muted) },
                        onSetMacBrightness = { value -> service?.setMacBrightness(value) },
                        onTogglePause = { paused -> service?.setPaused(paused) },
                        onReconnect = { service?.reconnectNow() },
                        onRescanQr = triggerQrScan,
                    )
                }
            } else {
                SettingsTabScreen(
                    snapshot = snapshot,
                    filterStore = service?.getNotificationFilterStore(),
                    hasLocalNetPerm = hasLocalNetPerm,
                    hasNotifPerm = hasNotifPerm,
                    hasNotifAccess = hasNotifAccess,
                    hasAnswerCallPerm = hasAnswerCallPerm,
                    hasPhoneStatePerm = hasPhoneStatePerm,
                    hasContactsPerm = hasContactsPerm,
                    isBatteryExempt = isBatteryExempt,
                    isStandbyRestricted = isStandbyRestricted,
                    onRequestLocalNet = { showLocalNetRationale = true },
                    onRequestNotif = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenNotifListenerSettings = { openNotificationListenerSettings(activity) },
                    onRequestCallPerms = {
                        callPermLauncher.launch(
                            arrayOf(
                                Manifest.permission.ANSWER_PHONE_CALLS,
                                Manifest.permission.READ_PHONE_STATE,
                                Manifest.permission.READ_CONTACTS,
                            ),
                        )
                    },
                    onRequestBatteryExemption = { openBatteryOptimizationSettings(activity) },
                    onOpenAppSettings = { openAppSettings(activity) },
                    onSaveDeviceName = { name -> service?.setCustomDeviceName(name) },
                    onToggleAutoReconnect = { enabled -> service?.setAutoReconnect(enabled) },
                    onToggleAutoSyncClipboard = { enabled -> service?.setAutoSyncClipboard(enabled) },
                    onToggleMirrorNotifications = { enabled ->
                        if (enabled && !hasNotifAccess) {
                            openNotificationListenerSettings(activity)
                        } else {
                            service?.setMirrorNotifications(enabled)
                        }
                    },
                    onReconnect = { service?.reconnectNow() },
                    onUnpair = { service?.unpair() },
                )
            }
        }

        GlassFloatingBottomBar(
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
            onScanQr = triggerQrScan,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun OnboardingScreen(
    hasLocalNetPerm: Boolean,
    hasNotifPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasAnswerCallPerm: Boolean,
    isBatteryExempt: Boolean,
    snapshot: ServiceStatusSnapshot,
    qrError: String?,
    onRequestLocalNet: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestNotif: () -> Unit,
    onRequestCallPerms: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onScanQr: () -> Unit,
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = 8.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopStatusStrip(snapshot = snapshot, isPaired = false, onTogglePause = {}, onReconnect = {})

        GlassCard(
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(62.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)),
                ) {
                    Icon(
                        imageVector = EcoSyncIcons.MacLaptop,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Text("Connect to your Mac", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Private, encrypted Wi-Fi link for clipboard, files, notifications, and calls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Button(
                    onClick = onScanQr,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .height(48.dp),
                ) {
                    Icon(EcoSyncIcons.QrCode, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Scan Mac Pairing QR", style = MaterialTheme.typography.titleSmall)
                }
            }
        }

        if (qrError != null) {
            GlassCard(
                shape = RoundedCornerShape(18.dp),
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = qrError,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ChecklistGlassCard(
                title = "Local Network Access",
                subtitle = if (hasLocalNetPerm) "Allowed on Wi-Fi" else "Required on Android 17 to reach Mac",
                done = hasLocalNetPerm,
                actionLabel = "Allow",
                shape = segmentedGlassShape(0, 4),
                onAction = onRequestLocalNet,
                secondaryLabel = if (!hasLocalNetPerm) "Settings" else null,
                onSecondary = onOpenAppSettings,
            )
            ChecklistGlassCard(
                title = "Background Service",
                subtitle = if (hasNotifPerm) "Notification enabled" else "Keeps link alive in background",
                done = hasNotifPerm,
                actionLabel = "Enable",
                shape = segmentedGlassShape(1, 4),
                onAction = onRequestNotif,
            )
            ChecklistGlassCard(
                title = "Unrestricted Battery",
                subtitle = if (isBatteryExempt) "Protected from Samsung sleep" else "Prevents sleep when screen is locked",
                done = isBatteryExempt,
                actionLabel = "Allow",
                shape = segmentedGlassShape(2, 4),
                onAction = onRequestBatteryExemption,
            )
            val hasCallReady = hasPhoneStatePerm && hasAnswerCallPerm
            ChecklistGlassCard(
                title = "Phone & Call Detection",
                subtitle = when {
                    hasCallReady -> "Call ringing, timer & Answer/End enabled"
                    !hasPhoneStatePerm -> "Recommended: lets EcoSync read RINGING vs active calls accurately"
                    else -> "Recommended: allow Answer Phone Calls for Mac call controls"
                },
                done = hasCallReady,
                actionLabel = "Allow",
                shape = segmentedGlassShape(3, 4),
                onAction = onRequestCallPerms,
                secondaryLabel = if (!hasCallReady) "Settings" else null,
                onSecondary = onOpenAppSettings,
            )
        }
    }
}

@Composable
private fun ChecklistGlassCard(
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    shape: Shape,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    GlassCard(shape = shape, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(
                        if (done) EcoSyncColors.ConnectedGreen.copy(alpha = 0.18f)
                        else EcoSyncColors.WarningAmber.copy(alpha = 0.18f),
                    ),
            ) {
                Icon(
                    imageVector = if (done) Icons.Rounded.Check else Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = if (done) EcoSyncColors.ConnectedGreen else EcoSyncColors.WarningAmber,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (!done) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (secondaryLabel != null && onSecondary != null) {
                        TextButton(onClick = onSecondary, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(secondaryLabel)
                        }
                    }
                    FilledTonalButton(
                        onClick = onAction,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(actionLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun TopStatusStrip(
    snapshot: ServiceStatusSnapshot,
    isPaired: Boolean,
    onTogglePause: (Boolean) -> Unit,
    onReconnect: () -> Unit,
) {
    val (statusLabel, dotColor) = when {
        snapshot.isPaused -> "Paused" to MaterialTheme.colorScheme.onSurfaceVariant
        snapshot.phase == ConnectionPhase.CONNECTED -> "Connected" to EcoSyncColors.ConnectedGreen
        snapshot.phase == ConnectionPhase.DISCOVERING ||
            snapshot.phase == ConnectionPhase.CONNECTING ||
            snapshot.phase == ConnectionPhase.PINNED_TLS_OK -> "Connecting…" to EcoSyncColors.WarningAmber
        snapshot.phase == ConnectionPhase.PERMISSION_MISSING -> "Permission Missing" to EcoSyncColors.ErrorRed
        snapshot.phase == ConnectionPhase.ERROR -> "Error" to EcoSyncColors.ErrorRed
        snapshot.phase == ConnectionPhase.DISCONNECTED -> "Disconnected" to EcoSyncColors.WarningAmber
        else -> "EcoSync" to MaterialTheme.colorScheme.primary
    }

    GlassCard(
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val isLiveConnected = snapshot.phase == ConnectionPhase.CONNECTED && !snapshot.isPaused
                val beaconTransition = rememberInfiniteTransition(label = "statusBeacon")
                val pulseScale by beaconTransition.animateFloat(
                    initialValue = 1f,
                    targetValue = if (isLiveConnected) 1.45f else 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1400, easing = EaseInOutSine),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "pulseScale",
                )
                val pulseAlpha by beaconTransition.animateFloat(
                    initialValue = 0.55f,
                    targetValue = 0.08f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1400, easing = EaseInOutSine),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "pulseAlpha",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(16.dp),
                ) {
                    if (isLiveConnected) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .graphicsLayer {
                                    scaleX = pulseScale
                                    scaleY = pulseScale
                                    alpha = pulseAlpha
                                }
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleSmall,
                )
                if (snapshot.phase == ConnectionPhase.CONNECTED) {
                    snapshot.lastLatencyMs?.let { ms ->
                        Text(
                            text = "· ${ms} ms",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (isPaired) {
                Surface(
                    onClick = {
                        if (snapshot.isPaused) {
                            onTogglePause(false)
                            onReconnect()
                        } else {
                            onTogglePause(true)
                        }
                    },
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = CircleShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (snapshot.isPaused) EcoSyncIcons.Play else EcoSyncIcons.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (snapshot.isPaused) "Resume" else "Pause",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            } else {
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HomeGlassScreen(
    snapshot: ServiceStatusSnapshot,
    qrError: String?,
    hasLocalNetPerm: Boolean,
    hasNotifAccess: Boolean,
    hasAnswerCallPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasContactsPerm: Boolean,
    isBatteryExempt: Boolean,
    isStandbyRestricted: Boolean,
    onOpenPermissions: () -> Unit,
    onGrantPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onRequestAnswerCallPerm: () -> Unit,
    onPickWallpaper: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onSendClipboard: () -> Unit,
    onSendFile: () -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleAutoSyncClipboard: (Boolean) -> Unit,
    onToggleMirrorNotifications: (Boolean) -> Unit,
    onSetMacVolume: (Double) -> Unit,
    onSetMacMuted: (Boolean) -> Unit,
    onSetMacBrightness: (Double) -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onRescanQr: () -> Unit,
) {
    val context = LocalContext.current
    val isConnected = snapshot.phase == ConnectionPhase.CONNECTED
    val scrollState = rememberScrollState()
    var isDraggingControl by remember { mutableStateOf(false) }
    var previousPhase by remember { mutableStateOf(snapshot.phase) }
    var showConnectedToast by remember { mutableStateOf(false) }
    var clipboardSentPulse by remember { mutableStateOf(false) }
    var lastCelebratedFileAtMs by remember { mutableLongStateOf(snapshot.lastReceivedFileAtMs ?: 0L) }
    var dismissedFileAtMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(snapshot.phase) {
        if (previousPhase != ConnectionPhase.CONNECTED && snapshot.phase == ConnectionPhase.CONNECTED) {
            showConnectedToast = true
        } else if (snapshot.phase != ConnectionPhase.CONNECTED) {
            showConnectedToast = false
        }
        previousPhase = snapshot.phase
    }

    LaunchedEffect(showConnectedToast) {
        if (showConnectedToast) {
            delay(3200L)
            showConnectedToast = false
        }
    }

    LaunchedEffect(clipboardSentPulse) {
        if (clipboardSentPulse) {
            delay(1400L)
            clipboardSentPulse = false
        }
    }

    LaunchedEffect(snapshot.lastReceivedFileAtMs) {
        val ts = snapshot.lastReceivedFileAtMs ?: return@LaunchedEffect
        if (ts > lastCelebratedFileAtMs) {
            lastCelebratedFileAtMs = ts
        }
    }

    val transfer = snapshot.transferProgress
    val completedFileName = snapshot.lastReceivedFileName
    val completedFileAt = snapshot.lastReceivedFileAtMs ?: 0L
    val completedIsOutbound = snapshot.lastCompletedFileIsOutbound

    LaunchedEffect(completedFileAt, completedFileName) {
        if (completedFileName != null && completedFileAt > 0L && completedFileAt > dismissedFileAtMs) {
            delay(6500L)
            dismissedFileAtMs = completedFileAt
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = !isDraggingControl)
            .padding(top = 6.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopStatusStrip(
            snapshot = snapshot,
            isPaired = true,
            onTogglePause = onTogglePause,
            onReconnect = onReconnect,
        )

        AnimatedVisibility(
            visible = showConnectedToast && isConnected,
            enter = fadeIn(tween(260)) + expandVertically(tween(260)) + scaleIn(
                initialScale = 0.94f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
            ),
            exit = fadeOut(tween(280)) + shrinkVertically(tween(260)),
        ) {
            GlassCard(
                shape = CircleShape,
                tint = EcoSyncColors.ConnectedGreen.copy(alpha = 0.22f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = EcoSyncColors.ConnectedGreen,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Connected to ${snapshot.pairedMacName ?: "Mac"}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        HeroMacGlassCard(
            snapshot = snapshot,
            onQuickConnect = onReconnect,
        )

        if (qrError != null) {
            GlassCard(
                shape = RoundedCornerShape(18.dp),
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = qrError,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        // Live File Transfer Progress or AirSync-style Sent / Received Ripple Banner
        AnimatedVisibility(
            visible = transfer != null,
            enter = fadeIn(tween(220)) + expandVertically(tween(220)),
            exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
        ) {
            if (transfer != null) {
                ActiveFileTransferCard(transfer = transfer)
            }
        }
        AnimatedVisibility(
            visible = transfer == null && completedFileName != null && (completedFileAt == 0L || completedFileAt > dismissedFileAtMs),
            enter = fadeIn(tween(280)) + expandVertically(tween(280)) + scaleIn(
                initialScale = 0.90f,
                animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow),
            ),
            exit = fadeOut(tween(240)) + shrinkVertically(tween(220)) + scaleOut(targetScale = 0.94f),
        ) {
            if (completedFileName != null) {
                AnimatedTransferCompleteCard(
                    fileName = completedFileName,
                    isOutbound = completedIsOutbound,
                    macName = snapshot.pairedMacName,
                    triggerKey = completedFileAt,
                    onOpenDownloads = {
                        runCatching {
                            context.startActivity(
                                Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                    onDismiss = {
                        dismissedFileAtMs = completedFileAt.coerceAtLeast(1L)
                    },
                )
            }
        }

        // Expressive Quick Actions (Clipboard | Send File | Wallpaper)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            QuickGlassActionTile(
                icon = if (clipboardSentPulse) Icons.Rounded.Check else EcoSyncIcons.Clipboard,
                label = if (clipboardSentPulse) "Sent" else "Clipboard",
                enabled = isConnected,
                emphasized = false,
                highlightTint = if (clipboardSentPulse) EcoSyncColors.ConnectedGreen.copy(alpha = 0.24f) else null,
                onClick = {
                    clipboardSentPulse = true
                    onSendClipboard()
                },
                modifier = Modifier.weight(1f),
            )
            QuickGlassActionTile(
                icon = Icons.Rounded.Add,
                label = "Send File",
                enabled = isConnected,
                emphasized = true,
                onClick = onSendFile,
                modifier = Modifier.weight(1f),
            )
            QuickGlassActionTile(
                icon = EcoSyncIcons.Wallpaper,
                label = "Wallpaper",
                enabled = true,
                emphasized = false,
                onClick = onPickWallpaper,
                modifier = Modifier.weight(1f),
            )
        }

        // Remote Controls Glass Card (when connected)
        if (isConnected) {
            MacControlsGlassCard(
                macVolume = snapshot.macVolume ?: 0.5,
                macMuted = snapshot.macMuted,
                macBrightness = snapshot.macBrightness ?: 0.5,
                error = snapshot.deviceControlError,
                onVolumeChange = onSetMacVolume,
                onMutedChange = onSetMacMuted,
                onBrightnessChange = onSetMacBrightness,
                onDraggingChange = { isDraggingControl = it },
            )
        }

        // Configure Pill + Segmented Glass Continuity Cards
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
            shape = CircleShape,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = EcoSyncIcons.SettingsGear,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Configure",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SegmentedGlassToggleRow(
                icon = EcoSyncIcons.RefreshLink,
                title = "Auto re-connect",
                subtitle = "Attempted when disconnected unexpectedly",
                checked = snapshot.autoReconnectEnabled,
                shape = segmentedGlassShape(0, 3),
                onCheckedChange = onToggleAutoReconnect,
            )
            SegmentedGlassToggleRow(
                icon = EcoSyncIcons.Clipboard,
                title = "Auto-Sync Mac Clipboard",
                subtitle = "Paste text copied on your Mac",
                checked = snapshot.autoSyncClipboard,
                shape = segmentedGlassShape(1, 3),
                onCheckedChange = onToggleAutoSyncClipboard,
            )
            SegmentedGlassToggleRow(
                icon = Icons.Rounded.Notifications,
                title = "Mirror Notifications & Calls",
                subtitle = if (hasNotifAccess) "Popups, replies & calls on Mac" else "Notification Access needed",
                checked = snapshot.mirrorNotifications && hasNotifAccess,
                shape = segmentedGlassShape(2, 3),
                onCheckedChange = onToggleMirrorNotifications,
            )
        }

        // Unreachable Mac Banner
        if (snapshot.isUnreachable && !isConnected && !snapshot.isPaused) {
            GlassCard(
                shape = RoundedCornerShape(24.dp),
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Can't reach your Mac. Make sure both are on the same Wi-Fi",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onReconnect, shape = RoundedCornerShape(14.dp)) { Text("Retry") }
                        FilledTonalButton(onClick = onRescanQr, shape = RoundedCornerShape(14.dp)) { Text("Scan QR again") }
                    }
                }
            }
        }

        // Battery / Standby Warning Card
        if (!isBatteryExempt || isStandbyRestricted) {
            GlassCard(
                shape = RoundedCornerShape(24.dp),
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.38f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Background Reliability Warning",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        if (isStandbyRestricted) {
                            "App standby bucket is RESTRICTED. Android may throttle background reconnects."
                        } else {
                            "Battery optimization is enabled. Set EcoSync to Unrestricted so reconnects survive sleep."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isBatteryExempt) {
                            Button(onClick = onRequestBatteryExemption, shape = RoundedCornerShape(14.dp)) {
                                Text("Allow Unrestricted")
                            }
                        }
                        if (isStandbyRestricted) {
                            FilledTonalButton(onClick = onOpenAppSettings, shape = RoundedCornerShape(14.dp)) {
                                Text("Battery Settings")
                            }
                        }
                    }
                }
            }
        }

        // Quick Missing-Permissions Banner
        if (!hasLocalNetPerm || snapshot.phase == ConnectionPhase.PERMISSION_MISSING || !hasNotifAccess || !hasAnswerCallPerm || !hasPhoneStatePerm || !hasContactsPerm) {
            GlassCard(
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Permissions needed", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = onOpenPermissions) {
                            Text("Review all")
                        }
                    }
                    if (!hasLocalNetPerm || snapshot.phase == ConnectionPhase.PERMISSION_MISSING) {
                        Text("Local Network permission is missing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onGrantPermission, shape = RoundedCornerShape(14.dp)) { Text("Grant Local Network") }
                            FilledTonalButton(onClick = onOpenAppSettings, shape = RoundedCornerShape(14.dp)) { Text("App Settings") }
                        }
                    }
                    if (!hasNotifAccess) {
                        FilledTonalButton(
                            onClick = onOpenNotifListenerSettings,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Enable Notification Access")
                        }
                    }
                    if (!hasAnswerCallPerm || !hasPhoneStatePerm || !hasContactsPerm) {
                        FilledTonalButton(
                            onClick = onRequestAnswerCallPerm,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (!hasPhoneStatePerm) "Allow Call State & Controls" else "Allow Call Controls & Contact Names")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroMacGlassCard(
    snapshot: ServiceStatusSnapshot,
    onQuickConnect: () -> Unit,
) {
    val isConnected = snapshot.phase == ConnectionPhase.CONNECTED
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        // Upper Hero Card
        GlassCard(
            shape = segmentedGlassShape(0, 2, outer = 28.dp, inner = 8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isConnected) "Connected Device" else "Last Connected Device",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    snapshot.macBatteryPercent?.let { pct ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                            shape = CircleShape,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = if (snapshot.macIsCharging) EcoSyncIcons.Bolt else EcoSyncIcons.Battery,
                                    contentDescription = if (snapshot.macIsCharging) "Mac battery charging" else "Mac battery",
                                    tint = if (snapshot.macIsCharging) EcoSyncColors.ConnectedGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    "$pct%",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val floatTransition = rememberInfiniteTransition(label = "connectedMacFloat")
                    val floatY by floatTransition.animateFloat(
                        initialValue = -3f,
                        targetValue = 3f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(2400, easing = EaseInOutSine),
                            repeatMode = RepeatMode.Reverse,
                        ),
                        label = "macFloatY",
                    )
                    val haloScale by floatTransition.animateFloat(
                        initialValue = 1.0f,
                        targetValue = 1.32f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(2200, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                        label = "macHaloScale",
                    )
                    val haloAlpha by floatTransition.animateFloat(
                        initialValue = 0.34f,
                        targetValue = 0f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(2200, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                        label = "macHaloAlpha",
                    )

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(80.dp)
                            .offset(y = if (isConnected) floatY.dp else 0.dp),
                    ) {
                        if (isConnected) {
                            Box(
                                modifier = Modifier
                                    .size(66.dp)
                                    .graphicsLayer {
                                        scaleX = haloScale
                                        scaleY = haloScale
                                        alpha = haloAlpha
                                    }
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(66.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(
                                    if (isConnected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                                    else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                                ),
                        ) {
                            Icon(
                                imageVector = EcoSyncIcons.MacLaptop,
                                contentDescription = null,
                                tint = if (isConnected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }

                    Text(
                        text = snapshot.pairedMacName ?: "Mac",
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )

                    val subtitleText = when {
                        snapshot.isPaused -> "Connection paused"
                        isConnected && snapshot.lastHeartbeatMs != null ->
                            "Last heartbeat · ${timeFormatter.format(Date(snapshot.lastHeartbeatMs))}"
                        else -> snapshot.detail
                    }
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                if (!isConnected) {
                    Button(
                        onClick = onQuickConnect,
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(EcoSyncIcons.RefreshLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (snapshot.isPaused) "Resume & Connect" else "Quick Connect",
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
        }

        // Attached Bottom mDNS / Network Status Card (paired Mac only)
        val endpoint = snapshot.mdnsEndpoint ?: snapshot.macEndpoint ?: "Resolving on Wi-Fi…"
        val isMdns = snapshot.mdnsEndpoint != null
        GlassCard(
            shape = segmentedGlassShape(1, 2, outer = 28.dp, inner = 8.dp),
            onClick = { if (!isConnected) onQuickConnect() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = EcoSyncIcons.WifiBadge,
                    contentDescription = null,
                    tint = if (isConnected || isMdns) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = snapshot.pairedMacName ?: "Paired Mac",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = if (isMdns) "mDNS" else "TLS PINNED",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = endpoint,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveFileTransferCard(
    transfer: com.ecosync.app.network.TransferProgress,
) {
    val rawPct = if (transfer.totalBytes > 0L) {
        (transfer.bytesTransferred.toFloat() / transfer.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val smoothPct by animateFloatAsState(
        targetValue = rawPct,
        animationSpec = tween(durationMillis = 160, easing = EaseOutCubic),
        label = "fileTransferPct",
    )
    val bobTransition = rememberInfiniteTransition(label = "transferArrowBob")
    val arrowOffset by bobTransition.animateFloat(
        initialValue = if (transfer.isOutbound) 2.5f else -2.5f,
        targetValue = if (transfer.isOutbound) -2.5f else 2.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 620, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "arrowFloatOffset",
    )
    val accentColor = if (transfer.isOutbound) MaterialTheme.colorScheme.primary else EcoSyncColors.ConnectedGreen

    GlassCard(
        shape = RoundedCornerShape(22.dp),
        tint = accentColor.copy(alpha = 0.14f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.22f)),
            ) {
                Icon(
                    imageVector = if (transfer.isOutbound) EcoSyncIcons.ArrowUp else EcoSyncIcons.ArrowDown,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier
                        .size(20.dp)
                        .offset(y = arrowOffset.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${if (transfer.isOutbound) "Sending" else "Receiving"} ${transfer.fileName}",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${(smoothPct * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = accentColor,
                    )
                }
                LinearProgressIndicator(
                    progress = { smoothPct },
                    color = accentColor,
                    trackColor = accentColor.copy(alpha = 0.18f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                )
                Text(
                    text = "${formatTransferBytes(transfer.bytesTransferred)} / ${formatTransferBytes(transfer.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatTransferBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    return String.format(java.util.Locale.US, "%.1f MB", mb)
}

@Composable
private fun AnimatedTransferCompleteCard(
    fileName: String,
    isOutbound: Boolean,
    macName: String?,
    triggerKey: Long,
    onOpenDownloads: () -> Unit,
    onDismiss: () -> Unit,
) {
    val checkProgress = remember(triggerKey, fileName, isOutbound) { Animatable(0f) }
    val rippleProgress = remember(triggerKey, fileName, isOutbound) { Animatable(0f) }
    val badgeScale = remember(triggerKey, fileName, isOutbound) { Animatable(0.76f) }

    LaunchedEffect(triggerKey, fileName, isOutbound) {
        // Settle past the document-picker / sheet close animation so the celebration reads clearly.
        delay(150L)
        launch {
            badgeScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.50f, stiffness = Spring.StiffnessMediumLow),
            )
        }
        launch {
            rippleProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 820, easing = EaseOutCubic),
            )
        }
        delay(70L)
        checkProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 480, easing = EaseInOutSine),
        )
    }

    val accent = EcoSyncColors.ConnectedGreen
    val dirColor = if (isOutbound) MaterialTheme.colorScheme.primary else accent

    GlassCard(
        shape = RoundedCornerShape(22.dp),
        tint = accent.copy(alpha = 0.16f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val p = rippleProgress.value
                    if (p in 0.01f..0.99f) {
                        val maxRadius = size.minDimension * 0.56f
                        drawCircle(
                            color = accent.copy(alpha = (1f - p) * 0.55f),
                            radius = maxRadius * (0.45f + 0.55f * p),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                        val p2 = (p - 0.18f).coerceIn(0f, 1f)
                        if (p2 > 0f && p2 < 1f) {
                            drawCircle(
                                color = dirColor.copy(alpha = (1f - p2) * 0.38f),
                                radius = maxRadius * (0.42f + 0.58f * p2),
                                style = Stroke(width = 1.4.dp.toPx()),
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(38.dp)
                        .graphicsLayer {
                            scaleX = badgeScale.value
                            scaleY = badgeScale.value
                        }
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.24f)),
                ) {
                    Canvas(modifier = Modifier.size(20.dp)) {
                        val path = Path().apply {
                            moveTo(size.width * 0.20f, size.height * 0.54f)
                            lineTo(size.width * 0.42f, size.height * 0.76f)
                            lineTo(size.width * 0.82f, size.height * 0.28f)
                        }
                        val pm = PathMeasure().apply { setPath(path, false) }
                        val partial = Path()
                        pm.getSegment(0f, pm.length * checkProgress.value, partial, true)
                        drawPath(
                            path = partial,
                            color = accent,
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (isOutbound) "Sent $fileName" else "Received $fileName",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (isOutbound) EcoSyncIcons.ArrowUp else EcoSyncIcons.ArrowDown,
                        contentDescription = null,
                        tint = dirColor,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (isOutbound) "Delivered to ${macName ?: "Mac"}" else "Saved to Downloads/EcoSync",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!isOutbound) {
                FilledTonalButton(
                    onClick = onOpenDownloads,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("Open", style = MaterialTheme.typography.labelMedium)
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun QuickGlassActionTile(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    emphasized: Boolean,
    highlightTint: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = isSystemInDarkTheme()
    val tintColor = when {
        highlightTint != null -> highlightTint
        !enabled -> if (isDark) Color(0xFF141824).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.45f)
        emphasized -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
        else -> null
    }
    val fgColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        emphasized -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    GlassCard(
        shape = RoundedCornerShape(22.dp),
        tint = tintColor,
        contentColor = fgColor,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier.height(78.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = null, tint = fgColor, modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fgColor,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun MacControlsGlassCard(
    macVolume: Double,
    macMuted: Boolean,
    macBrightness: Double,
    error: String?,
    onVolumeChange: (Double) -> Unit,
    onMutedChange: (Boolean) -> Unit,
    onBrightnessChange: (Double) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
) {
    var volumeDraft by remember(macVolume) { mutableStateOf(macVolume.toFloat()) }
    var brightnessDraft by remember(macBrightness) { mutableStateOf(macBrightness.toFloat()) }

    GlassCard(
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (macMuted) EcoSyncIcons.VolumeOff else EcoSyncIcons.VolumeUp,
                        contentDescription = null,
                        tint = if (macMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        "Mac Sound",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(volumeDraft * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        onClick = { onMutedChange(!macMuted) },
                        color = if (macMuted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                        contentColor = if (macMuted) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = CircleShape,
                    ) {
                        Text(
                            text = if (macMuted) "Muted" else "Mute",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
                ControlSliderRow(
                    value = volumeDraft,
                    onValueChange = { volumeDraft = it },
                    onStep = { delta ->
                        val next = (volumeDraft + delta).coerceIn(0f, 1f)
                        volumeDraft = next
                        onVolumeChange(next.toDouble())
                    },
                    onDraggingChange = { dragging ->
                        onDraggingChange(dragging)
                        if (!dragging) {
                            onVolumeChange(volumeDraft.toDouble())
                        }
                    },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = EcoSyncIcons.Brightness,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        "Mac Display Brightness",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(brightnessDraft * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ControlSliderRow(
                    value = brightnessDraft,
                    onValueChange = { brightnessDraft = it },
                    onStep = { delta ->
                        val next = (brightnessDraft + delta).coerceIn(0f, 1f)
                        brightnessDraft = next
                        onBrightnessChange(next.toDouble())
                    },
                    onDraggingChange = { dragging ->
                        onDraggingChange(dragging)
                        if (!dragging) {
                            onBrightnessChange(brightnessDraft.toDouble())
                        }
                    },
                )
                if (!error.isNullOrBlank()) {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun ControlSliderRow(
    value: Float,
    onValueChange: (Float) -> Unit,
    onStep: (Float) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StepIconButton(label = "−", onClick = { onStep(-0.1f) })
        Slider(
            value = value,
            onValueChange = {
                onDraggingChange(true)
                onValueChange(it)
            },
            onValueChangeFinished = { onDraggingChange(false) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
            ),
            modifier = Modifier.weight(1f),
        )
        StepIconButton(label = "+", onClick = { onStep(0.1f) })
    }
}

@Composable
private fun StepIconButton(
    label: String,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier.size(32.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
private fun SegmentedGlassToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    shape: Shape,
    onCheckedChange: (Boolean) -> Unit,
) {
    GlassCard(
        shape = shape,
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(21.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

private fun launchQrScanner(
    activity: ComponentActivity,
    onSuccess: (PairingQrPayload) -> Unit,
    onError: (String) -> Unit,
) {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
        .build()
    GmsBarcodeScanning.getClient(activity, options)
        .startScan()
        .addOnSuccessListener { barcode ->
            val raw = barcode.rawValue
            if (raw.isNullOrBlank()) {
                onError("Empty QR payload")
                return@addOnSuccessListener
            }
            try {
                onSuccess(PairingQrPayload.parse(raw))
            } catch (e: Exception) {
                onError("Invalid QR: ${e.message}")
            }
        }
        .addOnFailureListener { e ->
            onError("QR scan failed: ${e.message}")
        }
}

private fun checkLocalNetPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 37) return true
    return ContextCompat.checkSelfPermission(
        context,
        EcoSyncService.LOCAL_NETWORK_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun checkNotifPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun checkBatteryExemption(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun checkStandbyRestricted(context: Context): Boolean {
    val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager
        ?: return false
    return usm.appStandbyBucket == android.app.usage.UsageStatsManager.STANDBY_BUCKET_RESTRICTED
}

private fun checkNotificationListenerEnabled(context: Context): Boolean {
    return NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
}

private fun checkAnswerCallPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ANSWER_PHONE_CALLS,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun checkPhoneStatePermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_PHONE_STATE,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun checkContactsPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CONTACTS,
    ) == PackageManager.PERMISSION_GRANTED
}

private fun openNotificationListenerSettings(activity: ComponentActivity) {
    activity.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
}

private fun openAppSettings(activity: ComponentActivity) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", activity.packageName, null),
    )
    activity.startActivity(intent)
}

private fun openBatteryOptimizationSettings(activity: ComponentActivity) {
    val intent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${activity.packageName}"),
    )
    try {
        activity.startActivity(intent)
    } catch (_: Exception) {
        activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}
