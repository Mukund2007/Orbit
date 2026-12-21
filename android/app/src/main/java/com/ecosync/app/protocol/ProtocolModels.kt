package com.ecosync.app.protocol

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

object EcoSyncProtocol {
    const val VERSION = 1
    const val MAX_CLIPBOARD_BYTES = 49_152
    const val MAX_FILE_CHUNK_BYTES = 49_152
    const val MAX_FILE_SIZE_BYTES = 524_288_000L
    const val MAX_NOTIF_TITLE_CHARS = 256
    const val MAX_NOTIF_TEXT_CHARS = 2_048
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
        private val SHA256_COLON_HEX = Regex("^([0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}$")

        fun parse(rawJson: String): PairingQrPayload {
            val obj = JSONObject(rawJson)
            val vRaw = obj.opt("v")
            require(vRaw is Int && vRaw == EcoSyncProtocol.VERSION) { "Unsupported QR version: $vRaw" }
            val portRaw = obj.opt("port")
            require(portRaw is Int && portRaw in 1..65535) { "Invalid port: $portRaw" }
            val certFingerprint = obj.getString("certFingerprint").also { require(it.isNotBlank()) }
            val normalizedFp = certFingerprint.trim().removePrefix("SHA256:")
            require(SHA256_COLON_HEX.matches(normalizedFp)) { "Malformed certFingerprint" }
            return PairingQrPayload(
                v = vRaw,
                deviceId = obj.getString("deviceId").also { require(it.isNotBlank()) },
                deviceName = obj.getString("deviceName").also { require(it.isNotBlank()) },
                host = obj.getString("host").also { require(it.isNotBlank()) },
                port = portRaw,
                certFingerprint = certFingerprint,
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

data class ClipSetPayload(
    val mimeType: String,
    val text: String,
    val sha256: String,
    val originDeviceId: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): ClipSetPayload = ClipSetPayload(
            mimeType = obj.getString("mimeType"),
            text = obj.getString("text"),
            sha256 = obj.getString("sha256"),
            originDeviceId = obj.getString("originDeviceId"),
        )
    }
}

data class FileOfferPayload(
    val transferId: String,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val sha256: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): FileOfferPayload = FileOfferPayload(
            transferId = obj.getString("transferId"),
            fileName = obj.getString("fileName"),
            sizeBytes = obj.getLong("sizeBytes"),
            mimeType = obj.optString("mimeType", "application/octet-stream"),
            sha256 = obj.getString("sha256"),
        )
    }
}

data class FileCompletePayload(
    val transferId: String,
    val sha256: String,
    val ok: Boolean,
) {
    companion object {
        fun fromJson(obj: JSONObject): FileCompletePayload = FileCompletePayload(
            transferId = obj.getString("transferId"),
            sha256 = obj.getString("sha256"),
            ok = obj.getBoolean("ok"),
        )
    }
}

data class NotifPostPayload(
    val notifId: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val timestampMs: Long,
    val canReply: Boolean,
    val replyLabel: String?,
    val isCall: Boolean,
    val callState: String? = null,
    val callConnectedAtMs: Long? = null,
    val callElapsedMs: Long? = null,
)

data class NotifDismissPayload(
    val notifId: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): NotifDismissPayload =
            NotifDismissPayload(notifId = obj.getString("notifId"))
    }
}

data class NotifReplyPayload(
    val notifId: String,
    val replyText: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): NotifReplyPayload = NotifReplyPayload(
            notifId = obj.getString("notifId"),
            replyText = obj.getString("replyText"),
        )
    }
}

data class CallActionPayload(
    val notifId: String,
    val action: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): CallActionPayload = CallActionPayload(
            notifId = obj.getString("notifId"),
            action = obj.getString("action"),
        )
    }
}

data class CallActionResultPayload(
    val notifId: String,
    val action: String,
    val ok: Boolean,
    val error: String?,
)

data class DeviceStatePayload(
    val volume: Double,
    val muted: Boolean,
    val brightness: Double? = null,
    val ringerMode: String? = null,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): DeviceStatePayload = DeviceStatePayload(
            volume = obj.optDouble("volume", 0.5).coerceIn(0.0, 1.0),
            muted = obj.optBoolean("muted", false),
            brightness = if (obj.has("brightness") && !obj.isNull("brightness")) {
                obj.optDouble("brightness", 0.5).coerceIn(0.0, 1.0)
            } else {
                null
            },
            ringerMode = obj.optString("ringerMode").takeIf { it.isNotEmpty() },
            batteryPercent = if (obj.has("batteryPercent") && !obj.isNull("batteryPercent")) {
                obj.optInt("batteryPercent").coerceIn(0, 100)
            } else {
                null
            },
            isCharging = if (obj.has("isCharging") && !obj.isNull("isCharging")) {
                obj.optBoolean("isCharging")
            } else {
                null
            },
        )
    }
}

data class DeviceControlPayload(
    val target: String,
    val value: Double? = null,
    val boolValue: Boolean? = null,
    val stringValue: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): DeviceControlPayload = DeviceControlPayload(
            target = obj.getString("target"),
            value = if (obj.has("value") && !obj.isNull("value")) obj.optDouble("value") else null,
            boolValue = if (obj.has("boolValue") && !obj.isNull("boolValue")) obj.optBoolean("boolValue") else null,
            stringValue = obj.optString("stringValue").takeIf { it.isNotEmpty() },
        )
    }
}

data class DeviceControlResultPayload(
    val target: String,
    val ok: Boolean,
    val error: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): DeviceControlResultPayload = DeviceControlResultPayload(
            target = obj.getString("target"),
            ok = obj.getBoolean("ok"),
            error = obj.optString("error").takeIf { it.isNotEmpty() },
        )
    }
}

data class WallpaperSyncPayload(
    val imageBase64: String,
    val sha256: String,
    val source: String = "unknown",
) {
    companion object {
        fun fromJson(obj: JSONObject): WallpaperSyncPayload = WallpaperSyncPayload(
            imageBase64 = obj.getString("imageBase64"),
            source = obj.optString("source", "unknown"),
            sha256 = obj.getString("sha256"),
        )
    }
}

data class PhoneAppInfoPayload(
    val packageName: String,
    val appName: String,
    val iconBase64: String,
)

data class AppsListPayload(
    val replace: Boolean,
    val apps: List<PhoneAppInfoPayload>,
)

data class LaunchAppPayload(
    val packageName: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): LaunchAppPayload = LaunchAppPayload(
            packageName = obj.getString("packageName"),
        )
    }
}

object NotificationSanitizer {
    const val SELF_PACKAGE = "com.ecosync.app"
    private const val SCRUBBED_SENSITIVE_TITLE = "Sensitive notification"
    private val SENSITIVE_TITLE_KEYWORDS = listOf(
        "otp",
        "one-time",
        "one time",
        "verification code",
        "security code",
        "passcode",
        "login code",
        "auth code",
        "code is",
        "your code",
        "2fa",
        "mfa",
        "pin is",
        "your pin",
        "cvv",
        "secret code",
        "reset code",
        "debited",
        "credited",
        "card ending",
        "account balance",
    )
    private val PREFIXED_OTP_REGEX = Regex("\\b[A-Za-z]-\\d{4,8}\\b")
    private val CODE_DIGITS_REGEX = Regex(
        "(?i)\\b(?:code|pin|otp|passcode|token)\\b[^0-9\\n]{0,20}\\b\\d{4,8}\\b|\\b\\d{4,8}\\b[^A-Za-z0-9\\n]{0,20}\\b(?:code|pin|otp|passcode|token)\\b",
    )

    fun shouldMirror(
        packageName: String,
        isOngoing: Boolean,
        isGroupSummary: Boolean,
        isCall: Boolean,
        title: String,
        text: String,
        isSecret: Boolean = false,
        redactedPlaceholder: String? = null,
        isPackageBlocked: Boolean = false,
    ): Boolean {
        if (packageName == SELF_PACKAGE) return false
        if (isGroupSummary) return false
        if (isOngoing && !isCall) return false
        if (isSecret) return false
        if (!isCall && isPackageBlocked) return false
        if (!redactedPlaceholder.isNullOrBlank() &&
            (text.contains(redactedPlaceholder, ignoreCase = true) ||
                title.contains(redactedPlaceholder, ignoreCase = true))
        ) {
            return false
        }
        if (title.isBlank() && text.isBlank() && !isCall) return false
        return true
    }

    /**
     * Normalizes notification titles and redacts OTP/sensitive phrases before leaving the device.
     * Call notifications are kept intact so caller identity remains visible on Mac.
     */
    fun scrubTitle(title: String, isCall: Boolean = false): String {
        val normalized = buildString(title.length) {
            var lastWasSpace = true
            for (ch in title) {
                if (ch.isWhitespace() || ch.code < 0x20 || ch.code == 0x7F) {
                    if (!lastWasSpace) {
                        append(' ')
                        lastWasSpace = true
                    }
                } else {
                    append(ch)
                    lastWasSpace = false
                }
            }
        }.trim()
        if (normalized.isEmpty()) return ""
        if (isCall) return normalized
        val lower = normalized.lowercase()
        if (SENSITIVE_TITLE_KEYWORDS.any { lower.contains(it) } ||
            PREFIXED_OTP_REGEX.containsMatchIn(normalized) ||
            CODE_DIGITS_REGEX.containsMatchIn(normalized)
        ) {
            return SCRUBBED_SENSITIVE_TITLE
        }
        return normalized
    }

    fun truncate(input: String, maxChars: Int): String =
        if (input.length <= maxChars) input else input.take(maxChars - 1) + "…"

    fun hashKey(sbnKey: String): String =
        BinaryChunkCodec.sha256Hex(sbnKey.toByteArray(Charsets.UTF_8))
}

object BinaryChunkCodec {
    const val HEADER_SIZE = 24

    fun encode(transferId: UUID, offset: Long, chunk: ByteArray, length: Int = chunk.size): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + length).order(ByteOrder.BIG_ENDIAN)
        buf.putLong(transferId.mostSignificantBits)
        buf.putLong(transferId.leastSignificantBits)
        buf.putLong(offset)
        buf.put(chunk, 0, length)
        return buf.array()
    }

    data class DecodedChunk(val transferId: UUID, val offset: Long, val chunk: ByteArray)

    fun decode(data: ByteArray): DecodedChunk? {
        if (data.size < HEADER_SIZE) return null
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val msb = buf.long
        val lsb = buf.long
        val offset = buf.long
        val payload = ByteArray(data.size - HEADER_SIZE)
        buf.get(payload)
        return DecodedChunk(UUID(msb, lsb), offset, payload)
    }

    fun sanitizeFileName(raw: String, maxLength: Int = 128): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val noControl = buildString(base.length) {
            for (ch in base) {
                if (ch.code >= 0x20 && ch.code != 0x7F) append(ch)
            }
        }
        var cleaned = noControl.trim().trimStart('.')
        cleaned = cleaned.trim()
        if (cleaned.isEmpty()) {
            return "ecosync_file_${System.currentTimeMillis()}"
        }
        if (cleaned.length > maxLength) {
            val dotIdx = cleaned.lastIndexOf('.')
            if (dotIdx > 0 && cleaned.length - dotIdx <= maxLength - 1) {
                val ext = cleaned.substring(dotIdx)
                val stem = cleaned.substring(0, maxLength - ext.length)
                return "$stem$ext"
            }
            return cleaned.take(maxLength)
        }
        return cleaned
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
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
    ): String = wrap("ping", JSONObject().put("seq", seq), id, ts)

    fun buildUnpair(
        reason: String = "user_requested",
        id: String = UUID.randomUUID().toString(),
        ts: Long = System.currentTimeMillis(),
    ): String = wrap("unpair", JSONObject().put("reason", reason), id, ts)

    fun buildClipSet(
        clip: ClipSetPayload,
        id: String = UUID.randomUUID().toString(),
        ts: Long = System.currentTimeMillis(),
    ): String {
        val payload = JSONObject().apply {
            put("mimeType", clip.mimeType)
            put("text", clip.text)
            put("sha256", clip.sha256)
            put("originDeviceId", clip.originDeviceId)
        }
        return wrap("clip_set", payload, id, ts)
    }

    fun buildFileOffer(
        offer: FileOfferPayload,
        id: String = UUID.randomUUID().toString(),
        ts: Long = System.currentTimeMillis(),
    ): String {
        val payload = JSONObject().apply {
            put("transferId", offer.transferId)
            put("fileName", offer.fileName)
            put("sizeBytes", offer.sizeBytes)
            put("mimeType", offer.mimeType)
            put("sha256", offer.sha256)
        }
        return wrap("file_offer", payload, id, ts)
    }

    fun buildFileAccept(transferId: String): String =
        wrap("file_accept", JSONObject().put("transferId", transferId), UUID.randomUUID().toString(), System.currentTimeMillis())

    fun buildFileReject(transferId: String, reason: String): String =
        wrap(
            "file_reject",
            JSONObject().put("transferId", transferId).put("reason", reason),
            UUID.randomUUID().toString(),
            System.currentTimeMillis(),
        )

    fun buildFileComplete(transferId: String, sha256: String, ok: Boolean): String =
        wrap(
            "file_complete",
            JSONObject().put("transferId", transferId).put("sha256", sha256).put("ok", ok),
            UUID.randomUUID().toString(),
            System.currentTimeMillis(),
        )

    fun buildNotifPost(notif: NotifPostPayload): String {
        val payload = JSONObject().apply {
            put("notifId", notif.notifId)
            put("packageName", notif.packageName)
            put("appName", notif.appName)
            put("title", notif.title)
            put("text", notif.text)
            put("timestampMs", notif.timestampMs)
            put("canReply", notif.canReply)
            if (notif.replyLabel != null) put("replyLabel", notif.replyLabel)
            put("isCall", notif.isCall)
            if (notif.callState != null) put("callState", notif.callState)
            if (notif.callConnectedAtMs != null) put("callConnectedAtMs", notif.callConnectedAtMs)
            if (notif.callElapsedMs != null) put("callElapsedMs", notif.callElapsedMs)
        }
        return wrap("notif_post", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildNotifDismiss(notifId: String): String =
        wrap(
            "notif_dismiss",
            JSONObject().put("notifId", notifId),
            UUID.randomUUID().toString(),
            System.currentTimeMillis(),
        )

    fun buildNotifReplyResult(notifId: String, ok: Boolean, error: String? = null): String {
        val payload = JSONObject().apply {
            put("notifId", notifId)
            put("ok", ok)
            if (error != null) put("error", error)
        }
        return wrap("notif_reply_result", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildCallActionResult(
        notifId: String,
        action: String,
        ok: Boolean,
        error: String? = null,
    ): String {
        val payload = JSONObject().apply {
            put("notifId", notifId)
            put("action", action)
            put("ok", ok)
            if (error != null) put("error", error)
        }
        return wrap("call_action_result", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildDeviceState(state: DeviceStatePayload, nearbyName: String? = null): String {
        val payload = JSONObject().apply {
            if (nearbyName != null) put("nearbyName", nearbyName)
            put("volume", state.volume)
            put("muted", state.muted)
            if (state.brightness != null) put("brightness", state.brightness)
            if (state.ringerMode != null) put("ringerMode", state.ringerMode)
            if (state.batteryPercent != null) put("batteryPercent", state.batteryPercent)
            if (state.isCharging != null) put("isCharging", state.isCharging)
        }
        return wrap("device_state", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildDeviceControl(control: DeviceControlPayload): String {
        val payload = JSONObject().apply {
            put("target", control.target)
            if (control.value != null) put("value", control.value)
            if (control.boolValue != null) put("boolValue", control.boolValue)
            if (control.stringValue != null) put("stringValue", control.stringValue)
        }
        return wrap("device_control", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildDeviceControlResult(target: String, ok: Boolean, error: String? = null): String {
        val payload = JSONObject().apply {
            put("target", target)
            put("ok", ok)
            if (error != null) put("error", error)
        }
        return wrap("device_control_result", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildWallpaperSync(wallpaper: WallpaperSyncPayload): String {
        val payload = JSONObject().apply {
            put("imageBase64", wallpaper.imageBase64)
            put("sha256", wallpaper.sha256)
            put("source", wallpaper.source)
        }
        return wrap("wallpaper_sync", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildAppsList(appsList: AppsListPayload): String {
        val arr = org.json.JSONArray()
        for (app in appsList.apps) {
            arr.put(
                JSONObject().apply {
                    put("packageName", app.packageName)
                    put("appName", app.appName)
                    put("iconBase64", app.iconBase64)
                },
            )
        }
        val payload = JSONObject().apply {
            put("replace", appsList.replace)
            put("apps", arr)
        }
        return wrap("apps_list", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
    }

    fun buildLaunchAppResult(packageName: String, ok: Boolean, error: String? = null): String {
        val payload = JSONObject().apply {
            put("packageName", packageName)
            put("ok", ok)
            if (error != null) put("error", error)
        }
        return wrap("launch_app_result", payload, UUID.randomUUID().toString(), System.currentTimeMillis())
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
