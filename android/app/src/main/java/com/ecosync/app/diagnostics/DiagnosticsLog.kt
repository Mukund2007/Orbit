package com.ecosync.app.diagnostics

import android.util.Log
import com.ecosync.app.BuildConfig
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

class DiagnosticsRingBuffer(private val maxEvents: Int = 200) {
    private val events = ArrayDeque<DiagnosticEvent>(maxEvents)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun add(category: String, message: String, nowMs: Long = System.currentTimeMillis()) {
        val formatted = synchronized(timeFormat) { timeFormat.format(Date(nowMs)) }
        if (events.size >= maxEvents) {
            events.removeFirst()
        }
        val event = DiagnosticEvent(nowMs, formatted, category, message)
        events.addLast(event)
        if (BuildConfig.DEBUG) {
            runCatching { Log.d("EcoSync/Diag", event.formatLine()) }
        }
        listeners.forEach { it() }
    }

    @Synchronized
    fun snapshot(): List<DiagnosticEvent> = events.toList()

    @Synchronized
    fun clear() {
        events.clear()
        listeners.forEach { it() }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }
}

object DiagnosticsLog {
    val buffer = DiagnosticsRingBuffer(maxEvents = 200)

    fun record(category: String, message: String) {
        buffer.add(category, message)
    }
}

object SocketFailureClassifier {
    fun classify(t: Throwable): String {
        val msg = t.message?.lowercase().orEmpty()
        return when {
            t is java.net.SocketTimeoutException -> "timeout"
            t is java.net.ConnectException || msg.contains("econnrefused") || msg.contains("connection refused") -> "refused"
            t is javax.net.ssl.SSLException || t is java.security.cert.CertificateException -> "TLS"
            t is java.io.EOFException || msg.contains("closed") || msg.contains("reset") || msg.contains("broken pipe") -> "closed"
            else -> "other(${t.javaClass.simpleName})"
        }
    }
}
