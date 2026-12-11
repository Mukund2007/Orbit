package com.ecosync.app.protocol

import org.json.JSONObject
import java.util.UUID

object EcoSyncProtocol {
    const val VERSION = 1
}

data class PairingQrPayload(
    val v: Int,
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val certFingerprint: String,
    val pairToken: String,
) {
    companion object {
        fun parse(rawJson: String): PairingQrPayload {
            val obj = JSONObject(rawJson)
            val v = obj.getInt("v")
            require(v == EcoSyncProtocol.VERSION) { "Unsupported QR version: $v" }
            val port = obj.getInt("port")
            require(port in 1..65535) { "Invalid port: $port" }
            return PairingQrPayload(
                v = v,
                deviceId = obj.getString("deviceId").also { require(it.isNotBlank()) },
                deviceName = obj.getString("deviceName").also { require(it.isNotBlank()) },
                host = obj.getString("host").also { require(it.isNotBlank()) },
                port = port,
                certFingerprint = obj.getString("certFingerprint").also { require(it.isNotBlank()) },
                pairToken = obj.getString("pairToken").also { require(it.isNotBlank()) },
            )
        }
    }
}

data class EnvelopeHeader(
    val v: Int,
    val type: String,
    val id: String,
    val ts: Long,
    val payload: JSONObject,
) {
    companion object {
        fun parse(rawJson: String): EnvelopeHeader {
            val obj = JSONObject(rawJson)
            return EnvelopeHeader(
                v = obj.getInt("v"),
                type = obj.getString("type"),
                id = obj.getString("id"),
                ts = obj.getLong("ts"),
                payload = obj.getJSONObject("payload"),
            )
        }
    }
}

data class PairOkPayload(
    val deviceId: String,
    val deviceName: String,
    val sessionId: String,
    val heartbeatIntervalMs: Int,
    val deviceSecret: String?,
) {
    companion object {
        fun fromJson(obj: JSONObject): PairOkPayload = PairOkPayload(
            deviceId = obj.getString("deviceId"),
            deviceName = obj.getString("deviceName"),
            sessionId = obj.getString("sessionId"),
            heartbeatIntervalMs = obj.getInt("heartbeatIntervalMs"),
            deviceSecret = if (obj.isNull("deviceSecret")) null else obj.optString("deviceSecret").takeIf { it.isNotEmpty() },
        )
    }
}

data class ErrorPayload(
    val code: String,
    val message: String,
    val fatal: Boolean,
) {
    companion object {
        fun fromJson(obj: JSONObject): ErrorPayload = ErrorPayload(
            code = obj.getString("code"),
            message = obj.getString("message"),
            fatal = obj.optBoolean("fatal", true),
        )
    }
}

object EnvelopeBuilder {
    fun buildHello(
        deviceId: String,
        deviceName: String,
        appVersion: String,
        pairToken: String? = null,
        deviceSecret: String? = null,
        id: String = UUID.randomUUID().toString(),
        ts: Long = System.currentTimeMillis(),
    ): String {
        val payload = JSONObject().apply {
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            put("platform", "android")
            put("appVersion", appVersion)
            if (pairToken != null) put("pairToken", pairToken)
            if (deviceSecret != null) put("deviceSecret", deviceSecret)
        }
        return wrap("hello", payload, id, ts)
    }

    fun buildPing(
        seq: Int,
        id: String = UUID.randomUUID().toString(),
        ts: Long = System.currentTimeMillis(),
    ): String {
        val payload = JSONObject().put("seq", seq)
        return wrap("ping", payload, id, ts)
    }

    private fun wrap(type: String, payload: JSONObject, id: String, ts: Long): String {
        return JSONObject().apply {
            put("v", EcoSyncProtocol.VERSION)
            put("type", type)
            put("id", id)
            put("ts", ts)
            put("payload", payload)
        }.toString()
    }
}
