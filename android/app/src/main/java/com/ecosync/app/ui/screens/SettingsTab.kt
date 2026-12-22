package com.ecosync.app.ui.screens

import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.ecosync.app.BuildConfig
import com.ecosync.app.R
import com.ecosync.app.diagnostics.DiagnosticEvent
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.service.ClipboardTileService
import com.ecosync.app.service.ConnectionPhase
import com.ecosync.app.service.FilterableInstalledApp
import com.ecosync.app.service.NotificationFilterPolicy
import com.ecosync.app.service.NotificationFilterStore
import com.ecosync.app.service.ServiceStatusSnapshot
import com.ecosync.app.ui.components.EcoSyncIcons
import com.ecosync.app.ui.components.GlassCard
import com.ecosync.app.ui.components.segmentedGlassShape
import com.ecosync.app.ui.theme.EcoSyncColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

enum class SettingsSubPage {
    MAIN,
    PERMISSIONS,
    NOTIF_APPS,
    DIAGNOSTICS,
}

@Composable
fun SettingsTabScreen(
    snapshot: ServiceStatusSnapshot,
    filterStore: NotificationFilterStore?,
    hasLocalNetPerm: Boolean,
    hasNotifPerm: Boolean,
    hasNotifAccess: Boolean,
    hasAnswerCallPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasContactsPerm: Boolean,
    isBatteryExempt: Boolean,
    isStandbyRestricted: Boolean,
    onRequestLocalNet: () -> Unit,
    onRequestNotif: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onRequestCallPerms: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onSaveDeviceName: (String) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleAutoSyncClipboard: (Boolean) -> Unit,
    onToggleMirrorNotifications: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onUnpair: () -> Unit,
) {
    val context = LocalContext.current
    val resolvedFilterStore = remember(filterStore) { filterStore ?: NotificationFilterStore(context) }
    var subPage by rememberSaveable { mutableStateOf(SettingsSubPage.MAIN) }

    when (subPage) {
        SettingsSubPage.MAIN -> SettingsMainView(
            snapshot = snapshot,
            filterStore = resolvedFilterStore,
            hasLocalNetPerm = hasLocalNetPerm,
            hasNotifPerm = hasNotifPerm,
            hasNotifAccess = hasNotifAccess,
            hasAnswerCallPerm = hasAnswerCallPerm,
            hasPhoneStatePerm = hasPhoneStatePerm,
            hasContactsPerm = hasContactsPerm,
            isBatteryExempt = isBatteryExempt,
            onOpenPermissions = { subPage = SettingsSubPage.PERMISSIONS },
            onOpenNotifApps = { subPage = SettingsSubPage.NOTIF_APPS },
            onOpenDiagnostics = { subPage = SettingsSubPage.DIAGNOSTICS },
            onOpenNotifListenerSettings = onOpenNotifListenerSettings,
            onSaveDeviceName = onSaveDeviceName,
            onToggleAutoReconnect = onToggleAutoReconnect,
            onToggleAutoSyncClipboard = onToggleAutoSyncClipboard,
            onToggleMirrorNotifications = onToggleMirrorNotifications,
            onReconnect = onReconnect,
            onUnpair = onUnpair,
        )

        SettingsSubPage.PERMISSIONS -> PermissionsHubView(
            hasLocalNetPerm = hasLocalNetPerm,
            hasNotifPerm = hasNotifPerm,
            hasNotifAccess = hasNotifAccess,
            hasAnswerCallPerm = hasAnswerCallPerm,
            hasPhoneStatePerm = hasPhoneStatePerm,
            hasContactsPerm = hasContactsPerm,
            isBatteryExempt = isBatteryExempt,
            isStandbyRestricted = isStandbyRestricted,
            onBack = { subPage = SettingsSubPage.MAIN },
            onRequestLocalNet = onRequestLocalNet,
            onRequestNotif = onRequestNotif,
            onOpenNotifListenerSettings = onOpenNotifListenerSettings,
            onRequestCallPerms = onRequestCallPerms,
            onRequestBatteryExemption = onRequestBatteryExemption,
            onOpenAppSettings = onOpenAppSettings,
        )

        SettingsSubPage.NOTIF_APPS -> NotificationAppsView(
            filterStore = resolvedFilterStore,
            onBack = { subPage = SettingsSubPage.MAIN },
        )

        SettingsSubPage.DIAGNOSTICS -> DiagnosticsView(
            onBack = { subPage = SettingsSubPage.MAIN },
        )
    }
}

@Composable
private fun SettingsMainView(
    snapshot: ServiceStatusSnapshot,
    filterStore: NotificationFilterStore,
    hasLocalNetPerm: Boolean,
    hasNotifPerm: Boolean,
    hasNotifAccess: Boolean,
    hasAnswerCallPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasContactsPerm: Boolean,
    isBatteryExempt: Boolean,
    onOpenPermissions: () -> Unit,
    onOpenNotifApps: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onSaveDeviceName: (String) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleAutoSyncClipboard: (Boolean) -> Unit,
    onToggleMirrorNotifications: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onUnpair: () -> Unit,
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    var eventCount by remember { mutableStateOf(DiagnosticsLog.buffer.snapshot().size) }
    var notifAppSummary by remember { mutableStateOf("Tap to manage app notifications") }
    var deviceNameDraft by remember(snapshot.androidDeviceName) {
        mutableStateOf(snapshot.androidDeviceName.ifEmpty { Build.MODEL ?: "Android Device" })
    }
    val localIp = remember(snapshot.phase) { findLocalSiteIpv4() }
    val allGranted = hasLocalNetPerm && hasNotifPerm && hasNotifAccess && (BuildConfig.LITE || (
        hasPhoneStatePerm && hasAnswerCallPerm && hasContactsPerm)) && isBatteryExempt
    val isPaired = snapshot.pairedMacName != null || snapshot.phase == ConnectionPhase.CONNECTED

    LaunchedEffect(filterStore) {
        val apps = withContext(Dispatchers.IO) {
            val loaded = NotificationFilterStore.loadInstalledApps(context)
            filterStore.syncInstalledApps(loaded.map { it.packageName to it.appName })
            loaded
        }
        val muted = filterStore.mutedSnapshot()
        val mutedCount = apps.count { muted.contains(it.packageName) }
        val allowedCount = (apps.size - mutedCount).coerceAtLeast(0)
        notifAppSummary = "$allowedCount allowed · $mutedCount muted (filtered on phone)"
    }

    DisposableEffect(Unit) {
        val listener: () -> Unit = { eventCount = DiagnosticsLog.buffer.snapshot().size }
        DiagnosticsLog.buffer.addListener(listener)
        onDispose { DiagnosticsLog.buffer.removeListener(listener) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = 6.dp, bottom = 132.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            GlassNavRow(
                icon = if (allGranted) Icons.Rounded.Check else Icons.Rounded.Warning,
                iconTint = if (allGranted) EcoSyncColors.ConnectedGreen else EcoSyncColors.WarningAmber,
                title = "Permissions",
                subtitle = if (allGranted) "All permissions granted" else "Tap to review missing permissions",
                shape = segmentedGlassShape(0, 3),
                onClick = onOpenPermissions,
            )
            GlassNavRow(
                icon = Icons.Rounded.Notifications,
                iconTint = MaterialTheme.colorScheme.primary,
                title = "Notification Apps",
                subtitle = notifAppSummary,
                shape = segmentedGlassShape(1, 3),
                onClick = onOpenNotifApps,
            )
            GlassNavRow(
                icon = EcoSyncIcons.Terminal,
                iconTint = MaterialTheme.colorScheme.primary,
                title = "Diagnostics",
                subtitle = "$eventCount events",
                shape = segmentedGlassShape(2, 3),
                onClick = onOpenDiagnostics,
            )
        }

        // Quick Settings Tiles Row (Clipboard Tile + Notification Access)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassQuickSetupTile(
                icon = EcoSyncIcons.Clipboard,
                title = "Clipboard\nTile",
                actionHint = "Add",
                onClick = { requestAddClipboardTile(context) },
                modifier = Modifier.weight(1f),
            )
            GlassQuickSetupTile(
                icon = Icons.Rounded.Notifications,
                title = "Notification\nAccess",
                actionHint = if (hasNotifAccess) "Granted" else "Enable",
                onClick = onOpenNotifListenerSettings,
                modifier = Modifier.weight(1f),
            )
        }

        // Connection Section ("My Android")
        Text(
            text = "Connection",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 6.dp, top = 4.dp),
        )

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            GlassCard(
                shape = segmentedGlassShape(0, if (isPaired) 2 else 1),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("My Android", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Local IP: ${localIp ?: "Offline"}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = deviceNameDraft,
                            onValueChange = { deviceNameDraft = it },
                            label = { Text("Device Name") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1f),
                        )
                        val trimmed = deviceNameDraft.trim()
                        val dirty = trimmed.isNotEmpty() && trimmed != snapshot.androidDeviceName
                        if (dirty) {
                            FilledTonalButton(
                                onClick = {
                                    onSaveDeviceName(trimmed)
                                    Toast.makeText(context, "Saved device name", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                            ) {
                                Text("Save")
                            }
                        }
                    }
                }
            }

            if (isPaired) {
                GlassCard(
                    shape = segmentedGlassShape(1, 2),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Paired Mac", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(snapshot.pairedMacName ?: "Mac", style = MaterialTheme.typography.titleSmall)
                                snapshot.macEndpoint?.let { ep ->
                                    Text(
                                        ep,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (snapshot.phase == ConnectionPhase.CONNECTED) {
                                Row(
                                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Check, contentDescription = null,
                                        tint = EcoSyncColors.ConnectedGreen, modifier = Modifier.size(17.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Connected", color = EcoSyncColors.ConnectedGreen,
                                        style = MaterialTheme.typography.labelLarge)
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = onReconnect,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Reconnect")
                                }
                            }
                            FilledTonalButton(
                                onClick = onUnpair,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Forget Mac")
                            }
                        }
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 30) {
            val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            var fullAccess by remember { mutableStateOf(android.os.Environment.isExternalStorageManager()) }
            DisposableEffect(owner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        fullAccess = android.os.Environment.isExternalStorageManager()
                    }
                }
                owner.lifecycle.addObserver(observer)
                onDispose { owner.lifecycle.removeObserver(observer) }
            }
            if (!BuildConfig.LITE) GlassNavRow(
                icon = EcoSyncIcons.Wallpaper,
                iconTint = MaterialTheme.colorScheme.primary,
                title = if (fullAccess) "Phone wallpaper" else "Wallpaper colors",
                subtitle = if (fullAccess) "Use the home screen image on your Mac"
                    else "Allow all files access to show your home screen image",
                shape = RoundedCornerShape(22.dp),
                onClick = {
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:${context.packageName}"),
                    )
                    runCatching { context.startActivity(intent) }
                },
            )
        }

        // Settings Toggles Section
        Text(
            text = "Sync & Continuity",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 6.dp, top = 4.dp),
        )

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            GlassToggleItem(
                icon = EcoSyncIcons.RefreshLink,
                title = "Auto-reconnect",
                subtitle = "Find your saved Mac on Wi-Fi or hotspot",
                checked = snapshot.autoReconnectEnabled,
                shape = segmentedGlassShape(0, 3),
                onCheckedChange = onToggleAutoReconnect,
            )
            GlassToggleItem(
                icon = EcoSyncIcons.Clipboard,
                title = "Clipboard Sync",
                subtitle = "Paste text copied on your Mac",
                checked = snapshot.autoSyncClipboard,
                shape = segmentedGlassShape(1, 3),
                onCheckedChange = onToggleAutoSyncClipboard,
            )
            GlassToggleItem(
                icon = Icons.Rounded.Notifications,
                title = if (BuildConfig.LITE) "Mirror Notifications" else "Mirror Notifications & Calls",
                subtitle = when {
                    !hasNotifAccess -> "Allow notification access, then turn on mirroring"
                    BuildConfig.LITE -> "Show phone notifications on your Mac"
                    else -> "Popups, replies & calls on Mac"
                },
                checked = snapshot.mirrorNotifications && hasNotifAccess,
                shape = segmentedGlassShape(2, 3),
                onCheckedChange = onToggleMirrorNotifications,
            )
        }

        // About Card
        GlassCard(
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Orbit v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    shape = CircleShape,
                ) {
                    Text(
                        text = "build ${BuildConfig.GIT_SHA}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Text(
                    "Encrypted local Wi-Fi synchronization between your Android phone and Mac for notifications, calls, clipboard, files, and device controls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun GlassNavRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
) {
    GlassCard(
        shape = shape,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                imageVector = EcoSyncIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun GlassQuickSetupTile(
    icon: ImageVector,
    title: String,
    actionHint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassCard(
        shape = RoundedCornerShape(22.dp),
        tint = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        onClick = onClick,
        modifier = modifier.height(82.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(22.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    actionHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                )
            }
        }
    }
}

@Composable
private fun GlassToggleItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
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
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(21.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun PermissionsHubView(
    hasLocalNetPerm: Boolean,
    hasNotifPerm: Boolean,
    hasNotifAccess: Boolean,
    hasAnswerCallPerm: Boolean,
    hasPhoneStatePerm: Boolean,
    hasContactsPerm: Boolean,
    isBatteryExempt: Boolean,
    isStandbyRestricted: Boolean,
    onBack: () -> Unit,
    onRequestLocalNet: () -> Unit,
    onRequestNotif: () -> Unit,
    onOpenNotifListenerSettings: () -> Unit,
    onRequestCallPerms: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val hasCallReady = hasPhoneStatePerm && hasAnswerCallPerm && hasContactsPerm

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = 6.dp, bottom = 132.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SubPageBackHeader(title = "Permissions", onBack = onBack)

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            PermissionRowCard(
                title = "Local Network Access",
                subtitle = if (hasLocalNetPerm) "Allowed on Wi-Fi" else "Required on Android 17 to reach Mac",
                granted = hasLocalNetPerm,
                actionLabel = "Allow",
                shape = segmentedGlassShape(0, 5),
                onAction = onRequestLocalNet,
                secondaryLabel = if (!hasLocalNetPerm) "Settings" else null,
                onSecondary = onOpenAppSettings,
            )
            PermissionRowCard(
                title = "Notification Access",
                subtitle = if (hasNotifAccess) "Notification Listener enabled" else "Lets Orbit read notifications for your paired Mac",
                granted = hasNotifAccess,
                actionLabel = "Open",
                shape = segmentedGlassShape(1, 5),
                onAction = onOpenNotifListenerSettings,
                secondaryLabel = if (!hasNotifAccess) "App Info" else null,
                onSecondary = onOpenAppSettings,
            )
            PermissionRowCard(
                title = "Background Service",
                subtitle = if (hasNotifPerm) "Foreground notification allowed" else "Keeps link alive in background",
                granted = hasNotifPerm,
                actionLabel = "Enable",
                shape = segmentedGlassShape(2, 5),
                onAction = onRequestNotif,
            )
            if (!BuildConfig.LITE) PermissionRowCard(
                title = "Phone & Call Detection",
                subtitle = when {
                    hasCallReady -> "Call state, Answer/End & contact names enabled"
                    !hasPhoneStatePerm -> "Recommended: lets Orbit read RINGING vs OFFHOOK state"
                    else -> "Allow Answer Phone Calls & Contacts for full controls"
                },
                granted = hasCallReady,
                actionLabel = "Allow",
                shape = segmentedGlassShape(3, 5),
                onAction = onRequestCallPerms,
                secondaryLabel = if (!hasCallReady) "App Info" else null,
                onSecondary = onOpenAppSettings,
            )
            PermissionRowCard(
                title = "Unrestricted Battery",
                subtitle = when {
                    isStandbyRestricted -> "Standby bucket RESTRICTED — change in Battery Settings"
                    isBatteryExempt -> "Protected from sleep throttling"
                    else -> "Set Unrestricted so reconnects survive screen lock"
                },
                granted = isBatteryExempt && !isStandbyRestricted,
                actionLabel = if (!isBatteryExempt) "Allow" else "Settings",
                shape = segmentedGlassShape(4, 5),
                onAction = if (!isBatteryExempt) onRequestBatteryExemption else onOpenAppSettings,
            )
        }
    }
}

@Composable
private fun PermissionRowCard(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    shape: androidx.compose.ui.graphics.Shape,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    GlassCard(shape = shape, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(
                        if (granted) EcoSyncColors.ConnectedGreen.copy(alpha = 0.18f)
                        else EcoSyncColors.WarningAmber.copy(alpha = 0.18f),
                    ),
            ) {
                Icon(
                    imageVector = if (granted) Icons.Rounded.Check else Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = if (granted) EcoSyncColors.ConnectedGreen else EcoSyncColors.WarningAmber,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!granted) {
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
private fun DiagnosticsView(onBack: () -> Unit) {
    var events by remember { mutableStateOf(DiagnosticsLog.buffer.snapshot()) }
    val context = LocalContext.current

    DisposableEffect(Unit) {
        val listener: () -> Unit = { events = DiagnosticsLog.buffer.snapshot() }
        DiagnosticsLog.buffer.addListener(listener)
        onDispose { DiagnosticsLog.buffer.removeListener(listener) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SubPageBackHeader(title = "Diagnostics", onBack = onBack)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${events.size} / ${DiagnosticsLog.buffer.capacity()} · ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = {
                        val header = "Orbit Android ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA})"
                        val logText = header + "\n" + events.joinToString("\n") { it.formatLine() }
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Orbit Diagnostics", logText))
                        Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
                    },
                    enabled = events.isNotEmpty(),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("Copy log")
                }
                TextButton(onClick = { DiagnosticsLog.buffer.clear() }) {
                    Text("Clear")
                }
            }
        }

        GlassCard(
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (events.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No diagnostic events yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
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
                                color = diagCategoryTint(ev.category).copy(alpha = 0.16f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = ev.category,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = diagCategoryTint(ev.category),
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
private fun NotificationAppsView(
    filterStore: NotificationFilterStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<FilterableInstalledApp>>(emptyList()) }
    var mutedSet by remember { mutableStateOf(filterStore.mutedSnapshot()) }
    var query by remember { mutableStateOf("") }
    var iconCache by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            val list = NotificationFilterStore.loadInstalledApps(context)
            filterStore.syncInstalledApps(list.map { it.packageName to it.appName })
            list
        }
        apps = loaded
        mutedSet = filterStore.mutedSnapshot()

        val loadedIcons = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            buildMap {
                for (app in loaded) {
                    val bmp = runCatching {
                        pm.getApplicationIcon(app.packageName).toBitmap(width = 72, height = 72).asImageBitmap()
                    }.getOrNull()
                    if (bmp != null) {
                        put(app.packageName, bmp)
                    }
                }
            }
        }
        iconCache = loadedIcons
    }

    val filtered = remember(apps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    val enabledCount = apps.count { !mutedSet.contains(it.packageName) }
    val mutedCount = apps.size - enabledCount

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SubPageBackHeader(title = "Notification Apps", onBack = onBack)

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search apps…") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$enabledCount on · $mutedCount muted",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = {
                        filterStore.allowAll(apps.map { it.packageName })
                        mutedSet = filterStore.mutedSnapshot()
                    },
                    enabled = mutedCount > 0,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("All On", style = MaterialTheme.typography.labelMedium)
                }
                FilledTonalButton(
                    onClick = {
                        filterStore.resetToPrivacyDefaults(apps.map { it.packageName to it.appName })
                        mutedSet = filterStore.mutedSnapshot()
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Privacy", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        if (filtered.isEmpty()) {
            GlassCard(
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (apps.isEmpty()) "Loading installed apps…" else "No matching apps",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                itemsIndexed(filtered, key = { _, app -> "${app.packageName}:${app.isWorkProfile}" }) { index, app ->
                    val isEnabled = !mutedSet.contains(app.packageName)
                    val isPrivacyDefault = !isEnabled &&
                        NotificationFilterPolicy.isSensitiveDefaultPackage(app.packageName, app.appName)

                    GlassCard(
                        shape = segmentedGlassShape(index, filtered.size),
                        onClick = {
                            filterStore.setMuted(app.packageName, isEnabled)
                            mutedSet = filterStore.mutedSnapshot()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val bmp = iconCache[app.packageName]
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                )
                            } else {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Notifications,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = app.appName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (app.isWorkProfile) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                            shape = RoundedCornerShape(5.dp),
                                        ) {
                                            Text(
                                                "Work",
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                    if (isPrivacyDefault) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            shape = RoundedCornerShape(5.dp),
                                        ) {
                                            Text(
                                                "Privacy",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = app.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Switch(
                                checked = isEnabled,
                                onCheckedChange = { checked ->
                                    filterStore.setMuted(app.packageName, !checked)
                                    mutedSet = filterStore.mutedSnapshot()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubPageBackHeader(title: String, onBack: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GlassCard(
            shape = CircleShape,
            onClick = onBack,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(EcoSyncIcons.ChevronLeft, contentDescription = "Back", modifier = Modifier.size(16.dp))
                Text("Settings", style = MaterialTheme.typography.labelLarge)
            }
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun diagCategoryTint(category: String): Color = when (category) {
    "Ping", "TLS", "Pair" -> EcoSyncColors.ConnectedGreen
    "Backoff", "Perm" -> EcoSyncColors.WarningAmber
    "Call", "Notif", "CallDebug" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.secondary
}

private fun requestAddClipboardTile(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(
            context,
            "Open Quick Settings edit menu on Android <13 to add Send Clipboard",
            Toast.LENGTH_LONG,
        ).show()
        return
    }
    val sbm = context.getSystemService(StatusBarManager::class.java)
    if (sbm == null) {
        Toast.makeText(context, "Quick Settings manager unavailable", Toast.LENGTH_SHORT).show()
        return
    }
    sbm.requestAddTileService(
        ComponentName(context, ClipboardTileService::class.java),
        "Send Clipboard",
        Icon.createWithResource(context, R.drawable.ic_tile_clipboard),
        context.mainExecutor,
    ) { result ->
        val msg = when (result) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Added Send Clipboard tile"
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "Send Clipboard tile already added"
            else -> null
        }
        if (msg != null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

private fun findLocalSiteIpv4(): String? {
    return runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList().asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()
}
