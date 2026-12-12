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
