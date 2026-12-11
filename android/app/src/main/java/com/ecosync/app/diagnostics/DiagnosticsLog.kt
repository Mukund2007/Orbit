package com.ecosync.app.diagnostics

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
        events.addLast(DiagnosticEvent(nowMs, formatted, category, message))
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
