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
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontFamily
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
        setContent {
            MaterialTheme {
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
    var hasContactsPerm by remember { mutableStateOf(checkContactsPermission(activity)) }
    var isBatteryExempt by remember { mutableStateOf(checkBatteryExemption(activity)) }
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
        hasContactsPerm = results[Manifest.permission.READ_CONTACTS] ?: checkContactsPermission(activity)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            service?.sendFileUri(uri)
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
                hasContactsPerm = checkContactsPermission(activity)
                isBatteryExempt = checkBatteryExemption(activity)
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
            title = { Text("Local Network Access Required") },
            text = {
                Text(
                    "EcoSync connects directly to your Mac over your home Wi-Fi or phone hotspot. " +
                        "Android 17 requires Local Network permission so EcoSync can discover and reach your Mac."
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
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {},
                    label = { Text(if (isPaired) "Status" else "Onboarding") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {},
                    label = { Text("Diagnostics") },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
        ) {
            if (selectedTab == 0) {
                if (!isPaired) {
                    OnboardingScreen(
                        hasLocalNetPerm = hasLocalNetPerm,
                        hasNotifPerm = hasNotifPerm,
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
                        hasContactsPerm = hasContactsPerm,
                        isBatteryExempt = isBatteryExempt,
                        onGrantPermission = { showLocalNetRationale = true },
                        onOpenAppSettings = { openAppSettings(activity) },
                        onOpenNotifListenerSettings = { openNotificationListenerSettings(activity) },
                        onRequestAnswerCallPerm = {
                            callPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ANSWER_PHONE_CALLS,
                                    Manifest.permission.READ_CONTACTS,
                                ),
                            )
                        },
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
                        onReconnect = { service?.reconnectNow() },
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
    isBatteryExempt: Boolean,
    snapshot: ServiceStatusSnapshot,
    qrError: String?,
    onRequestLocalNet: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestNotif: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onScanQr: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("EcoSync Setup", style = MaterialTheme.typography.headlineSmall)

        if (snapshot.phase != ConnectionPhase.IDLE) {
            PhaseCard(snapshot)
        }
        if (qrError != null) {
            Text(qrError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Local Network Access", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (hasLocalNetPerm) "Granted — EcoSync can reach your Mac over Wi-Fi."
                    else "PERMISSION_MISSING — Required on Android 17 to connect to your Mac over Wi-Fi.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!hasLocalNetPerm) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onRequestLocalNet) { Text("Allow") }
                        OutlinedButton(onClick = onOpenAppSettings) { Text("App Settings") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Background Service Notification", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (hasNotifPerm) "Granted — Keeps the connection status visible."
                    else "Needed so Android allows EcoSync to hold your Mac connection in the background.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!hasNotifPerm) {
                    Button(onClick = onRequestNotif) { Text("Enable Notification") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("3. Battery Optimization Exemption", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (isBatteryExempt) "Exempted (Unrestricted) — Connection stays alive when locked."
                    else "Prevents Android and Samsung One UI from killing the Wi-Fi connection when your phone screen is locked.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!isBatteryExempt) {
                    Button(onClick = onRequestBatteryExemption) { Text("Disable Battery Optimization") }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = onScanQr,
        ) {
            Text("Scan Mac Pairing QR")
        }
    }
}

@Composable
private fun StatusScreen(
    snapshot: ServiceStatusSnapshot,
    hasLocalNetPerm: Boolean,
    hasNotifAccess: Boolean,
    hasAnswerCallPerm: Boolean,
    hasContactsPerm: Boolean,
    isBatteryExempt: Boolean,
    onGrantPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onRequestAnswerCallPerm: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onSendClipboard: () -> Unit,
    onSendFile: () -> Unit,
    onToggleAutoSyncClipboard: (Boolean) -> Unit,
    onToggleMirrorNotifications: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onUnpair: () -> Unit,
) {
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val isConnected = snapshot.phase == ConnectionPhase.CONNECTED
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("EcoSync Status", style = MaterialTheme.typography.headlineSmall)

        PhaseCard(snapshot)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Paired Mac: ${snapshot.pairedMacName ?: "None"}", style = MaterialTheme.typography.titleMedium)
                val hbText = snapshot.lastHeartbeatMs?.let { ts ->
                    val lat = snapshot.lastLatencyMs?.let { " (${it}ms)" } ?: ""
                    "${timeFormatter.format(Date(ts))}$lat"
                } ?: "Waiting for first pong…"
                Text("Last Heartbeat: $hbText", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Battery Optimization: ${if (isBatteryExempt) "Unrestricted" else "Optimized (may sleep)"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                snapshot.lastReceivedFileName?.let { fileName ->
                    Text("Last Received File: $fileName (Downloads/EcoSync)", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        snapshot.transferProgress?.let { tx ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val pct = if (tx.totalBytes > 0) (tx.bytesTransferred.toFloat() / tx.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                    Text("${if (tx.isOutbound) "Sending" else "Receiving"} ${tx.fileName} (${(pct * 100).toInt()}%)")
                    LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = isConnected, onClick = onSendClipboard) { Text("Send Clipboard") }
            Button(enabled = isConnected, onClick = onSendFile) { Text("Send File") }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Auto-Sync Mac Clipboard", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = snapshot.autoSyncClipboard, onCheckedChange = onToggleAutoSyncClipboard)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Mirror Notifications & Calls", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = snapshot.mirrorNotifications && hasNotifAccess, onCheckedChange = onToggleMirrorNotifications)
        }

        if (!hasNotifAccess) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Notification Access Needed", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "For sideloaded APKs on Android 13+: tap Enable below; if Android shows \"Restricted setting\", " +
                            "open App Settings → ⋮ (top-right) → Allow restricted settings, then return and enable EcoSync. " +
                            "Note: Android 15+ redacts OTP notifications automatically.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenNotifListenerSettings) { Text("Enable Notification Access") }
                        OutlinedButton(onClick = onOpenAppSettings) { Text("App Settings") }
                    }
                }
            }
        }

        if (!hasAnswerCallPerm || !hasContactsPerm) {
            OutlinedButton(onClick = onRequestAnswerCallPerm) {
                Text("Allow Call Answer & Contact Names")
            }
        }

        if (!hasLocalNetPerm || snapshot.phase == ConnectionPhase.PERMISSION_MISSING) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onGrantPermission) { Text("Grant Local Network") }
                OutlinedButton(onClick = onOpenAppSettings) { Text("App Settings") }
            }
        }

        if (!isBatteryExempt) {
            OutlinedButton(onClick = onRequestBatteryExemption) {
                Text("Allow Unrestricted Battery")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onReconnect) { Text("Reconnect") }
            OutlinedButton(onClick = onUnpair) { Text("Unpair") }
        }
    }
}

@Composable
private fun PhaseCard(snapshot: ServiceStatusSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when (snapshot.phase) {
                ConnectionPhase.CONNECTED -> MaterialTheme.colorScheme.primaryContainer
                ConnectionPhase.PERMISSION_MISSING,
                ConnectionPhase.ERROR -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(snapshot.phase.name, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(snapshot.detail, style = MaterialTheme.typography.bodyMedium)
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

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Diagnostics (${events.size}/200)", style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { DiagnosticsLog.buffer.clear() }) {
                Text("Clear")
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(events.asReversed()) { ev: DiagnosticEvent ->
                Text(
                    text = ev.formatLine(),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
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

private fun checkNotificationListenerEnabled(context: Context): Boolean {
    return NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
}

private fun checkAnswerCallPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ANSWER_PHONE_CALLS,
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
