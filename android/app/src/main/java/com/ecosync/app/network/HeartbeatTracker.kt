package com.ecosync.app.network

class HeartbeatTracker(
    val pingIntervalMs: Long = 15_000L,
    val pongTimeoutMs: Long = 10_000L,
) {
    private var nextSeq = 1
    private var pendingSeq: Int? = null
    private var pendingSentAtMs: Long? = null

    @Synchronized
    fun reset() {
        nextSeq = 1
        pendingSeq = null
        pendingSentAtMs = null
    }

    @Synchronized
    fun startPing(nowMs: Long): Int {
        val seq = nextSeq++
        pendingSeq = seq
        pendingSentAtMs = nowMs
        return seq
    }

    /**
     * Records an incoming pong. Returns round-trip latency in ms if it matched
     * the currently pending ping, or null if unexpected/stale.
     */
    @Synchronized
    fun onPongReceived(seq: Int, nowMs: Long): Long? {
        val expected = pendingSeq ?: return null
        val sentAt = pendingSentAtMs ?: return null
        if (seq != expected) return null
        pendingSeq = null
        pendingSentAtMs = null
        return (nowMs - sentAt).coerceAtLeast(0L)
    }

    @Synchronized
    fun isPongTimedOut(nowMs: Long): Boolean {
        val sentAt = pendingSentAtMs ?: return false
        return (nowMs - sentAt) >= pongTimeoutMs
    }
}
