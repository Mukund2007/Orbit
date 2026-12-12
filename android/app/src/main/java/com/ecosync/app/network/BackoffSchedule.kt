package com.ecosync.app.network

import kotlin.math.min

object BackoffSchedule {
    private val stepsMs = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L)

    fun delayMsForAttempt(attempt: Int): Long {
        if (attempt <= 0) return stepsMs[0]
        val index = min(attempt - 1, stepsMs.lastIndex)
        return stepsMs[index]
    }
}

sealed class ReconnectTargetDecision {
    data class Connect(val host: String, val port: Int, val fromNsd: Boolean) : ReconnectTargetDecision()
    data object WaitForNsd : ReconnectTargetDecision()
}

object ReconnectTargetPolicy {
    const val DEFAULT_SAVED_PORT_PROBE_COOLDOWN_MS = 45_000L

    fun decide(
        discovered: DiscoveredHost?,
        savedHost: String,
        savedPort: Int,
        lastFailureWasRefused: Boolean,
        consecutiveSavedPortFailures: Int,
        nowMs: Long,
        lastSavedPortAttemptMs: Long,
        probeCooldownMs: Long = DEFAULT_SAVED_PORT_PROBE_COOLDOWN_MS,
    ): ReconnectTargetDecision {
        if (discovered != null) {
            return ReconnectTargetDecision.Connect(discovered.host, discovered.port, fromNsd = true)
        }
        val needsSlowCooldown = lastFailureWasRefused || consecutiveSavedPortFailures >= 1
        if (needsSlowCooldown && lastSavedPortAttemptMs > 0L && (nowMs - lastSavedPortAttemptMs) < probeCooldownMs) {
            return ReconnectTargetDecision.WaitForNsd
        }
        return ReconnectTargetDecision.Connect(savedHost, savedPort, fromNsd = false)
    }
}
