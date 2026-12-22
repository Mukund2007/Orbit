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
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.ecosync.app.BuildConfig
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
    @Volatile
    var currentTelephonyState: Int? = null
        private set
    @Volatile
    var offhookTransitionAtMs: Long? = null
        private set

    fun updateTelephonyState(state: Int?, nowMs: Long = System.currentTimeMillis()) {
        val prev = currentTelephonyState
        currentTelephonyState = state
        when (state) {
            TelephonyCallState.OFFHOOK -> {
                if (prev != TelephonyCallState.OFFHOOK || offhookTransitionAtMs == null) {
                    offhookTransitionAtMs = nowMs
                }
            }
            else -> {
                offhookTransitionAtMs = null
            }
        }
    }
}

class EcoSyncNotificationListener : NotificationListenerService() {

    private data class CachedEntry(
        val sbnKey: String,
        val packageName: String,
        val appName: String,
        val title: String,
        val text: String,
        val postTimeMs: Long,
        val replyAction: Notification.Action?,
        val answerAction: PendingIntent?,
        val declineAction: PendingIntent?,
        val hangUpAction: PendingIntent?,
        val isCall: Boolean,
        val callState: String?,
        val notifWhenMs: Long?,
        val connectedAtMs: Long?,
    )

    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private val systemRedactedPlaceholder: String? by lazy {
        try {
            val resId = Resources.getSystem().getIdentifier("redacted_notification_message", "string", "android")
            if (resId != 0) {
                Resources.getSystem().getString(resId)
            } else {
                DiagnosticsLog.record("Notif", "redacted_notification_message resource not found (resId=0)")
                null
            }
        } catch (e: Exception) {
            DiagnosticsLog.record("Notif", "redacted_notification_message lookup failed: ${e.message}")
            null
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        DiagnosticsLog.init(applicationContext)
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
        onNotificationPosted(sbn, null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        if (sbn == null) return
        val service = NotificationBridgeBus.serviceRef?.get() ?: return
        if (!service.isNotificationMirroringEnabled()) return

        val notif = sbn.notification ?: return
        val extras = notif.extras ?: Bundle.EMPTY
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()

        val isCall = notif.category == Notification.CATEGORY_CALL || isCallStyleNotification(extras)
        if (com.ecosync.app.BuildConfig.LITE && isCall) return
        val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val isGroupSummary = (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val rankingVisibility = rankingMap?.let { map ->
            Ranking().takeIf { map.getRanking(sbn.key, it) }?.lockscreenVisibilityOverride
        }
        val isSecret = notif.visibility == Notification.VISIBILITY_SECRET ||
            rankingVisibility == Notification.VISIBILITY_SECRET

        if (!NotificationSanitizer.shouldMirror(
                packageName = sbn.packageName,
                isOngoing = isOngoing,
                isGroupSummary = isGroupSummary,
                isCall = isCall,
                title = rawTitle,
                text = text,
                isSecret = isSecret,
                redactedPlaceholder = systemRedactedPlaceholder,
                isPackageBlocked = service.isNotificationPackageMuted(sbn.packageName, isCall),
            )
        ) {
            return
        }

        val notifId = NotificationSanitizer.hashKey(sbn.key)
        val replyAction = findReplyAction(notif)
        val appName = resolveAppName(sbn.packageName)

        val prevEntry = cache[notifId]
        val hasPhoneStatePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED
        if (isCall && !hasPhoneStatePerm) {
            DiagnosticsLog.record("Call", "READ_PHONE_STATE missing during call; falling back to notification metadata")
        }
        val telephonyState = if (hasPhoneStatePerm) NotificationBridgeBus.currentTelephonyState else null
        val telephonyOffhookAtMs = if (hasPhoneStatePerm) NotificationBridgeBus.offhookTransitionAtMs else null

        val callDetails = if (isCall) {
            extractCallDetails(
                packageName = sbn.packageName,
                notif = notif,
                extras = extras,
                previousEntry = prevEntry,
                telephonyState = telephonyState,
                telephonyOffhookAtMs = telephonyOffhookAtMs,
                hasPhoneStatePerm = hasPhoneStatePerm,
            )
        } else {
            null
        }
        val displayTitle = if (isCall) resolveCallerDisplayName(extras, rawTitle) else rawTitle

        if (isCall && callDetails?.state == "ended") {
            if (prevEntry != null) {
                cache.remove(notifId)
                service.sendMirroredDismiss(notifId)
            }
            return
        }

        if (cache.size > 200) {
            cache.clear()
        }
        cache[notifId] = CachedEntry(
            sbnKey = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            title = displayTitle,
            text = text,
            postTimeMs = sbn.postTime,
            replyAction = replyAction,
            answerAction = callDetails?.answerIntent,
            declineAction = callDetails?.declineIntent,
            hangUpAction = callDetails?.hangUpIntent,
            isCall = isCall,
            callState = callDetails?.state,
            notifWhenMs = notif.`when`.takeIf { it > 0L },
            connectedAtMs = callDetails?.connectedAtMs,
        )

        val scrubbedTitle = NotificationSanitizer.scrubTitle(displayTitle, isCall = isCall)
        val payload = NotifPostPayload(
            notifId = notifId,
            packageName = sbn.packageName,
            appName = appName,
            title = NotificationSanitizer.truncate(scrubbedTitle, EcoSyncProtocol.MAX_NOTIF_TITLE_CHARS),
            text = NotificationSanitizer.truncate(text, EcoSyncProtocol.MAX_NOTIF_TEXT_CHARS),
            timestampMs = sbn.postTime,
            canReply = replyAction != null && !isCall,
            replyLabel = replyAction?.title?.toString(),
            isCall = isCall,
            callState = callDetails?.state,
            callConnectedAtMs = callDetails?.connectedAtMs,
            callElapsedMs = callDetails?.elapsedMs,
        )
        if (isCall) {
            DiagnosticsLog.record(
                "Call",
                "Mirrored call state=${callDetails?.state} hasTitle=${displayTitle.isNotBlank()} elapsedMs=${callDetails?.elapsedMs ?: -1}",
            )
        }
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

    fun onTelephonyCallStateChanged(state: Int, nowMs: Long) {
        val service = NotificationBridgeBus.serviceRef?.get() ?: return
        if (state == TelephonyCallState.IDLE) {
            onCellularCallIdle()
            return
        }
        val activeDialerEntries = cache.entries
            .filter { it.value.isCall && CallActionRouter.isSystemDialerPackage(it.value.packageName) }
            .toList()
        for ((notifId, entry) in activeDialerEntries) {
            val nextState = when (state) {
                TelephonyCallState.RINGING -> "ringing"
                TelephonyCallState.OFFHOOK -> "active"
                else -> continue
            }
            val connectedAtMs = if (nextState == "active") {
                NotificationBridgeBus.offhookTransitionAtMs ?: nowMs
            } else {
                null
            }
            val elapsedMs = connectedAtMs?.let { (nowMs - it).coerceAtLeast(0L) }
            if (entry.callState == nextState && entry.connectedAtMs == connectedAtMs) continue

            cache[notifId] = entry.copy(callState = nextState, connectedAtMs = connectedAtMs)
            val payload = NotifPostPayload(
                notifId = notifId,
                packageName = entry.packageName,
                appName = entry.appName,
                title = NotificationSanitizer.truncate(entry.title, EcoSyncProtocol.MAX_NOTIF_TITLE_CHARS),
                text = NotificationSanitizer.truncate(entry.text, EcoSyncProtocol.MAX_NOTIF_TEXT_CHARS),
                timestampMs = entry.postTimeMs,
                canReply = false,
                replyLabel = null,
                isCall = true,
                callState = nextState,
                callConnectedAtMs = connectedAtMs,
                callElapsedMs = elapsedMs,
            )
            DiagnosticsLog.record("Call", "Telephony state update state=$nextState elapsedMs=${elapsedMs ?: -1}")
            service.sendMirroredNotification(payload)
        }
    }

    fun onCellularCallIdle() {
        val service = NotificationBridgeBus.serviceRef?.get() ?: return
        val staleIds = cache.entries
            .filter { it.value.isCall && CallActionRouter.isSystemDialerPackage(it.value.packageName) }
            .map { it.key }
        for (notifId in staleIds) {
            if (cache.remove(notifId) != null) {
                Log.d("EcoSync/Call", "Cellular call idle; dismissing stale call notifId=${notifId.take(8)}")
                DiagnosticsLog.record("Call", "Phone state idle; syncing call end to Mac")
                service.sendMirroredDismiss(notifId)
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun handleCallAction(notifId: String, action: String): Pair<Boolean, String?> {
        val entry = cache[notifId]
        val targetIntent = when (action) {
            "answer" -> entry?.answerAction
            "decline", "end" -> entry?.hangUpAction ?: entry?.declineAction
            else -> null
        }

        val isActivityIntent = targetIntent != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            targetIntent.isActivity
        val hasAnswerPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ANSWER_PHONE_CALLS,
        ) == PackageManager.PERMISSION_GRANTED
        val hasPhoneStatePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED

        val steps = CallActionRouter.planSteps(
            packageName = entry?.packageName,
            hasPendingIntent = targetIntent != null,
            isActivityPendingIntent = isActivityIntent,
            hasAnswerPhoneCallsPermission = hasAnswerPerm,
        )
        Log.d(
            "EcoSync/Call",
            "handleCallAction action=$action pkg=${entry?.packageName} hasIntent=${targetIntent != null} isActivity=$isActivityIntent answerPerm=$hasAnswerPerm steps=$steps",
        )

        if (steps.isEmpty()) {
            val msg = if (!hasAnswerPerm) {
                "Grant 'Answer phone calls' permission in Orbit on your phone"
            } else {
                "No controllable call action available for $action"
            }
            DiagnosticsLog.record("Call", msg)
            return false to msg
        }

        var lastError: String? = null
        for (step in steps) {
            when (step) {
                CallActionStep.TELECOM_MANAGER -> {
                    val telecom = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                    if (telecom == null) {
                        lastError = "Telecom service unavailable"
                        continue
                    }
                    try {
                        if (action == "answer") {
                            if (hasPhoneStatePerm) {
                                val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                                if (tm?.callState == TelephonyManager.CALL_STATE_IDLE) {
                                    lastError = "No ringing call on phone"
                                    DiagnosticsLog.record("Call", lastError!!)
                                    continue
                                }
                            }
                            telecom.acceptRingingCall()
                            Log.d("EcoSync/Call", "Answered call via TelecomManager")
                            DiagnosticsLog.record("Call", "Answered call via TelecomManager")
                            return true to null
                        } else if (action == "decline" || action == "end") {
                            val ended = telecom.endCall()
                            Log.d("EcoSync/Call", "TelecomManager.endCall()=$ended")
                            DiagnosticsLog.record("Call", "Ended call via TelecomManager=$ended")
                            if (ended) {
                                return true to null
                            }
                            lastError = "Phone rejected disconnect (TelecomManager.endCall=false)"
                        }
                    } catch (e: Exception) {
                        lastError = "TelecomManager $action failed: ${e.message}"
                        Log.w("EcoSync/Call", lastError!!, e)
                        DiagnosticsLog.record("Call", lastError!!)
                    }
                }

                CallActionStep.PENDING_INTENT -> {
                    val intent = targetIntent ?: continue
                    try {
                        sendPendingIntentAllowingBackground(intent)
                        Log.d("EcoSync/Call", "Sent non-activity PendingIntent for $action")
                        DiagnosticsLog.record("Call", "Sent call action intent for $action")
                        return true to null
                    } catch (e: Exception) {
                        lastError = "PendingIntent $action failed: ${e.message}"
                        Log.w("EcoSync/Call", lastError!!, e)
                        DiagnosticsLog.record("Call", lastError!!)
                    }
                }
            }
        }
        return false to (lastError ?: "Could not $action call on phone")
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
        val elapsedMs: Long?,
        val answerIntent: PendingIntent?,
        val declineIntent: PendingIntent?,
        val hangUpIntent: PendingIntent?,
    )

    private fun isCallStyleNotification(extras: Bundle): Boolean {
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        if (template.contains("CallStyle")) return true
        return extras.containsKey(Notification.EXTRA_ANSWER_INTENT) ||
            extras.containsKey(Notification.EXTRA_HANG_UP_INTENT) ||
            extras.containsKey(Notification.EXTRA_DECLINE_INTENT)
    }

    private fun extractCallDetails(
        packageName: String,
        notif: Notification,
        extras: Bundle,
        previousEntry: CachedEntry?,
        telephonyState: Int?,
        telephonyOffhookAtMs: Long?,
        hasPhoneStatePerm: Boolean,
    ): CallDetails {
        // Check Android 12+ Notification.CallStyle extras first
        val answerExtra = getParcelableCompat(extras, Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)
        val declineExtra = getParcelableCompat(extras, Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
        val hangUp = getParcelableCompat(extras, Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)

        var answer = answerExtra
        var decline = declineExtra
        var legacyMatched = false

        // Fallback to Notification.Action buttons if CallStyle extras are absent
        if (answer == null && decline == null && hangUp == null) {
            val (a, d) = findLegacyCallActions(notif)
            answer = a
            decline = d
            legacyMatched = (a != null || d != null)
        }

        val callType = extras.getInt(Notification.EXTRA_CALL_TYPE, -1)
        val showsChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val nowMs = System.currentTimeMillis()

        val timing = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = answer != null,
                hasDeclineIntent = decline != null,
                hasHangUpIntent = hangUp != null,
                callType = callType,
                showsChronometer = showsChronometer,
                notifWhenMs = notif.`when`,
                text = text,
                subText = subText,
                nowMs = nowMs,
                telephonyState = telephonyState,
                telephonyOffhookAtMs = telephonyOffhookAtMs,
                isSystemDialer = CallActionRouter.isSystemDialerPackage(packageName),
                previousState = previousEntry?.callState,
                previousNotifWhenMs = previousEntry?.notifWhenMs,
                previousConnectedAtMs = previousEntry?.connectedAtMs,
            ),
        )

        if (BuildConfig.DEBUG) {
            val actionTitles = notif.actions?.mapNotNull { it.title?.toString()?.trim()?.takeIf { t -> t.isNotEmpty() } }
                ?.joinToString(",")
                ?.ifEmpty { "none" }
                ?: "none"
            val telLabel = if (!hasPhoneStatePerm) "NO_PERMISSION" else TelephonyCallState.name(telephonyState)
            DiagnosticsLog.record(
                "CallDebug",
                "pkg=$packageName cat=${notif.category ?: "null"} tpl=${extras.getString(Notification.EXTRA_TEMPLATE) ?: "null"} " +
                    "extras(ans=${answerExtra != null},dec=${declineExtra != null},hang=${hangUp != null}) " +
                    "callType=$callType chrono=$showsChronometer actions=[$actionTitles] " +
                    "legacyMatched=$legacyMatched telephony=$telLabel chosen=${timing.state}",
            )
        }

        return CallDetails(
            state = timing.state,
            connectedAtMs = timing.connectedAtMs,
            elapsedMs = timing.elapsedMs,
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
