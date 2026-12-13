package com.ecosync.app.service

object TelephonyCallState {
    const val IDLE = 0
    const val RINGING = 1
    const val OFFHOOK = 2

    fun name(state: Int?): String = when (state) {
        IDLE -> "IDLE"
        RINGING -> "RINGING"
        OFFHOOK -> "OFFHOOK"
        else -> "UNAVAILABLE"
    }
}

data class CallTimingInput(
    val hasAnswerIntent: Boolean,
    val hasDeclineIntent: Boolean,
    val hasHangUpIntent: Boolean,
    val callType: Int, // -1 unset, 1 = CALL_TYPE_INCOMING, 2 = CALL_TYPE_ONGOING, 3 = CALL_TYPE_SCREENING
    val showsChronometer: Boolean,
    val notifWhenMs: Long,
    val text: String,
    val subText: String,
    val nowMs: Long,
    val telephonyState: Int? = null,
    val telephonyOffhookAtMs: Long? = null,
    val isSystemDialer: Boolean = true,
    val previousState: String? = null,
    val previousNotifWhenMs: Long? = null,
    val previousConnectedAtMs: Long? = null,
)

data class CallTimingResult(
    val state: String, // "ringing" | "dialing" | "active" | "unknown" | "ended"
    val connectedAtMs: Long?,
    val elapsedMs: Long?,
)

object CallMetadataExtractor {
    private val DIALING_KEYWORDS = listOf("dialing", "dialling", "calling", "connecting", "ringing")
    private const val MAX_REASONABLE_AGE_MS = 86_400_000L
    private const val MAX_FUTURE_SKEW_MS = 5_000L
    private const val RECONNECT_WINDOW_MS = 120_000L

    fun extract(input: CallTimingInput): CallTimingResult {
        // TelephonyCallback state is authoritative when available so OEMs like Samsung One UI
        // without CallStyle extras never misclassify an incoming call as "active".
        when (input.telephonyState) {
            TelephonyCallState.RINGING -> {
                return CallTimingResult(state = "ringing", connectedAtMs = null, elapsedMs = null)
            }
            TelephonyCallState.OFFHOOK -> {
                val offhookAnchor = input.telephonyOffhookAtMs
                    ?: input.previousConnectedAtMs?.takeIf { input.previousState == "active" }
                    ?: input.nowMs
                val elapsedMs = (input.nowMs - offhookAnchor).coerceAtLeast(0L)
                return CallTimingResult(state = "active", connectedAtMs = offhookAnchor, elapsedMs = elapsedMs)
            }
            TelephonyCallState.IDLE -> {
                if (input.isSystemDialer) {
                    return CallTimingResult(state = "ended", connectedAtMs = null, elapsedMs = null)
                }
            }
        }

        val combinedText = "${input.text} ${input.subText}".lowercase()

        val state = when {
            input.hasAnswerIntent || input.callType == 1 -> "ringing"
            DIALING_KEYWORDS.any { combinedText.contains(it) } -> "dialing"
            input.hasHangUpIntent || input.callType == 2 || input.showsChronometer -> "active"
            input.hasDeclineIntent -> "ringing"
            else -> "unknown"
        }

        if (state != "active") {
            return CallTimingResult(state = state, connectedAtMs = null, elapsedMs = null)
        }

        val validWhen = input.notifWhenMs.takeIf { whenMs ->
            whenMs > 0L &&
                whenMs <= input.nowMs + MAX_FUTURE_SKEW_MS &&
                (input.nowMs - whenMs) < MAX_REASONABLE_AGE_MS
        }

        val connectedAt = if (input.previousState != "active") {
            validWhen ?: input.nowMs
        } else {
            val jumpedToAnswer = validWhen != null &&
                input.previousNotifWhenMs != null &&
                validWhen > input.previousNotifWhenMs + 1_000L &&
                (input.nowMs - validWhen) <= 10_000L &&
                (input.previousConnectedAtMs == null || (input.nowMs - input.previousConnectedAtMs) < RECONNECT_WINDOW_MS)

            if (jumpedToAnswer) {
                validWhen!!
            } else {
                input.previousConnectedAtMs ?: validWhen ?: input.nowMs
            }
        }

        val elapsedMs = (input.nowMs - connectedAt).coerceAtLeast(0L)
        return CallTimingResult(state = "active", connectedAtMs = connectedAt, elapsedMs = elapsedMs)
    }
}

enum class CallActionStep {
    TELECOM_MANAGER,
    PENDING_INTENT,
}

object CallActionRouter {
    val SYSTEM_DIALER_PACKAGES = setOf(
        "com.samsung.android.incallui",
        "com.samsung.android.dialer",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.server.telecom",
        "com.android.incallui",
    )

    fun isSystemDialerPackage(packageName: String?): Boolean {
        val pkg = packageName ?: return false
        return pkg in SYSTEM_DIALER_PACKAGES ||
            pkg.contains("incallui", ignoreCase = true) ||
            pkg.endsWith(".dialer", ignoreCase = true)
    }

    /**
     * Orders call control strategies. Activity-launching PendingIntents (such as Samsung One UI's
     * CallStyle hangUpIntent wrapping InCallActivity) are excluded so they cannot mask a needed
     * TelecomManager.endCall() / acceptRingingCall() call or report a false-positive success.
     */
    fun planSteps(
        packageName: String?,
        hasPendingIntent: Boolean,
        isActivityPendingIntent: Boolean,
        hasAnswerPhoneCallsPermission: Boolean,
    ): List<CallActionStep> {
        val steps = mutableListOf<CallActionStep>()
        val preferTelecom = isSystemDialerPackage(packageName) || !hasPendingIntent || isActivityPendingIntent
        if (preferTelecom) {
            if (hasAnswerPhoneCallsPermission) {
                steps.add(CallActionStep.TELECOM_MANAGER)
            }
            if (hasPendingIntent && !isActivityPendingIntent) {
                steps.add(CallActionStep.PENDING_INTENT)
            }
        } else {
            if (hasPendingIntent) {
                steps.add(CallActionStep.PENDING_INTENT)
            }
            if (hasAnswerPhoneCallsPermission) {
                steps.add(CallActionStep.TELECOM_MANAGER)
            }
        }
        return steps
    }
}
