package com.ecosync.app.diagnostics

import android.content.Context
import android.util.Log
import com.ecosync.app.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class DiagnosticEvent(
    val timestampMs: Long,
    val formattedTime: String,
    val category: String,
    val message: String,
) {
    fun formatLine(): String = "[$formattedTime] [$category] $message"
}

object DiagnosticsSanitizer {
    private val keyValueSecretRegex = Regex(
        pattern = """(?i)\b(deviceSecret|pairToken|certFingerprint|secretHash)"?\s*[:=]\s*"?[A-Za-z0-9_.:/+=-]+"?""",
    )
    private val longHexRegex = Regex("""\b[0-9a-fA-F]{32,}\b""")
    private val lineLineRegex = Regex("""[\r\n\t]+""")
    private const val MAX_MESSAGE_CHARS = 512

    fun sanitize(raw: String): String {
        var clean = raw.replace(lineLineRegex, " ").trim()
        clean = keyValueSecretRegex.replace(clean) { match ->
            "${match.groupValues[1]}=[REDACTED]"
        }
        clean = longHexRegex.replace(clean, "[REDACTED]")
        if (clean.length > MAX_MESSAGE_CHARS) {
            clean = clean.take(MAX_MESSAGE_CHARS)
        }
        return clean
    }
}

class DiagnosticsRingBuffer(
    private val maxEvents: Int = 200,
    private val maxPersistedLines: Int = 500,
    private val compactKeepLines: Int = 450,
) {
    private val events = ArrayDeque<DiagnosticEvent>(maxEvents)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val persistedDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val persistedLineRegex = Regex("""^\[(\d{4}-\d{2}-\d{2} (\d{2}:\d{2}:\d{2}\.\d{3}))\] \[([^\]]+)\] (.*)$""")

    private var persistFile: File? = null
    private var persistedLineCount: Int = 0

    fun capacity(): Int = maxEvents

    @Synchronized
    fun attachFile(file: File) {
        if (persistFile?.canonicalPath == file.canonicalPath) return
        file.parentFile?.mkdirs()
        persistFile = file

        val loadedLines = if (file.exists()) {
            runCatching {
                file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val retainedDiskLines = if (loadedLines.size > maxPersistedLines) {
            val trimmed = compactLinesPreservingPriority(loadedLines, compactKeepLines.coerceAtMost(maxPersistedLines))
            rewritePersistedFileLocked(file, trimmed)
            trimmed
        } else {
            loadedLines
        }

        val preAttachEvents = events.toList()
        events.clear()

        for (line in retainedDiskLines) {
            events.addLast(parsePersistedLine(line))
        }
        persistedLineCount = retainedDiskLines.size

        for (ev in preAttachEvents) {
            events.addLast(ev)
            appendEventToFileLocked(ev)
        }
        while (events.size > maxEvents) {
            events.removeFirst()
        }
        listeners.forEach { it() }
    }

    @Synchronized
    fun add(category: String, message: String, nowMs: Long = System.currentTimeMillis()) {
        val safeCategory = DiagnosticsSanitizer.sanitize(category).ifEmpty { "Log" }
        val safeMessage = DiagnosticsSanitizer.sanitize(message)
        val formatted = synchronized(timeFormat) { timeFormat.format(Date(nowMs)) }
        if (events.size >= maxEvents) {
            events.removeFirst()
        }
        val event = DiagnosticEvent(nowMs, formatted, safeCategory, safeMessage)
        events.addLast(event)
        appendEventToFileLocked(event)
        if (BuildConfig.DEBUG) {
            runCatching { Log.d("EcoSync/Diag", event.formatLine()) }
        }
        listeners.forEach { it() }
    }

    @Synchronized
    fun snapshot(): List<DiagnosticEvent> = events.toList()

    @Synchronized
    fun clear() {
        // Clear only the in-memory UI list; keep persisted audit/history lines on disk.
        events.clear()
        listeners.forEach { it() }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun formatPersistedLine(event: DiagnosticEvent): String {
        val fullDate = synchronized(persistedDateFormat) { persistedDateFormat.format(Date(event.timestampMs)) }
        val safeCategory = DiagnosticsSanitizer.sanitize(event.category).ifEmpty { "Log" }
        val safeMessage = DiagnosticsSanitizer.sanitize(event.message)
        return "[$fullDate] [$safeCategory] $safeMessage"
    }

    private fun parsePersistedLine(line: String): DiagnosticEvent {
        val safeLine = DiagnosticsSanitizer.sanitize(line)
        val match = persistedLineRegex.matchEntire(safeLine)
        if (match != null) {
            val fullTs = match.groupValues[1]
            val shortTs = match.groupValues[2]
            val cat = match.groupValues[3]
            val msg = match.groupValues[4]
            val tsMs = synchronized(persistedDateFormat) {
                runCatching { persistedDateFormat.parse(fullTs)?.time }.getOrNull() ?: 0L
            }
            return DiagnosticEvent(tsMs, shortTs, cat, msg)
        }
        return DiagnosticEvent(0L, "--:--:--.---", "Log", safeLine)
    }

    private fun appendEventToFileLocked(event: DiagnosticEvent) {
        val file = persistFile ?: return
        val persistedLine = formatPersistedLine(event)
        runCatching {
            FileOutputStream(file, true).use { out ->
                out.write((persistedLine + "\n").toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            persistedLineCount += 1
            if (persistedLineCount > maxPersistedLines) {
                val allLines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                val lines = compactLinesPreservingPriority(allLines, compactKeepLines.coerceAtMost(maxPersistedLines))
                rewritePersistedFileLocked(file, lines)
                persistedLineCount = lines.size
            }
        }
    }

    private fun compactLinesPreservingPriority(lines: List<String>, targetCount: Int): List<String> {
        if (lines.size <= targetCount) return lines

        // Tier 1: credential-clear audit lines
        val auditIndices = lines.indices.filter { isCredentialClearAuditLine(lines[it]) }
        val maxAuditKeep = minOf(auditIndices.size, (targetCount / 3).coerceAtLeast(1), 50)
        val keptAuditIndexSet = auditIndices.takeLast(maxAuditKeep).toSet()

        // Tier 2: state-change & lifecycle events must not be evicted by high-volume pongs/notifications
        val budgetAfterAudit = (targetCount - keptAuditIndexSet.size).coerceAtLeast(0)
        val stateIndices = lines.indices.filter { it !in keptAuditIndexSet && isStateChangeLine(lines[it]) }
        val keptStateIndexSet = stateIndices.takeLast(budgetAfterAudit).toSet()

        // Tier 3: newest remaining lines (e.g. heartbeat summaries) fill leftover slots
        val budgetAfterState = (budgetAfterAudit - keptStateIndexSet.size).coerceAtLeast(0)
        val otherIndices = lines.indices
            .filter { it !in keptAuditIndexSet && it !in keptStateIndexSet }
            .takeLast(budgetAfterState)
            .toSet()

        val keptIndices = (keptAuditIndexSet + keptStateIndexSet + otherIndices).sorted()
        return keptIndices.map { lines[it] }
    }

    private fun rewritePersistedFileLocked(file: File, lines: List<String>) {
        runCatching {
            val content = if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"
            file.writeText(content, Charsets.UTF_8)
        }
    }

    companion object {
        private const val CREDENTIAL_CLEAR_PREFIX = "Cleared paired credentials "
        private val STATE_CHANGE_CATEGORIES = setOf(
            "Service", "Net", "Conn", "WS", "TLS", "NSD", "Pair", "Backoff", "Proto", "Perm", "Status", "Call",
        )
        private val LINE_CATEGORY_REGEX = Regex("""^\[\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\] \[([^\]]+)\] """)

        fun isCredentialClearAuditLine(line: String): Boolean =
            line.contains("] [Pair] $CREDENTIAL_CLEAR_PREFIX")

        fun isStateChangeLine(line: String): Boolean {
            val cat = LINE_CATEGORY_REGEX.find(line)?.groupValues?.getOrNull(1) ?: return false
            return cat in STATE_CHANGE_CATEGORIES
        }
    }
}

object DiagnosticsLog {
    private const val LOG_FILE_NAME = "ecosync_diagnostics.log"
    val buffer = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)

    fun init(context: Context) {
        val file = File(context.applicationContext.filesDir, LOG_FILE_NAME)
        buffer.attachFile(file)
    }

    fun record(category: String, message: String) {
        buffer.add(category, message)
    }

    fun normalizeClearReason(reason: String): String {
        val trimmed = reason.trim()
        return when {
            trimmed == "user_unpair" || trimmed == "mac_unpair" || trimmed == "other" -> trimmed
            trimmed.startsWith("error:") && trimmed.length > "error:".length -> trimmed
            else -> "other"
        }
    }

    fun recordCredentialsClearedTo(
        targetBuffer: DiagnosticsRingBuffer,
        reason: String,
        errorCode: String? = null,
        macMessage: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val normalizedReason = normalizeClearReason(reason)
        val safeCode = errorCode?.trim()?.takeIf { it.isNotEmpty() } ?: "none"
        val safeMsg = macMessage?.trim()?.takeIf { it.isNotEmpty() } ?: "none"
        val tsFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val timestampText = tsFormat.format(Date(nowMs))
        targetBuffer.add(
            category = "Pair",
            message = "Cleared paired credentials at=$timestampText reason=$normalizedReason errorCode=$safeCode macMessage=$safeMsg",
            nowMs = nowMs,
        )
    }

    fun recordCredentialsCleared(
        reason: String,
        errorCode: String? = null,
        macMessage: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        recordCredentialsClearedTo(
            targetBuffer = buffer,
            reason = reason,
            errorCode = errorCode,
            macMessage = macMessage,
            nowMs = nowMs,
        )
    }
}

object SocketFailureClassifier {
    fun describeCauseChain(t: Throwable): String {
        val parts = mutableListOf<String>()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 6) {
            parts.add("${cur.javaClass.simpleName}:${cur.message ?: ""}")
            cur = cur.cause
            depth += 1
        }
        return parts.joinToString(" <- ")
    }

    fun classify(t: Throwable): String {
        var cur: Throwable? = t
        var depth = 0
        var sawConnectException = false
        while (cur != null && depth < 6) {
            val msg = cur.message?.lowercase().orEmpty()
            when {
                cur is java.net.NoRouteToHostException ||
                    msg.contains("ehostunreach") ||
                    msg.contains("enetunreach") ||
                    msg.contains("network is unreachable") ||
                    msg.contains("no route to host") -> return "network_not_ready"

                cur is java.net.SocketTimeoutException ||
                    msg.contains("timed out") -> return "timeout"

                cur is javax.net.ssl.SSLException ||
                    cur is java.security.cert.CertificateException -> return "TLS"

                msg.contains("econnrefused") ||
                    msg.contains("connection refused") -> return "refused"

                cur is java.io.EOFException ||
                    msg.contains("closed") ||
                    msg.contains("reset") ||
                    msg.contains("broken pipe") -> return "closed"

                cur is java.net.ConnectException -> sawConnectException = true
            }
            cur = cur.cause
            depth += 1
        }
        return if (sawConnectException) "network_not_ready" else "other(${t.javaClass.simpleName})"
    }
}

data class HeartbeatWindowSummary(
    val count: Int,
    val firstSeq: Int,
    val lastSeq: Int,
    val minLatencyMs: Long,
    val maxLatencyMs: Long,
    val windowStartMs: Long,
    val windowEndMs: Long,
) {
    fun formatMessage(): String =
        "Heartbeat summary: pongs=$count seq=$firstSeq..$lastSeq minLatency=${minLatencyMs}ms maxLatency=${maxLatencyMs}ms"
}

class HeartbeatSummaryTracker(private val windowDurationMs: Long = 60_000L) {
    private var count = 0
    private var firstSeq = 0
    private var lastSeq = 0
    private var minLatencyMs = Long.MAX_VALUE
    private var maxLatencyMs = Long.MIN_VALUE
    private var windowStartMs = 0L
    private var windowEndMs = 0L

    @Synchronized
    fun recordPong(seq: Int, latencyMs: Long, nowMs: Long): HeartbeatWindowSummary? {
        var completed: HeartbeatWindowSummary? = null
        if (count > 0 && nowMs - windowStartMs >= windowDurationMs) {
            completed = snapshotAndResetLocked()
        }
        if (count == 0) {
            windowStartMs = nowMs
            firstSeq = seq
        }
        count += 1
        lastSeq = seq
        if (latencyMs < minLatencyMs) minLatencyMs = latencyMs
        if (latencyMs > maxLatencyMs) maxLatencyMs = latencyMs
        windowEndMs = nowMs
        return completed
    }

    @Synchronized
    fun flush(): HeartbeatWindowSummary? {
        if (count == 0) return null
        return snapshotAndResetLocked()
    }

    private fun snapshotAndResetLocked(): HeartbeatWindowSummary {
        val summary = HeartbeatWindowSummary(
            count = count,
            firstSeq = firstSeq,
            lastSeq = lastSeq,
            minLatencyMs = minLatencyMs,
            maxLatencyMs = maxLatencyMs,
            windowStartMs = windowStartMs,
            windowEndMs = windowEndMs,
        )
        count = 0
        firstSeq = 0
        lastSeq = 0
        minLatencyMs = Long.MAX_VALUE
        maxLatencyMs = Long.MIN_VALUE
        windowStartMs = 0L
        windowEndMs = 0L
        return summary
    }
}

object HotspotDetector {
    fun isHotspotInterfaceName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.startsWith("ap_br_") ||
            lower.startsWith("swlan") ||
            lower.startsWith("softap") ||
            Regex("^ap\\d+$").matches(lower)
    }

    fun detectActiveHotspot(
        activeWifiInterfaceName: String? = null,
        upInterfaceNames: List<String>? = null,
    ): Boolean {
        if (activeWifiInterfaceName != null && isHotspotInterfaceName(activeWifiInterfaceName)) {
            return true
        }
        val names = upInterfaceNames ?: runCatching {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList()
                ?.filter { !it.isLoopback && it.isUp && it.inetAddresses.asSequence().any { addr -> addr is java.net.Inet4Address } }
                ?.map { it.name }
                .orEmpty()
        }.getOrDefault(emptyList())
        return names.any { isHotspotInterfaceName(it) }
    }
}

object ProcessExitFormatter {
    fun reasonName(reason: Int): String = when (reason) {
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }
}
