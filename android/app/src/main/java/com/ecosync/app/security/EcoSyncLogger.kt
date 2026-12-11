package com.ecosync.app.security

import android.util.Log

object EcoSyncLogger {
    @Volatile
    var sink: (String, String) -> Unit = { tag, msg ->
        try {
            Log.d(tag, msg)
        } catch (_: RuntimeException) {
            // Running under JVM unit tests where android.util.Log is not mocked
            println("[$tag] $msg")
        }
    }

    fun log(category: String, message: String) {
        sink("EcoSync/$category", message)
    }

    fun logEnvelope(direction: String, type: String, id: String) {
        log("Proto", "$direction type=$type id=$id")
    }
}
