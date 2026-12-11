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
