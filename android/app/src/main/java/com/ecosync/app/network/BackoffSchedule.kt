package com.ecosync.app.network

import kotlin.math.min

object BackoffSchedule {
    private val stepsMs = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
    private val fastNetworkNotReadyStepsMs = longArrayOf(500L, 1_000L, 1_000L, 2_000L, 2_000L)
    const val FAST_NETWORK_NOT_READY_WINDOW_MS = 20_000L
    const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
    const val SAME_NETWORK_CONNECT_TIMEOUT_MS = 4_000L
    const val SAME_NETWORK_FAST_CAP_MS = 10_000L
    const val SAME_NETWORK_FAST_WINDOW_MS = 300_000L

    fun isTimeoutOrUnreachable(failureClass: String?): Boolean =
        failureClass == "timeout" || failureClass == "network_not_ready"

    fun connectTimeoutMsForFailure(
        lastFailureClass: String?,
        sameWifiNetwork: Boolean,
        continuousFailureMs: Long,
    ): Long {
        if (sameWifiNetwork &&
            isTimeoutOrUnreachable(lastFailureClass) &&
            continuousFailureMs in 0L until SAME_NETWORK_FAST_WINDOW_MS
        ) {
            return SAME_NETWORK_CONNECT_TIMEOUT_MS
        }
        return DEFAULT_CONNECT_TIMEOUT_MS
    }

    fun delayMsForAttempt(attempt: Int): Long {
        if (attempt <= 0) return stepsMs[0]
        val index = min(attempt - 1, stepsMs.lastIndex)
        return stepsMs[index]
    }

    fun delayMsForFailure(
        attempt: Int,
        failureClass: String,
        msSinceNetworkAvailable: Long,
        sameWifiNetwork: Boolean = false,
        continuousFailureMs: Long = Long.MAX_VALUE,
    ): Long {
        if (failureClass == "network_not_ready" && msSinceNetworkAvailable in 0L until FAST_NETWORK_NOT_READY_WINDOW_MS) {
            if (attempt <= 0) return fastNetworkNotReadyStepsMs[0]
            val index = min(attempt - 1, fastNetworkNotReadyStepsMs.lastIndex)
            return fastNetworkNotReadyStepsMs[index]
        }
        val baseDelay = delayMsForAttempt(attempt)
        if (sameWifiNetwork &&
            isTimeoutOrUnreachable(failureClass) &&
            continuousFailureMs in 0L until SAME_NETWORK_FAST_WINDOW_MS
        ) {
            return min(baseDelay, SAME_NETWORK_FAST_CAP_MS)
        }
        return baseDelay
    }
}

class ReconnectRetryState {
    @Volatile
    var currentNetworkHandle: Long? = null
        private set

    @Volatile
    var networkAvailableAtMs: Long = 0L
        private set

    @Volatile
    var continuousFailureStartMs: Long = 0L
        private set

    @Volatile
    var backoffAttempt: Int = 0
        private set

    @Volatile
    var lastFailureClass: String? = null
        private set

    @Synchronized
    fun onNetworkAvailable(networkHandle: Long, nowMs: Long): Boolean {
        val changed = currentNetworkHandle != networkHandle
        currentNetworkHandle = networkHandle
        if (changed) {
            backoffAttempt = 0
            continuousFailureStartMs = 0L
            lastFailureClass = null
            networkAvailableAtMs = nowMs
        }
        return changed
    }

    @Synchronized
    fun onNetworkLost(networkHandle: Long) {
        if (currentNetworkHandle == networkHandle) {
            currentNetworkHandle = null
            backoffAttempt = 0
            continuousFailureStartMs = 0L
            lastFailureClass = null
            networkAvailableAtMs = 0L
        }
    }

    @Synchronized
    fun onConnectSuccess() {
        backoffAttempt = 0
        continuousFailureStartMs = 0L
        lastFailureClass = null
    }

    @Synchronized
    fun nextConnectTimeoutMs(nowMs: Long, isInitialQrPair: Boolean): Long {
        if (isInitialQrPair || currentNetworkHandle == null || continuousFailureStartMs == 0L) {
            return BackoffSchedule.DEFAULT_CONNECT_TIMEOUT_MS
        }
        val failureDurationMs = (nowMs - continuousFailureStartMs).coerceAtLeast(0L)
        return BackoffSchedule.connectTimeoutMsForFailure(
            lastFailureClass = lastFailureClass,
            sameWifiNetwork = true,
            continuousFailureMs = failureDurationMs,
        )
    }

    @Synchronized
    fun recordFailureAndNextDelayMs(
        failureClass: String,
        nowMs: Long,
        overrideDelayMs: Long? = null,
    ): Pair<Int, Long> {
        if (continuousFailureStartMs == 0L) {
            continuousFailureStartMs = nowMs
        }
        lastFailureClass = failureClass
        if (overrideDelayMs != null) {
            return backoffAttempt to overrideDelayMs
        }
        backoffAttempt += 1
        val msSinceAvail = if (networkAvailableAtMs > 0L) {
            nowMs - networkAvailableAtMs
        } else {
            Long.MAX_VALUE
        }
        val continuousFailureMs = (nowMs - continuousFailureStartMs).coerceAtLeast(0L)
        val delayMs = BackoffSchedule.delayMsForFailure(
            attempt = backoffAttempt,
            failureClass = failureClass,
            msSinceNetworkAvailable = msSinceAvail,
            sameWifiNetwork = currentNetworkHandle != null,
            continuousFailureMs = continuousFailureMs,
        )
        return backoffAttempt to delayMs
    }
}

object NsdPolicy {
    const val CONTINUOUS_OUTAGE_MS = 60_000L
    const val PERIODIC_WINDOW_MS = 7_000L
    const val PERIODIC_INTERVAL_MS = 60_000L

    fun shouldStartNsdWindow(
        outageDurationMs: Long,
        msSinceLastNsdWindow: Long,
        isNsdCurrentlyRunning: Boolean,
    ): Boolean {
        if (isNsdCurrentlyRunning) return false
        if (outageDurationMs < CONTINUOUS_OUTAGE_MS) return true
        return msSinceLastNsdWindow >= PERIODIC_INTERVAL_MS
    }

    fun windowDurationMs(outageDurationMs: Long): Long =
        if (outageDurationMs < CONTINUOUS_OUTAGE_MS) {
            (CONTINUOUS_OUTAGE_MS - outageDurationMs).coerceAtLeast(PERIODIC_WINDOW_MS)
        } else {
            PERIODIC_WINDOW_MS
        }
}

sealed class ErrorRecoveryAction {
    data object ClearCredentialsAndStop : ErrorRecoveryAction()
    data class StopWithFatalMessage(val message: String) : ErrorRecoveryAction()
    data class Reconnect(val fastDelayMs: Long? = null, val reason: String) : ErrorRecoveryAction()
    data object IgnoreNonFatal : ErrorRecoveryAction()
}

object ErrorActionPolicy {
    fun decide(code: String, fatal: Boolean, hasStoredSecret: Boolean, message: String = ""): ErrorRecoveryAction {
        // Older Macs use UNAUTHORIZED for out-of-order frames as well as revoked secrets.
        if (code.equals("UNAUTHORIZED", ignoreCase = true) &&
            message in setOf("Authenticate with hello first", "Not authenticated")
        ) {
            return if (hasStoredSecret) ErrorRecoveryAction.Reconnect(null, "hello_required")
            else ErrorRecoveryAction.StopWithFatalMessage("Pairing interrupted. Check the code on your Mac.")
        }
        return when (code.uppercase()) {
            "UNAUTHORIZED" -> ErrorRecoveryAction.ClearCredentialsAndStop
            "UNSUPPORTED_VERSION" -> ErrorRecoveryAction.StopWithFatalMessage(
                "Protocol version mismatch. Update Orbit on both devices.",
            )
            "SERVER_RESTART", "SUPERSEDED" -> ErrorRecoveryAction.Reconnect(
                fastDelayMs = 300L,
                reason = code.lowercase(),
            )
            "INVALID_TOKEN", "PAIRING_LOCKED", "RATE_LIMITED", "PAIRING_CLOSED" -> {
                if (!hasStoredSecret) {
                    ErrorRecoveryAction.StopWithFatalMessage("Pairing failed ($code). Check the code on your Mac.")
                } else {
                    ErrorRecoveryAction.Reconnect(fastDelayMs = null, reason = code.lowercase())
                }
            }
            "HELLO_TIMEOUT", "MESSAGE_TOO_LARGE", "BAD_ENVELOPE" -> {
                if (!fatal) {
                    ErrorRecoveryAction.IgnoreNonFatal
                } else if (!hasStoredSecret) {
                    ErrorRecoveryAction.StopWithFatalMessage("Connection rejected ($code).")
                } else {
                    ErrorRecoveryAction.Reconnect(fastDelayMs = null, reason = code.lowercase())
                }
            }
            else -> {
                if (!fatal) {
                    ErrorRecoveryAction.IgnoreNonFatal
                } else if (!hasStoredSecret) {
                    ErrorRecoveryAction.StopWithFatalMessage("Connection error ($code).")
                } else {
                    ErrorRecoveryAction.Reconnect(fastDelayMs = null, reason = code.lowercase())
                }
            }
        }
    }
}

/**
 * Thread-safe single-flight coordinator for WebSocket connection startup and reconnects.
 *
 * Claims a connection slot before `activeSocket` is created/assigned so concurrent triggers
 * (such as `onStartCommand` and `wifiCallback.onAvailable`) cannot both open a socket.
 */
class ConnectSingleFlightGuard {
    private var inFlight: Boolean = false
    private var generation: Long = 0L
    private var attemptNetworkHandle: Long? = null

    /**
     * Claims the connect slot if no attempt is currently in flight or active, unless [preempt] is true.
     *
     * @return a non-zero generation token if this caller may proceed to open a socket, or null if skipped.
     */
    @Synchronized
    fun tryBegin(
        hasActiveSocket: Boolean,
        networkHandle: Long? = null,
        preempt: Boolean = false,
    ): Long? {
        if (!preempt && (inFlight || hasActiveSocket)) {
            return null
        }
        inFlight = true
        generation += 1L
        attemptNetworkHandle = networkHandle
        return generation
    }

    /**
     * Returns true only when an in-flight attempt is bound to a different non-null network handle
     * than [networkHandle], avoiding spurious preemption when startup and initial Wi-Fi attach race.
     */
    @Synchronized
    fun shouldPreemptForNetwork(networkHandle: Long?): Boolean {
        if (!inFlight) return false
        return attemptNetworkHandle != null &&
            networkHandle != null &&
            attemptNetworkHandle != networkHandle
    }

    @Synchronized
    fun isInFlight(): Boolean = inFlight

    @Synchronized
    fun owns(attemptGeneration: Long): Boolean = inFlight && generation == attemptGeneration

    /**
     * Releases the in-flight slot only if [attemptGeneration] still owns the active generation.
     */
    @Synchronized
    fun release(attemptGeneration: Long) {
        if (generation == attemptGeneration) {
            inFlight = false
            attemptNetworkHandle = null
        }
    }

    @Synchronized
    fun reset() {
        generation += 1L
        inFlight = false
        attemptNetworkHandle = null
    }
}
