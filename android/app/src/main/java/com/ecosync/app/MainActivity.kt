package com.ecosync.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ecosync.app.data.KeystoreCredentialStore
import com.ecosync.app.network.SpikeClient
import com.ecosync.app.network.SpikeConnectionState
import com.ecosync.app.protocol.PairingQrPayload
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = KeystoreCredentialStore(applicationContext)

        setContent {
            MaterialTheme {
                SpikeScreen(activity = this, store = store)
            }
        }
    }
}

@Composable
private fun SpikeScreen(
    activity: ComponentActivity,
    store: KeystoreCredentialStore,
) {
    var state by remember { mutableStateOf<SpikeConnectionState>(SpikeConnectionState.Idle) }
    var showRationale by remember { mutableStateOf(false) }
    var savedMacName by remember { mutableStateOf(store.loadPairedCredentials()?.macDeviceName) }
    val logs = remember { mutableStateListOf<String>() }

    fun appendLog(msg: String) {
        activity.runOnUiThread {
            logs.add(0, msg)
            if (logs.size > 40) logs.removeAt(logs.lastIndex)
        }
    }

    val client = remember {
        SpikeClient(
            context = activity.applicationContext,
            store = store,
            onStateChange = { next ->
                activity.runOnUiThread {
                    state = next
                    savedMacName = store.loadPairedCredentials()?.macDeviceName
                }
            },
            onEventLog = ::appendLog,
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            appendLog("ACCESS_LOCAL_NETWORK granted")
            state = SpikeConnectionState.Idle
        } else {
            appendLog("ACCESS_LOCAL_NETWORK denied -> PERMISSION_MISSING")
            state = SpikeConnectionState.PermissionMissing
        }
    }

    fun checkOrRequestPermission() {
        if (!client.hasLocalNetworkPermission()) {
            state = SpikeConnectionState.PermissionMissing
            if (Build.VERSION.SDK_INT >= 37) {
                if (activity.shouldShowRequestPermissionRationale(SpikeClient.LOCAL_NETWORK_PERMISSION)) {
                    showRationale = true
                } else {
                    permissionLauncher.launch(SpikeClient.LOCAL_NETWORK_PERMISSION)
                }
            }
        } else if (state is SpikeConnectionState.PermissionMissing) {
            state = SpikeConnectionState.Idle
        }
    }

    // Re-check permission whenever returning from Settings (handles later revocation/re-grant)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (!client.hasLocalNetworkPermission()) {
                    state = SpikeConnectionState.PermissionMissing
                } else if (state is SpikeConnectionState.PermissionMissing) {
                    state = SpikeConnectionState.Idle
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (!client.hasLocalNetworkPermission()) {
            state = SpikeConnectionState.PermissionMissing
            showRationale = true
        }
    }

    if (showRationale) {
        AlertDialog(
            onDismissRequest = { showRationale = false },
            title = { Text("Local Network Access Required") },
            text = {
                Text(
                    "EcoSync connects directly to your Mac over your home Wi-Fi or phone hotspot. " +
                        "Android 17 requires Local Network permission so EcoSync can reach your Mac's local IP address."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showRationale = false
                    if (Build.VERSION.SDK_INT >= 37) {
                        permissionLauncher.launch(SpikeClient.LOCAL_NETWORK_PERMISSION)
                    }
                }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showRationale = false
                    state = SpikeConnectionState.PermissionMissing
                }) {
                    Text("Not Now")
                }
            },
        )
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("EcoSync Android — Phase 1 Spike", style = MaterialTheme.typography.titleLarge)

            StatusCard(state = state, savedMacName = savedMacName)

            if (state is SpikeConnectionState.PermissionMissing) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { showRationale = true }) {
                        Text("Grant Local Network")
                    }
                    OutlinedButton(onClick = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", activity.packageName, null),
                        )
                        activity.startActivity(intent)
                    }) {
                        Text("Open App Settings")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (!client.hasLocalNetworkPermission()) {
                        checkOrRequestPermission()
                        return@Button
                    }
                    val options = GmsBarcodeScannerOptions.Builder()
                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                        .build()
                    val scanner = GmsBarcodeScanning.getClient(activity, options)
                    scanner.startScan()
                        .addOnSuccessListener { barcode ->
                            val raw = barcode.rawValue
                            if (raw.isNullOrBlank()) {
                                state = SpikeConnectionState.Error("Empty QR payload")
                                return@addOnSuccessListener
                            }
                            try {
                                val qr = PairingQrPayload.parse(raw)
                                appendLog("Scanned QR for ${qr.deviceName} (${qr.host}:${qr.port})")
                                client.pairWithQr(qr)
                            } catch (e: Exception) {
                                state = SpikeConnectionState.Error("Invalid QR: ${e.message}")
                            }
                        }
                        .addOnFailureListener { e ->
                            state = SpikeConnectionState.Error("QR scan failed: ${e.message}")
                        }
                }) {
                    Text("Scan Mac QR")
                }

                OutlinedButton(
                    enabled = savedMacName != null,
                    onClick = { client.reconnectSaved() },
                ) {
                    Text("Reconnect")
                }
            }

            if (savedMacName != null) {
                OutlinedButton(onClick = {
                    client.disconnect()
                    store.clearPairedCredentials()
                    savedMacName = null
                    state = SpikeConnectionState.Idle
                    appendLog("Cleared paired credentials")
                }) {
                    Text("Clear Saved Pairing")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text("Event Log", style = MaterialTheme.typography.titleSmall)
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(logs) { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusCard(state: SpikeConnectionState, savedMacName: String?) {
    val (label, detail) = when (state) {
        is SpikeConnectionState.Idle -> "IDLE" to (savedMacName?.let { "Saved Mac: $it" } ?: "Not paired yet")
        is SpikeConnectionState.PermissionMissing -> "PERMISSION_MISSING" to "Local Network permission is required on Android 17"
        is SpikeConnectionState.Connecting -> "CONNECTING" to "Opening TLS WebSocket to ${state.target}"
        is SpikeConnectionState.PinnedTlsOk -> "PINNED-TLS OK" to "Leaf cert SHA-256 matched QR for ${state.target}"
        is SpikeConnectionState.Paired -> {
            val mode = if (state.reconnectedWithSecret) "Reconnected with deviceSecret" else "Initial pair complete"
            "PAIRED" to "${state.macName} ($mode)"
        }
        is SpikeConnectionState.Error -> "ERROR" to state.reason
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when (state) {
                is SpikeConnectionState.Paired -> MaterialTheme.colorScheme.primaryContainer
                is SpikeConnectionState.PermissionMissing,
                is SpikeConnectionState.Error -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
