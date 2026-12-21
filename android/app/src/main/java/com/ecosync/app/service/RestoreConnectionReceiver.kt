package com.ecosync.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.ecosync.app.data.KeystoreCredentialStore
import com.ecosync.app.diagnostics.DiagnosticsLog

class RestoreConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences("ecosync_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_reconnect", true) || prefs.getBoolean("paused", false)) return
        if (Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(EcoSyncService.LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED) return
        if (KeystoreCredentialStore(context).loadPairedCredentials() == null) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, EcoSyncService::class.java))
        } catch (e: RuntimeException) {
            DiagnosticsLog.record("Service", "Background restore unavailable: ${e.javaClass.simpleName}")
        }
    }
}
