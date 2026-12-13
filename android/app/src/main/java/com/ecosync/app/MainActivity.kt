package com.ecosync.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ecosync.app.data.KeystoreCredentialStore
import com.ecosync.app.diagnostics.DiagnosticEvent
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.protocol.PairingQrPayload
import com.ecosync.app.service.ClipboardTileService
import com.ecosync.app.service.ConnectionPhase
import com.ecosync.app.service.EcoSyncService
import com.ecosync.app.service.ServiceStatusSnapshot
import com.ecosync.app.ui.theme.EcoSyncColors
import com.ecosync.app.ui.theme.EcoSyncTheme
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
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

@OptIn(ExperimentalMaterial3Api::class)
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

    val isPaired = snapshot.pairedMacName != null || snapshot.phase == ConnectionPhase.CONNECTED

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = if (selectedTab == 1) "Diagnostics" else "EcoSync",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text(if (isPaired) "Home" else "Setup") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                    label = { Text("Diagnostics") },
                )
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp),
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
                        onScanQr = {
                            qrError = null
                            if (!hasLocalNetPerm) {
                                showLocalNetRationale = true
                                return@OnboardingScreen
                            }
                            launchQrScanner(
                                activity = activity,
                                onSuccess = { qr ->
                                    ContextCompat.startForegroundService(
                                        activity,
                                        Intent(activity, EcoSyncService::class.java),
                                    )
                                    service?.startQrPairing(qr)
                                },
                                onError = { msg -> qrError = msg },
                            )
                        },
                    )
                } else {
                    StatusScreen(
                        snapshot = snapshot,
                        hasLocalNetPerm = hasLocalNetPerm,
                        hasNotifAccess = hasNotifAccess,
                        hasAnswerCallPerm = hasAnswerCallPerm,
                        hasPhoneStatePerm = hasPhoneStatePerm,
                        hasContactsPerm = hasContactsPerm,
                        isBatteryExempt = isBatteryExempt,
                        isStandbyRestricted = isStandbyRestricted,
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
                        onReconnect = { service?.reconnectNow() },
                        onRescanQr = {
                            launchQrScanner(
                                activity = activity,
                                onSuccess = { qr -> service?.startQrPairing(qr) },
                                onError = { msg -> qrError = msg },
                            )
                        },
                        onUnpair = { service?.unpair() },
                    )
                }
            } else {
                DiagnosticsScreen()
            }
        }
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
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Connect to your Mac", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Private, encrypted Wi-Fi link for clipboard, files, notifications, and calls.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (snapshot.phase != ConnectionPhase.IDLE) {
            StatusHeroCard(snapshot = snapshot)
        }

        if (qrError != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = qrError,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        OutlinedCard(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ChecklistRow(
                    title = "Local Network Access",
                    subtitle = if (hasLocalNetPerm) "Allowed on Wi-Fi" else "Required on Android 17 to reach Mac",
                    done = hasLocalNetPerm,
                    actionLabel = "Allow",
                    onAction = onRequestLocalNet,
                    secondaryLabel = if (!hasLocalNetPerm) "Settings" else null,
                    onSecondary = onOpenAppSettings,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ChecklistRow(
                    title = "Background Service",
                    subtitle = if (hasNotifPerm) "Notification enabled" else "Keeps link alive in background",
                    done = hasNotifPerm,
                    actionLabel = "Enable",
                    onAction = onRequestNotif,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ChecklistRow(
                    title = "Unrestricted Battery",
                    subtitle = if (isBatteryExempt) "Protected from Samsung sleep" else "Prevents sleep when screen is locked",
                    done = isBatteryExempt,
                    actionLabel = "Allow",
                    onAction = onRequestBatteryExemption,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                val hasCallReady = hasPhoneStatePerm && hasAnswerCallPerm
                ChecklistRow(
                    title = "Phone & Call Detection",
                    subtitle = when {
                        hasCallReady -> "Call ringing, timer & Answer/End enabled"
                        !hasPhoneStatePerm -> "Recommended: lets EcoSync read RINGING vs active calls accurately"
                        else -> "Recommended: allow Answer Phone Calls for Mac call controls"
                    },
                    done = hasCallReady,
                    actionLabel = "Allow",
                    onAction = onRequestCallPerms,
                    secondaryLabel = if (!hasCallReady) "Settings" else null,
                    onSecondary = onOpenAppSettings,
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f, fill = false))

        Button(
            onClick = onScanQr,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Scan Mac Pairing QR", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ChecklistRow(
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(
                    if (done) EcoSyncColors.ConnectedGreen.copy(alpha = 0.16f)
                    else MaterialTheme.colorScheme.surfaceVariant,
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
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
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
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun StatusScreen(
    snapshot: ServiceStatusSnapshot,
    hasLocalNetPerm: Boolean,
    hasNotifAccess: Boolean,
    hasAnswerCallPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasContactsPerm: Boolean,
    isBatteryExempt: Boolean,
    isStandbyRestricted: Boolean,
    onGrantPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onRequestAnswerCallPerm: () -> Unit,
    onPickWallpaper: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onSendClipboard: () -> Unit,
    onSendFile: () -> Unit,
    onToggleAutoSyncClipboard: (Boolean) -> Unit,
    onToggleMirrorNotifications: (Boolean) -> Unit,
    onSetMacVolume: (Double) -> Unit,
    onSetMacMuted: (Boolean) -> Unit,
    onSetMacBrightness: (Double) -> Unit,
    onReconnect: () -> Unit,
    onRescanQr: () -> Unit,
    onUnpair: () -> Unit,
) {
    val isConnected = snapshot.phase == ConnectionPhase.CONNECTED
    val scrollState = rememberScrollState()
    var isDraggingControl by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = !isDraggingControl)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusHeroCard(snapshot = snapshot)

        // Quick Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilledTonalButton(
                enabled = isConnected,
                onClick = onSendClipboard,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Send Clipboard", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Button(
                enabled = isConnected,
                onClick = onSendFile,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Send File", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        // Mac Sound & Brightness Controls (distinct non-scrolling cards)
        if (isConnected) {
            MacSoundCard(
                macVolume = snapshot.macVolume ?: 0.5,
                macMuted = snapshot.macMuted,
                onVolumeChange = onSetMacVolume,
                onMutedChange = onSetMacMuted,
                onDraggingChange = { isDraggingControl = it },
            )
            MacBrightnessCard(
                macBrightness = snapshot.macBrightness ?: 0.5,
                error = snapshot.deviceControlError,
                onBrightnessChange = onSetMacBrightness,
                onDraggingChange = { isDraggingControl = it },
            )
        }

        // Active File Transfer Progress
        snapshot.transferProgress?.let { tx ->
            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val pct = if (tx.totalBytes > 0) (tx.bytesTransferred.toFloat() / tx.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "${if (tx.isOutbound) "Sending" else "Receiving"} ${tx.fileName}",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${(pct * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                    }
                    LinearProgressIndicator(
                        progress = { pct },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                    )
                }
            }
        } ?: snapshot.lastReceivedFileName?.let { fileName ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Saved $fileName to Downloads/EcoSync",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }

        // Sync Settings Card
        OutlinedCard(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                ToggleRow(
                    title = "Auto-Sync Mac Clipboard",
                    subtitle = "Paste text copied on your Mac",
                    checked = snapshot.autoSyncClipboard,
                    onCheckedChange = onToggleAutoSyncClipboard,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ToggleRow(
                    title = "Mirror Notifications & Calls",
                    subtitle = if (hasNotifAccess) "Popups, quick replies & calls on Mac" else "Notification Access needed",
                    checked = snapshot.mirrorNotifications && hasNotifAccess,
                    onCheckedChange = onToggleMirrorNotifications,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                OutlinedButton(
                    onClick = onPickWallpaper,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                ) {
                    Text("Set Companion Wallpaper")
                }
            }
        }

        // Unreachable Mac Banner
        if (snapshot.isUnreachable && !isConnected) {
            OutlinedCard(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Can't reach your Mac. Make sure both are on the same Wi-Fi",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onReconnect) { Text("Retry") }
                        OutlinedButton(onClick = onRescanQr) { Text("Scan QR again") }
                    }
                }
            }
        }

        // Battery / Standby Warning Card
        if (!isBatteryExempt || isStandbyRestricted) {
            OutlinedCard(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Background Reliability Warning",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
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
                            Button(onClick = onRequestBatteryExemption) {
                                Text("Allow Unrestricted")
                            }
                        }
                        if (isStandbyRestricted) {
                            OutlinedButton(onClick = onOpenAppSettings) {
                                Text("Battery Settings")
                            }
                        }
                    }
                }
            }
        }

        // Attention / Permissions Card (only visible if something needs action)
        if (!hasLocalNetPerm || snapshot.phase == ConnectionPhase.PERMISSION_MISSING || !hasNotifAccess || !isBatteryExempt || !hasAnswerCallPerm || !hasPhoneStatePerm || !hasContactsPerm) {
            OutlinedCard(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Rounded.Notifications,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text("Optional & Required Permissions", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }

                    if (!hasLocalNetPerm || snapshot.phase == ConnectionPhase.PERMISSION_MISSING) {
                        Text("Local Network permission is missing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onGrantPermission) { Text("Grant Local Network") }
                            OutlinedButton(onClick = onOpenAppSettings) { Text("App Settings") }
                        }
                    }

                    if (!hasNotifAccess) {
                        Text(
                            "Enable Notification Access for popups. For sideloaded APKs, if \"Restricted setting\" appears: App Settings → ⋮ → Allow restricted settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = onOpenNotifListenerSettings) { Text("Notification Access") }
                            OutlinedButton(onClick = onOpenAppSettings) { Text("App Settings") }
                        }
                    }

                    if (!hasAnswerCallPerm || !hasPhoneStatePerm || !hasContactsPerm) {
                        if (!hasPhoneStatePerm) {
                            Text(
                                "Phone state permission missing — call alerts fall back to notification metadata.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        OutlinedButton(
                            onClick = onRequestAnswerCallPerm,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (!hasPhoneStatePerm) "Allow Call State & Controls" else "Allow Call Controls & Contact Names")
                        }
                    }

                    if (!isBatteryExempt) {
                        OutlinedButton(
                            onClick = onRequestBatteryExemption,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Allow Unrestricted Battery")
                        }
                    }
                }
            }
        }

        // Bottom Device Actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilledTonalButton(
                onClick = onReconnect,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Reconnect")
            }

            TextButton(
                onClick = onUnpair,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Unpair")
            }
        }
    }
}

@Composable
private fun MacSoundCard(
    macVolume: Double,
    macMuted: Boolean,
    onVolumeChange: (Double) -> Unit,
    onMutedChange: (Boolean) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
) {
    var volumeDraft by remember(macVolume) { mutableStateOf(macVolume.toFloat()) }

    OutlinedCard(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Mac Sound", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("${(volumeDraft * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = {
                            val next = (volumeDraft - 0.1f).coerceIn(0f, 1f)
                            volumeDraft = next
                            onVolumeChange(next.toDouble())
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("-") }
                    FilledTonalButton(
                        onClick = {
                            val next = (volumeDraft + 0.1f).coerceIn(0f, 1f)
                            volumeDraft = next
                            onVolumeChange(next.toDouble())
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("+") }
                    FilledTonalButton(
                        onClick = { onMutedChange(!macMuted) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text(if (macMuted) "Unmute" else "Mute", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Slider(
                value = volumeDraft,
                onValueChange = {
                    onDraggingChange(true)
                    volumeDraft = it
                },
                onValueChangeFinished = {
                    onDraggingChange(false)
                    onVolumeChange(volumeDraft.toDouble())
                },
                valueRange = 0f..1f,
            )
        }
    }
}

@Composable
private fun MacBrightnessCard(
    macBrightness: Double,
    error: String?,
    onBrightnessChange: (Double) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
) {
    var brightnessDraft by remember(macBrightness) { mutableStateOf(macBrightness.toFloat()) }

    OutlinedCard(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Mac Display Brightness", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("${(brightnessDraft * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = {
                            val next = (brightnessDraft - 0.1f).coerceIn(0f, 1f)
                            brightnessDraft = next
                            onBrightnessChange(next.toDouble())
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("-") }
                    FilledTonalButton(
                        onClick = {
                            val next = (brightnessDraft + 0.1f).coerceIn(0f, 1f)
                            brightnessDraft = next
                            onBrightnessChange(next.toDouble())
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text("+") }
                }
            }
            Slider(
                value = brightnessDraft,
                onValueChange = {
                    onDraggingChange(true)
                    brightnessDraft = it
                },
                onValueChangeFinished = {
                    onDraggingChange(false)
                    onBrightnessChange(brightnessDraft.toDouble())
                },
                valueRange = 0f..1f,
            )
            if (!error.isNullOrBlank()) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun StatusHeroCard(snapshot: ServiceStatusSnapshot) {
    val isDark = isSystemInDarkTheme()
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    val (statusLabel, dotColor, pillBg) = when (snapshot.phase) {
        ConnectionPhase.CONNECTED -> Triple(
            "Connected",
            EcoSyncColors.ConnectedGreen,
            if (isDark) EcoSyncColors.ConnectedContainerDark else EcoSyncColors.ConnectedContainerLight,
        )
        ConnectionPhase.DISCOVERING, ConnectionPhase.CONNECTING, ConnectionPhase.PINNED_TLS_OK -> Triple(
            "Connecting…",
            EcoSyncColors.WarningAmber,
            if (isDark) EcoSyncColors.WarningContainerDark else EcoSyncColors.WarningContainerLight,
        )
        ConnectionPhase.PERMISSION_MISSING -> Triple(
            "Permission Missing",
            EcoSyncColors.ErrorRed,
            MaterialTheme.colorScheme.errorContainer,
        )
        ConnectionPhase.ERROR -> Triple(
            "Error",
            EcoSyncColors.ErrorRed,
            MaterialTheme.colorScheme.errorContainer,
        )
        ConnectionPhase.DISCONNECTED -> Triple(
            "Reconnecting",
            EcoSyncColors.WarningAmber,
            MaterialTheme.colorScheme.surfaceVariant,
        )
        ConnectionPhase.IDLE -> Triple(
            "Not Paired",
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceVariant,
        )
    }

    OutlinedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = pillBg,
                    shape = CircleShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                snapshot.lastLatencyMs?.let { ms ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = CircleShape,
                    ) {
                        Text(
                            "${ms} ms",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Text(
                snapshot.pairedMacName ?: "Ready to Pair",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )

            Text(
                snapshot.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            snapshot.lastHeartbeatMs?.let { ts ->
                Text(
                    "Last heartbeat · ${timeFormatter.format(Date(ts))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsScreen() {
    var events by remember { mutableStateOf(DiagnosticsLog.buffer.snapshot()) }

    DisposableEffect(Unit) {
        val listener: () -> Unit = {
            events = DiagnosticsLog.buffer.snapshot()
        }
        DiagnosticsLog.buffer.addListener(listener)
        onDispose { DiagnosticsLog.buffer.removeListener(listener) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${events.size} of ${DiagnosticsLog.buffer.capacity()} events · ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val context = LocalContext.current
                TextButton(
                    onClick = {
                        val header = "EcoSync Android ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})"
                        val logText = header + "\n" + events.joinToString("\n") { it.formatLine() }
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("EcoSync Diagnostics", logText))
                        android.widget.Toast.makeText(context, "Diagnostics copied", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    enabled = events.isNotEmpty(),
                ) {
                    Text("Copy log")
                }
                TextButton(onClick = { DiagnosticsLog.buffer.clear() }) {
                    Text("Clear")
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (events.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No diagnostic events yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(events.asReversed()) { ev: DiagnosticEvent ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = ev.formattedTime,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Surface(
                                color = categoryTint(ev.category).copy(alpha = 0.14f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = ev.category,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = categoryTint(ev.category),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                            Text(
                                text = ev.message,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun categoryTint(category: String): Color = when (category) {
    "Ping", "TLS", "Pair" -> EcoSyncColors.ConnectedGreen
    "Backoff", "Perm" -> EcoSyncColors.WarningAmber
    "Call", "Notif" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.secondary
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
