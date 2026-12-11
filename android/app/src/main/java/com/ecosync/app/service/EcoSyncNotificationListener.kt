package com.ecosync.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.protocol.EcoSyncProtocol
import com.ecosync.app.protocol.NotifPostPayload
import com.ecosync.app.protocol.NotificationSanitizer
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

object NotificationBridgeBus {
    @Volatile
    var serviceRef: WeakReference<EcoSyncService>? = null
    @Volatile
    var listenerRef: WeakReference<EcoSyncNotificationListener>? = null
}

class EcoSyncNotificationListener : NotificationListenerService() {

    private data class CachedEntry(
        val sbnKey: String,
        val replyAction: Notification.Action?,
        val answerAction: PendingIntent?,
        val declineAction: PendingIntent?,
        val isCall: Boolean,
    )

    private val cache = ConcurrentHashMap<String, CachedEntry>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationBridgeBus.listenerRef = WeakReference(this)
        DiagnosticsLog.record("Notif", "NotificationListener connected")
    }

    override fun onListenerDisconnected() {
        cache.clear()
        NotificationBridgeBus.listenerRef = null
        DiagnosticsLog.record("Notif", "NotificationListener disconnected")
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val service = NotificationBridgeBus.serviceRef?.get() ?: return
        if (!service.isNotificationMirroringEnabled()) return

        val notif = sbn.notification ?: return
        val extras = notif.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()

        val isCall = notif.category == Notification.CATEGORY_CALL
        val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val isGroupSummary = (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0

        if (!NotificationSanitizer.shouldMirror(
                packageName = sbn.packageName,
                isOngoing = isOngoing,
                isGroupSummary = isGroupSummary,
                isCall = isCall,
                title = title,
                text = text,
            )
        ) {
            return
        }

        val notifId = NotificationSanitizer.hashKey(sbn.key)
        val replyAction = findReplyAction(notif)
        val (answerIntent, declineIntent) = if (isCall) findCallActions(notif) else (null to null)

        if (cache.size > 200) {
            cache.clear()
        }
        cache[notifId] = CachedEntry(
            sbnKey = sbn.key,
            replyAction = replyAction,
            answerAction = answerIntent,
            declineAction = declineIntent,
            isCall = isCall,
        )

        val appName = resolveAppName(sbn.packageName)
        val payload = NotifPostPayload(
            notifId = notifId,
            packageName = sbn.packageName,
            appName = appName,
            title = NotificationSanitizer.truncate(title, EcoSyncProtocol.MAX_NOTIF_TITLE_CHARS),
            text = NotificationSanitizer.truncate(text, EcoSyncProtocol.MAX_NOTIF_TEXT_CHARS),
            timestampMs = sbn.postTime,
            canReply = replyAction != null && !isCall,
            replyLabel = replyAction?.title?.toString(),
            isCall = isCall,
        )
        service.sendMirroredNotification(payload)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val notifId = NotificationSanitizer.hashKey(sbn.key)
        val existed = cache.remove(notifId) != null
        if (existed) {
            NotificationBridgeBus.serviceRef?.get()?.sendMirroredDismiss(notifId)
        }
    }

    fun dismissFromMac(notifId: String) {
        val entry = cache.remove(notifId) ?: return
        try {
            cancelNotification(entry.sbnKey)
        } catch (e: Exception) {
            DiagnosticsLog.record("Notif", "Cancel failed: ${e.message}")
        }
    }

    fun replyFromMac(notifId: String, replyText: String): Pair<Boolean, String?> {
        val entry = cache[notifId] ?: return false to "Notification no longer active"
        val action = entry.replyAction ?: return false to "No reply action available"
        val remoteInputs = action.remoteInputs ?: return false to "Missing RemoteInput"
        val intent = Intent()
        val bundle = Bundle()
        for (ri in remoteInputs) {
            bundle.putCharSequence(ri.resultKey, replyText)
        }
        RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
        return try {
            action.actionIntent.send(this, 0, intent)
            true to null
        } catch (e: Exception) {
            false to (e.message ?: "Reply failed")
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun handleCallAction(notifId: String, action: String): Boolean {
        val entry = cache[notifId]
        val targetIntent = when (action) {
            "answer" -> entry?.answerAction
            "decline" -> entry?.declineAction
            else -> null
        }
        if (targetIntent != null) {
            return try {
                targetIntent.send()
                DiagnosticsLog.record("Call", "Triggered notification $action action")
                true
            } catch (e: Exception) {
                DiagnosticsLog.record("Call", "Action send failed: ${e.message}")
                false
            }
        }

        // Fallback via TelecomManager if ANSWER_PHONE_CALLS runtime permission is granted
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            val telecom = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return false
            return try {
                if (action == "answer") {
                    telecom.acceptRingingCall()
                    DiagnosticsLog.record("Call", "Answered call via TelecomManager")
                    true
                } else if (action == "decline") {
                    val ended = telecom.endCall()
                    DiagnosticsLog.record("Call", "Ended call via TelecomManager=$ended")
                    ended
                } else {
                    false
                }
            } catch (e: Exception) {
                DiagnosticsLog.record("Call", "TelecomManager $action failed: ${e.message}")
                false
            }
        }
        DiagnosticsLog.record("Call", "No call action available for $action")
        return false
    }

    private fun findReplyAction(notif: Notification): Notification.Action? {
        val actions = notif.actions ?: return null
        return actions.firstOrNull { action ->
            val inputs = action.remoteInputs
            inputs != null && inputs.isNotEmpty() && action.actionIntent != null
        }
    }

    private fun findCallActions(notif: Notification): Pair<PendingIntent?, PendingIntent?> {
        val actions = notif.actions ?: return null to null
        var answer: PendingIntent? = null
        var decline: PendingIntent? = null
        for (a in actions) {
            val label = a.title?.toString()?.lowercase().orEmpty()
            if (a.actionIntent == null) continue
            if (label.contains("answer") || label.contains("accept") || label.contains("pick up")) {
                answer = a.actionIntent
            } else if (label.contains("decline") || label.contains("reject") || label.contains("hang up") || label.contains("dismiss") || label.contains("end")) {
                decline = a.actionIntent
            }
        }
        if (answer == null && decline == null && actions.size >= 2) {
            decline = actions[0].actionIntent
            answer = actions[1].actionIntent
        }
        return answer to decline
    }

    private fun resolveAppName(packageName: String): String {
        return try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            packageName
        }
    }
}
