package com.ecosync.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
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
        val hangUpAction: PendingIntent?,
        val isCall: Boolean,
        val connectedAtMs: Long?,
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
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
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
                title = rawTitle,
                text = text,
            )
        ) {
            return
        }

        val notifId = NotificationSanitizer.hashKey(sbn.key)
        val replyAction = findReplyAction(notif)

        val callDetails = if (isCall) extractCallDetails(notif, extras, cache[notifId]?.connectedAtMs) else null
        val displayTitle = if (isCall) resolveCallerDisplayName(extras, rawTitle) else rawTitle

        if (cache.size > 200) {
            cache.clear()
        }
        cache[notifId] = CachedEntry(
            sbnKey = sbn.key,
            replyAction = replyAction,
            answerAction = callDetails?.answerIntent,
            declineAction = callDetails?.declineIntent,
            hangUpAction = callDetails?.hangUpIntent,
            isCall = isCall,
            connectedAtMs = callDetails?.connectedAtMs,
        )

        val appName = resolveAppName(sbn.packageName)
        val payload = NotifPostPayload(
            notifId = notifId,
            packageName = sbn.packageName,
            appName = appName,
            title = NotificationSanitizer.truncate(displayTitle, EcoSyncProtocol.MAX_NOTIF_TITLE_CHARS),
            text = NotificationSanitizer.truncate(text, EcoSyncProtocol.MAX_NOTIF_TEXT_CHARS),
            timestampMs = sbn.postTime,
            canReply = replyAction != null && !isCall,
            replyLabel = replyAction?.title?.toString(),
            isCall = isCall,
            callState = callDetails?.state,
            callConnectedAtMs = callDetails?.connectedAtMs,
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
            "decline", "end" -> entry?.hangUpAction ?: entry?.declineAction
            else -> null
        }

        if (targetIntent != null) {
            try {
                sendPendingIntentAllowingBackground(targetIntent)
                DiagnosticsLog.record("Call", "Sent CallStyle/action intent for $action")
                return true
            } catch (e: Exception) {
                DiagnosticsLog.record("Call", "PendingIntent $action failed (${e.message}); trying TelecomManager")
            }
        } else {
            DiagnosticsLog.record("Call", "No PendingIntent for $action; trying TelecomManager")
        }

        // Fallback via TelecomManager when ANSWER_PHONE_CALLS runtime permission is granted
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            val telecom = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return false
            return try {
                if (action == "answer") {
                    telecom.acceptRingingCall()
                    DiagnosticsLog.record("Call", "Answered call via TelecomManager")
                    true
                } else if (action == "decline" || action == "end") {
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
        DiagnosticsLog.record("Call", "ANSWER_PHONE_CALLS permission missing for TelecomManager fallback")
        return false
    }

    private fun sendPendingIntentAllowingBackground(pendingIntent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val opts = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)
                .toBundle()
            pendingIntent.send(this, 0, null, null, null, null, opts)
        } else {
            pendingIntent.send()
        }
    }

    private data class CallDetails(
        val state: String,
        val connectedAtMs: Long?,
        val answerIntent: PendingIntent?,
        val declineIntent: PendingIntent?,
        val hangUpIntent: PendingIntent?,
    )

    private fun extractCallDetails(
        notif: Notification,
        extras: Bundle,
        previousConnectedAtMs: Long?,
    ): CallDetails {
        // Check Android 12+ Notification.CallStyle extras first
        var answer = getParcelableCompat(extras, Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)
        var decline = getParcelableCompat(extras, Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
        var hangUp = getParcelableCompat(extras, Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)

        // Fallback to Notification.Action buttons if CallStyle extras are absent
        if (answer == null && decline == null && hangUp == null) {
            val (a, d) = findLegacyCallActions(notif)
            answer = a
            decline = d
        }

        val showsChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val isActive = hangUp != null || (showsChronometer && answer == null)

        val connectedAtMs = if (isActive) {
            previousConnectedAtMs ?: if (showsChronometer && notif.`when` > 0L) notif.`when` else System.currentTimeMillis()
        } else {
            null
        }

        return CallDetails(
            state = if (isActive) "active" else "ringing",
            connectedAtMs = connectedAtMs,
            answerIntent = answer,
            declineIntent = decline,
            hangUpIntent = hangUp,
        )
    }

    private fun resolveCallerDisplayName(extras: Bundle, rawTitle: String): String {
        val person = getParcelableCompat(extras, Notification.EXTRA_CALL_PERSON, Person::class.java)
        val personName = person?.name?.toString()?.trim().orEmpty()
        if (personName.isNotEmpty() && !looksLikePhoneNumber(personName)) {
            return personName
        }

        val candidate = personName.ifEmpty { rawTitle.trim() }
        if (candidate.isNotEmpty() && looksLikePhoneNumber(candidate)) {
            lookupContactName(candidate)?.let { return it }
        }
        return candidate
    }

    private fun looksLikePhoneNumber(value: String): Boolean {
        val digits = value.count { it.isDigit() }
        return digits >= 6 && value.all { it.isDigit() || it in "+-() ." }
    }

    private fun lookupContactName(phoneNumber: String): String? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phoneNumber))
        return try {
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findReplyAction(notif: Notification): Notification.Action? {
        val actions = notif.actions ?: return null
        return actions.firstOrNull { action ->
            val inputs = action.remoteInputs
            inputs != null && inputs.isNotEmpty() && action.actionIntent != null
        }
    }

    private fun findLegacyCallActions(notif: Notification): Pair<PendingIntent?, PendingIntent?> {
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
        return answer to decline
    }

    @Suppress("DEPRECATION")
    private fun <T> getParcelableCompat(bundle: Bundle, key: String, clazz: Class<T>): T? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            bundle.getParcelable(key, clazz)
        } else {
            @Suppress("UNCHECKED_CAST")
            bundle.getParcelable(key) as? T
        }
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
