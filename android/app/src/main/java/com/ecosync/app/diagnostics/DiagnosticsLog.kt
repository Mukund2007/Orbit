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
            val trimmed = compactLinesPreservingAudit(loadedLines, compactKeepLines.coerceAtMost(maxPersistedLines))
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
                val lines = compactLinesPreservingAudit(allLines, compactKeepLines.coerceAtMost(maxPersistedLines))
                rewritePersistedFileLocked(file, lines)
                persistedLineCount = lines.size
            }
        }
    }

    private fun compactLinesPreservingAudit(lines: List<String>, targetCount: Int): List<String> {
        if (lines.size <= targetCount) return lines
        val auditIndices = lines.indices.filter { isCredentialClearAuditLine(lines[it]) }
        val maxAuditKeep = minOf(auditIndices.size, (targetCount / 2).coerceAtLeast(1), 50)
        val keptAuditIndexSet = auditIndices.takeLast(maxAuditKeep).toSet()
        val remainingBudget = (targetCount - keptAuditIndexSet.size).coerceAtLeast(0)
        val regularIndices = lines.indices.filter { it !in keptAuditIndexSet }.takeLast(remainingBudget).toSet()
        val keptIndices = (keptAuditIndexSet + regularIndices).sorted()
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

        fun isCredentialClearAuditLine(line: String): Boolean =
            line.contains("] [Pair] $CREDENTIAL_CLEAR_PREFIX")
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
