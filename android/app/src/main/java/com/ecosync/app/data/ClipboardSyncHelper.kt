package com.ecosync.app.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.ecosync.app.protocol.BinaryChunkCodec
import com.ecosync.app.protocol.ClipSetPayload
import com.ecosync.app.protocol.EcoSyncProtocol

class ClipboardSyncHelper(private val selfDeviceId: String) {
    @Volatile
    private var lastSyncedHash: String? = null

    @Synchronized
    fun prepareLocalClip(text: String): ClipSetPayload? {
        if (text.isEmpty()) return null
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > EcoSyncProtocol.MAX_CLIPBOARD_BYTES) return null
        val sha = BinaryChunkCodec.sha256Hex(bytes)
        if (sha == lastSyncedHash) return null
        lastSyncedHash = sha
        return ClipSetPayload(
            mimeType = "text/plain",
            text = text,
            sha256 = sha,
            originDeviceId = selfDeviceId,
        )
    }

    @Synchronized
    fun shouldApplyRemote(payload: ClipSetPayload): Boolean {
        if (payload.originDeviceId == selfDeviceId) return false
        val computed = BinaryChunkCodec.sha256Hex(payload.text.toByteArray(Charsets.UTF_8))
        if (computed != payload.sha256 || computed == lastSyncedHash) return false
        lastSyncedHash = computed
        return true
    }

    fun applyToSystemClipboard(context: Context, payload: ClipSetPayload): Boolean {
        if (!shouldApplyRemote(payload)) return false
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("EcoSync", payload.text))
        return true
    }

    fun readSystemClipboard(context: Context): ClipSetPayload? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0).coerceToText(context)?.toString() ?: return null
        return prepareLocalClip(text)
    }
}
