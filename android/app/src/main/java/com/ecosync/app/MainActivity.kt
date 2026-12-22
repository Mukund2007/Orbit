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
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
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
import com.ecosync.app.network.NearbyMac
import com.ecosync.app.network.NearbyMacBrowser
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
    var pairingError by remember { mutableStateOf<String?>(null) }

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

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, service) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocalNetPerm = checkLocalNetPermission(activity)
                service?.refreshVisibility()
                service?.syncWallpaperNow()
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
                    "Orbit connects directly to your Mac over Wi-Fi without cloud servers. " +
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

    var selectedMac by remember { mutableStateOf<NearbyMac?>(null) }
    var forget by remember { mutableStateOf(false) }
    if (forget) {
        AlertDialog(
            onDismissRequest = { forget = false },
            title = { Text("Forget this Mac?") },
            text = { Text("You’ll need a new code to reconnect. To take a break, use Pause on the home screen instead.") },
            confirmButton = { TextButton(onClick = { forget = false; service?.unpair() }) { Text("Forget Mac") } },
            dismissButton = { TextButton(onClick = { forget = false }) { Text("Cancel") } },
        )
    }
    selectedMac?.let { mac ->
        var digits by remember(mac) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { selectedMac = null },
            title = { Text("Connect to ${mac.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("On your Mac, choose Show code. Enter the code only if the Mac ID matches.")
                    Text("Mac ID  ${mac.identity}", style = MaterialTheme.typography.titleMedium)
                    androidx.compose.material3.OutlinedTextField(
                        value = digits, onValueChange = { digits = it.filter { ch -> ch in '0'..'9' }.take(8) },
                        singleLine = true, label = { Text("8-digit code") },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    )
                    if (snapshot.pairedMacName != null) Text("Connecting replaces your saved Mac.")
                }
            },
            confirmButton = {
                Button(enabled = digits.length == 8 && service != null, onClick = {
                    val target = PairingQrPayload(1, mac.id, mac.name, mac.host, mac.port, mac.fingerprint, digits)
                    ContextCompat.startForegroundService(activity, Intent(activity, EcoSyncService::class.java))
                    service?.startNearbyPairing(target)
                    selectedMac = null
                }) { Text("Connect") }
            },
            dismissButton = { TextButton(onClick = { selectedMac = null }) { Text("Cancel") } },
        )
    }
    val nearby: @Composable () -> Unit = {
        if (service != null && hasLocalNetPerm) NearbyMacCard(service, snapshot) { mac ->
            if (mac.supportsCode) selectedMac = mac
            else pairingError = "Update Orbit on your Mac to pair with a code."
        }
    }

    val isPaired = remember(service, snapshot.phase, snapshot.pairedMacName) { service?.savedMacId() != null } || snapshot.phase == ConnectionPhase.CONNECTED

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
                        nearby = nearby,
                        hasLocalNetPerm = hasLocalNetPerm,
                        hasNotifPerm = hasNotifPerm,
                        hasPhoneStatePerm = hasPhoneStatePerm,
                        hasAnswerCallPerm = hasAnswerCallPerm,
                        isBatteryExempt = isBatteryExempt,
                        snapshot = snapshot,
                        pairingError = pairingError,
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
                    )
                } else {
                    HomeGlassScreen(
                        nearby = nearby,
                        snapshot = snapshot,
                        pairingError = pairingError,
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
                        onRequestBatteryExemption = { openBatteryOptimizationSettings(activity) },
                        onSendClipboard = { service?.sendCurrentClipboard() },
                        onSendFile = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onSetMacVolume = { value -> service?.setMacVolume(value) },
                        onSetMacMuted = { muted -> service?.setMacMuted(muted) },
                        onSetMacBrightness = { value -> service?.setMacBrightness(value) },
                        onTogglePause = { paused -> service?.setPaused(paused) },
                        onReconnect = { service?.reconnectNow() },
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
                    onUnpair = { forget = true },
                )
            }
        }

        GlassFloatingBottomBar(
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun OnboardingScreen(
    nearby: @Composable () -> Unit,
    hasLocalNetPerm: Boolean,
    hasNotifPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasAnswerCallPerm: Boolean,
    isBatteryExempt: Boolean,
    snapshot: ServiceStatusSnapshot,
    pairingError: String?,
    onRequestLocalNet: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestNotif: () -> Unit,
    onRequestCallPerms: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = 8.dp, bottom = 132.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TopStatusStrip(snapshot = snapshot, isPaired = false, onTogglePause = {})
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
                Text("Connect your Mac", style = MaterialTheme.typography.headlineSmall)
                Text("Open Orbit on your Mac, then enter its code once. Future connections are automatic.",
                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        nearby()
        if (snapshot.phase == ConnectionPhase.ERROR) {
            Text(snapshot.detail, color = MaterialTheme.colorScheme.error)
        }

        if (pairingError != null) {
            GlassCard(
                shape = RoundedCornerShape(18.dp),
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = pairingError,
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
            if (!BuildConfig.LITE) ChecklistGlassCard(
                title = "Phone & Call Detection",
                subtitle = when {
                    hasCallReady -> "Call ringing, timer & Answer/End enabled"
                    !hasPhoneStatePerm -> "Recommended: lets Orbit read RINGING vs active calls accurately"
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
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Canvas(Modifier.size(28.dp)) {
            listOf(.14f, .42f, .7f, 1f, .56f, .32f, .12f).forEachIndexed { i, fraction ->
                val x = size.width * (i + 1) / 8
                val half = size.height * fraction * .44f
                drawLine(colors.primary, Offset(x, center.y - half), Offset(x, center.y + half),
                    strokeWidth = 2.1.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        Text("Orbit", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (isPaired) {
            TextButton(onClick = { onTogglePause(!snapshot.isPaused) }) {
                Icon(if (snapshot.isPaused) EcoSyncIcons.Play else EcoSyncIcons.Pause,
                    contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (snapshot.isPaused) "Resume" else "Pause")
            }
        }
    }
}

@Composable
private fun SyncWave(modifier: Modifier) {
    Canvas(modifier.background(Brush.horizontalGradient(
        listOf(Color(0xFF112933), Color(0xFF0E1C33), Color(0xFF1E244F))
    ))) {
        val w = size.width
        val h = size.height
        val brush = Brush.horizontalGradient(
            listOf(Color.Transparent, Color(0x6530CEEE), Color(0xFF70EFD6), Color(0xFF8989FF)),
            startX = w * .31f, endX = w,
        )
        repeat(33) { index ->
            val t = index / 32f
            val path = Path().apply {
                moveTo(w * .2f, h * (.52f + t * .8f))
                cubicTo(w * .61f, h * (1.85f - 1.42f * t),
                    w * .67f, h * (-.86f + 2.1f * t),
                    w * 1.08f, h * (.9f - 1.25f * t))
            }
            drawPath(path, brush, style = Stroke(width = .74.dp.toPx()))
        }
    }
}

@Composable
private fun HomeGlassScreen(
    nearby: @Composable () -> Unit,
    snapshot: ServiceStatusSnapshot,
    pairingError: String?,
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
    onRequestBatteryExemption: () -> Unit,
    onSendClipboard: () -> Unit,
    onSendFile: () -> Unit,
    onSetMacVolume: (Double) -> Unit,
    onSetMacMuted: (Boolean) -> Unit,
    onSetMacBrightness: (Double) -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onReconnect: () -> Unit,
) {
    val context = LocalContext.current
    val isConnected = snapshot.phase == ConnectionPhase.CONNECTED
    val scrollState = rememberScrollState()
    var isDraggingControl by remember { mutableStateOf(false) }
    var clipboardSentPulse by remember { mutableStateOf(false) }
    var lastCelebratedFileAtMs by remember { mutableLongStateOf(snapshot.lastReceivedFileAtMs ?: 0L) }
    var dismissedFileAtMs by remember { mutableLongStateOf(0L) }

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
        )

        HeroMacGlassCard(
            snapshot = snapshot,
            onQuickConnect = onReconnect,
        )
        if (!isConnected) nearby()

        if (pairingError != null) {
            GlassCard(
                shape = RoundedCornerShape(18.dp),
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = pairingError,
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

        if (isConnected) Row(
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
                icon = EcoSyncIcons.ArrowUp,
                label = "Send file",
                enabled = isConnected,
                emphasized = true,
                onClick = onSendFile,
                modifier = Modifier.weight(1f),
            )
        }

        // Remote Controls Glass Card (when connected)
        if (isConnected) {
            Text("Mac controls", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 3.dp, top = 6.dp))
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

        if (isConnected) nearby()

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
                        Button(onClick = onReconnect, shape = RoundedCornerShape(14.dp)) { Text("Reconnect") }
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
                            "Battery optimization is enabled. Set Orbit to Unrestricted so reconnects survive sleep."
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
        if (!hasLocalNetPerm || snapshot.phase == ConnectionPhase.PERMISSION_MISSING || (!BuildConfig.LITE && (!hasNotifAccess || !hasAnswerCallPerm || !hasPhoneStatePerm || !hasContactsPerm))) {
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
                    if (!BuildConfig.LITE && !hasNotifAccess) {
                        FilledTonalButton(
                            onClick = onOpenNotifListenerSettings,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Enable Notification Access")
                        }
                    }
                    if (!BuildConfig.LITE && (!hasAnswerCallPerm || !hasPhoneStatePerm || !hasContactsPerm)) {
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
    val connected = snapshot.phase == ConnectionPhase.CONNECTED
    val status = when {
        snapshot.isPaused -> "Paused"
        connected -> "Connected"
        snapshot.phase == ConnectionPhase.PERMISSION_MISSING -> "Access needed"
        snapshot.phase == ConnectionPhase.ERROR -> "Connection failed"
        snapshot.phase == ConnectionPhase.DISCONNECTED && !snapshot.autoReconnectEnabled -> "Offline"
        else -> "Connecting"
    }
    val accent = when {
        connected -> Color(0xFF70EFD6)
        snapshot.isPaused -> Color(0xFFDCE5F6)
        else -> Color(0xFFFFCA83)
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).border(1.dp, Color.White.copy(.12f), RoundedCornerShape(24.dp))) {
        SyncWave(Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(accent, CircleShape))
                Text(status.uppercase(Locale.ROOT), style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.4.sp, color = accent, fontWeight = FontWeight.Bold)
            }
            Text(snapshot.pairedMacName ?: "Mac", color = Color.White,
                style = MaterialTheme.typography.headlineSmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(.86f))
            if (connected) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(EcoSyncIcons.WifiBadge, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Text("Wi-Fi", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    snapshot.macBatteryPercent?.let { battery ->
                        Spacer(Modifier.width(4.dp))
                        Icon(if (snapshot.macIsCharging) EcoSyncIcons.Bolt else EcoSyncIcons.Battery,
                            if (snapshot.macIsCharging) "Charging" else "Battery", tint = Color.White, modifier = Modifier.size(18.dp))
                        Text("$battery%", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
            } else if (snapshot.isPaused) {
                Text("Resume to sync with this Mac.", color = Color.White, style = MaterialTheme.typography.bodySmall)
            } else {
                FilledTonalButton(onClick = onQuickConnect) { Text("Reconnect") }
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
                        text = if (isOutbound) "Delivered to ${macName ?: "Mac"}" else "Saved to Downloads",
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
    val colors = MaterialTheme.colorScheme
    val background = when {
        !enabled -> colors.surfaceContainer
        highlightTint != null -> highlightTint
        emphasized -> colors.primary
        else -> colors.surfaceContainerHigh
    }
    val ink = when {
        !enabled -> colors.onSurface.copy(alpha = .45f)
        emphasized -> colors.onPrimary
        else -> colors.onSurface
    }
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(18.dp),
        color = background, contentColor = ink, modifier = modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, null, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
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
                        "Volume",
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
                            text = if (macMuted) "Unmute" else "Mute",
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
                        "Brightness",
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

@Composable
private fun NearbyMacCard(service: EcoSyncService, snapshot: ServiceStatusSnapshot, pair: (NearbyMac) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val visible by service.nearbyEnabled.collectAsState()
    val phoneName by service.nearbyName.collectAsState()
    val savedId = remember(service, snapshot.phase, snapshot.pairedMacName) { service.savedMacId() }
    var refresh by remember { mutableIntStateOf(0) }
    var macs by remember { mutableStateOf(emptyList<NearbyMac>()) }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(owner, service, refresh) {
        var browser: NearbyMacBrowser? = null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    error = null
                    macs = emptyList()
                    browser = NearbyMacBrowser(service) { list, problem ->
                        macs = list
                        error = problem
                    }.also { it.start() }
                }
                Lifecycle.Event.ON_STOP -> browser?.stop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            browser?.stop()
        }
    }
    GlassCard(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (snapshot.phase == ConnectionPhase.CONNECTED) "Nearby devices" else "Nearby Macs", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { refresh++; service.refreshVisibility() }) { Text("Rescan") }
            }
            if (macs.isEmpty() && snapshot.phase != ConnectionPhase.CONNECTED) {
                Text(error ?: "Looking for Macs running Orbit on this network…", style = MaterialTheme.typography.bodySmall)
            }
            macs.filterNot { it.id.equals(savedId, true) && snapshot.phase == ConnectionPhase.CONNECTED }.forEach { mac ->
                val saved = mac.id.equals(savedId, ignoreCase = true)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(EcoSyncIcons.MacLaptop, contentDescription = null)
                    Text(mac.name, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                    if (saved && snapshot.phase == ConnectionPhase.CONNECTED) {
                        Text("Connected", color = EcoSyncColors.ConnectedGreen, style = MaterialTheme.typography.labelMedium)
                    } else {
                        FilledTonalButton(onClick = { if (saved) service.reconnectNow() else pair(mac) }) {
                            Text(if (saved) "Reconnect" else "Connect")
                        }
                    }
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Visible to nearby Macs", style = MaterialTheme.typography.bodyMedium)
                    Text(if (visible) phoneName ?: "Unavailable · try Rescan" else "Hidden on this network",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = visible, onCheckedChange = service::setNearbyEnabled)
            }
        }
    }
}
