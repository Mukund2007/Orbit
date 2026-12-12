package com.ecosync.app.network

import kotlin.math.min

object BackoffSchedule {
    private val stepsMs = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
    private val fastNetworkNotReadyStepsMs = longArrayOf(500L, 1_000L, 1_000L, 2_000L, 2_000L)
    const val FAST_NETWORK_NOT_READY_WINDOW_MS = 20_000L

    fun delayMsForAttempt(attempt: Int): Long {
        if (attempt <= 0) return stepsMs[0]
        val index = min(attempt - 1, stepsMs.lastIndex)
        return stepsMs[index]
    }

    fun delayMsForFailure(
        attempt: Int,
        failureClass: String,
        msSinceNetworkAvailable: Long,
    ): Long {
        if (failureClass == "network_not_ready" && msSinceNetworkAvailable in 0L until FAST_NETWORK_NOT_READY_WINDOW_MS) {
            if (attempt <= 0) return fastNetworkNotReadyStepsMs[0]
            val index = min(attempt - 1, fastNetworkNotReadyStepsMs.lastIndex)
            return fastNetworkNotReadyStepsMs[index]
        }
        return delayMsForAttempt(attempt)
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
