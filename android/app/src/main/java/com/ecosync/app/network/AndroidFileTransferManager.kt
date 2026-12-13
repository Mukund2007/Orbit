package com.ecosync.app.network

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.protocol.BinaryChunkCodec
import com.ecosync.app.protocol.EcoSyncProtocol
import com.ecosync.app.protocol.FileCompletePayload
import com.ecosync.app.protocol.FileOfferPayload
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TransferProgress(
    val transferId: String,
    val fileName: String,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val isOutbound: Boolean,
)

class AndroidFileTransferManager private constructor(
    private val context: Context?,
    private val tempDir: File,
    private val onProgress: (TransferProgress?) -> Unit,
    private val onFileSaved: (String) -> Unit,
    private val onFileSent: (String) -> Unit = {},
    private val maxInFlightBytes: Long = DEFAULT_MAX_IN_FLIGHT_BYTES,
    private val freeSpaceProvider: () -> Long = { queryAvailableBytes(tempDir) },
) {
    constructor(
        context: Context,
        onProgress: (TransferProgress?) -> Unit,
        onFileSaved: (String) -> Unit,
        onFileSent: (String) -> Unit = {},
    ) : this(
        context = context.applicationContext,
        tempDir = context.applicationContext.cacheDir,
        onProgress = onProgress,
        onFileSaved = onFileSaved,
        onFileSent = onFileSent,
        maxInFlightBytes = DEFAULT_MAX_IN_FLIGHT_BYTES,
        freeSpaceProvider = { queryAvailableBytes(context.applicationContext.cacheDir) },
    )

    internal constructor(
        tempDir: File,
        maxInFlightBytes: Long = DEFAULT_MAX_IN_FLIGHT_BYTES,
        freeSpaceProvider: () -> Long = { queryAvailableBytes(tempDir) },
        onProgress: (TransferProgress?) -> Unit = {},
        onFileSaved: (String) -> Unit = {},
        onFileSent: (String) -> Unit = {},
    ) : this(
        context = null,
        tempDir = tempDir,
        onProgress = onProgress,
        onFileSaved = onFileSaved,
        onFileSent = onFileSent,
        maxInFlightBytes = maxInFlightBytes,
        freeSpaceProvider = freeSpaceProvider,
    )
    private data class InboundTx(
        val id: UUID,
        val fileName: String,
        val sizeBytes: Long,
        val mimeType: String,
        val expectedSha256: String,
        val tempFile: File,
        val raf: RandomAccessFile,
        var bytesWritten: Long = 0L,
    )

    private data class OutboundTx(
        val id: UUID,
        val uri: Uri? = null,
        val localFile: File? = null,
        val fileName: String,
        val sizeBytes: Long,
        val sha256: String,
    )

    private val inbound = ConcurrentHashMap<UUID, InboundTx>()
    private val outbound = ConcurrentHashMap<UUID, OutboundTx>()

    init {
        cleanupStaleTempFiles(tempDir)
    }

    fun handleOffer(offer: FileOfferPayload): Pair<Boolean, String?> {
        val uuid = try {
            UUID.fromString(offer.transferId)
        } catch (_: Exception) {
            return false to "invalid_id"
        }
        if (offer.sizeBytes < 0 || offer.sizeBytes > EcoSyncProtocol.MAX_FILE_SIZE_BYTES) {
            return false to "too_large"
        }
        val freeBytes = freeSpaceProvider()
        if (freeBytes < offer.sizeBytes + FREE_SPACE_HEADROOM_BYTES) {
            DiagnosticsLog.record("File", "Rejected offer: insufficient disk space ($freeBytes bytes free)")
            return false to "insufficient_space"
        }

        val currentInFlight = inbound.values.sumOf { it.sizeBytes }
        if (currentInFlight + offer.sizeBytes > maxInFlightBytes) {
            DiagnosticsLog.record("File", "Rejected offer: in-flight cap exceeded")
            return false to "busy"
        }

        val safeName = BinaryChunkCodec.sanitizeFileName(offer.fileName)
        val tempFile = File(tempDir, "ecosync_${uuid}.part")
        return try {
            val raf = RandomAccessFile(tempFile, "rw")
            inbound[uuid] = InboundTx(
                id = uuid,
                fileName = safeName,
                sizeBytes = offer.sizeBytes,
                mimeType = offer.mimeType,
                expectedSha256 = offer.sha256.lowercase(),
                tempFile = tempFile,
                raf = raf,
            )
            DiagnosticsLog.record("File", "Accepted inbound $safeName (${offer.sizeBytes} bytes)")
            onProgress(TransferProgress(offer.transferId, safeName, 0L, offer.sizeBytes, isOutbound = false))
            true to null
        } catch (e: Exception) {
            tempFile.delete()
            false to "io_error"
        }
    }

    fun handleBinaryChunk(bytes: ByteArray): Boolean {
        val decoded = BinaryChunkCodec.decode(bytes) ?: return false
        val tx = inbound[decoded.transferId] ?: return false
        synchronized(tx) {
            val chunkLen = decoded.chunk.size.toLong()
            val endOffset = decoded.offset + chunkLen
            if (decoded.offset < 0 ||
                decoded.offset != tx.bytesWritten ||
                endOffset > tx.sizeBytes ||
                chunkLen <= 0L
            ) {
                DiagnosticsLog.record("File", "Rejected invalid chunk offset=${decoded.offset} len=$chunkLen expected=${tx.bytesWritten} size=${tx.sizeBytes}")
                inbound.remove(decoded.transferId)
                try {
                    tx.raf.close()
                } catch (_: Exception) {
                }
                tx.tempFile.delete()
                onProgress(null)
                return false
            }

            return try {
                tx.raf.seek(decoded.offset)
                tx.raf.write(decoded.chunk)
                tx.bytesWritten += chunkLen
                onProgress(
                    TransferProgress(
                        transferId = decoded.transferId.toString(),
                        fileName = tx.fileName,
                        bytesTransferred = tx.bytesWritten,
                        totalBytes = tx.sizeBytes,
                        isOutbound = false,
                    ),
                )
                true
            } catch (e: Exception) {
                DiagnosticsLog.record("File", "Chunk write error: ${e.message}")
                inbound.remove(decoded.transferId)
                try {
                    tx.raf.close()
                } catch (_: Exception) {
                }
                tx.tempFile.delete()
                onProgress(null)
                false
            }
        }
    }

    fun handleComplete(complete: FileCompletePayload): Boolean {
        val uuid = try {
            UUID.fromString(complete.transferId)
        } catch (_: Exception) {
            return false
        }
        val tx = inbound.remove(uuid) ?: return false
        try {
            tx.raf.close()
        } catch (_: Exception) {
        }
        onProgress(null)

        if (!complete.ok || tx.bytesWritten != tx.sizeBytes) {
            tx.tempFile.delete()
            DiagnosticsLog.record("File", "Incomplete transfer for ${tx.fileName}")
            return false
        }

        return try {
            val actualHash = sha256File(tx.tempFile)
            if (actualHash != tx.expectedSha256) {
                tx.tempFile.delete()
                DiagnosticsLog.record("File", "SHA-256 mismatch for ${tx.fileName}")
                return false
            }
            saveToDownloads(tx.tempFile, tx.fileName, tx.mimeType)
            tx.tempFile.delete()
            DiagnosticsLog.record("File", "Saved ${tx.fileName} (${tx.sizeBytes} bytes)")
            onFileSaved(tx.fileName)
            true
        } catch (e: Exception) {
            tx.tempFile.delete()
            DiagnosticsLog.record("File", "Failed to save ${tx.fileName}: ${e.message}")
            false
        }
    }

    fun prepareOutbound(uri: Uri): FileOfferPayload? {
        val cr = context?.contentResolver ?: return null
        var displayName = "ecosync_file"
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }

        val (sha, counted) = cr.openInputStream(uri)?.use { sha256AndCount(it) } ?: return null

        val finalSize = if (size > 0) size else counted
        if (finalSize > EcoSyncProtocol.MAX_FILE_SIZE_BYTES) return null

        val safeName = BinaryChunkCodec.sanitizeFileName(displayName)
        val uuid = UUID.randomUUID()
        outbound[uuid] = OutboundTx(uuid, uri = uri, fileName = safeName, sizeBytes = finalSize, sha256 = sha)
        return FileOfferPayload(
            transferId = uuid.toString(),
            fileName = safeName,
            sizeBytes = finalSize,
            mimeType = cr.getType(uri) ?: "application/octet-stream",
            sha256 = sha,
        )
    }

    internal fun prepareOutboundFile(
        file: File,
        mimeType: String = "application/octet-stream",
    ): FileOfferPayload? {
        if (!file.isFile) return null
        val (sha, counted) = file.inputStream().use { sha256AndCount(it) }
        val finalSize = if (file.length() > 0L) file.length() else counted
        if (finalSize > EcoSyncProtocol.MAX_FILE_SIZE_BYTES) return null

        val safeName = BinaryChunkCodec.sanitizeFileName(file.name)
        val uuid = UUID.randomUUID()
        outbound[uuid] = OutboundTx(uuid, localFile = file, fileName = safeName, sizeBytes = finalSize, sha256 = sha)
        return FileOfferPayload(
            transferId = uuid.toString(),
            fileName = safeName,
            sizeBytes = finalSize,
            mimeType = mimeType,
            sha256 = sha,
        )
    }

    fun streamOutbound(
        transferId: String,
        sendBinary: (ByteArray) -> Boolean,
        sendComplete: (String, Boolean) -> Unit,
    ) {
        val uuid = try {
            UUID.fromString(transferId)
        } catch (_: Exception) {
            return
        }
        val tx = outbound.remove(uuid) ?: return
        try {
            val stream = tx.localFile?.inputStream()
                ?: tx.uri?.let { context?.contentResolver?.openInputStream(it) }
                ?: throw IllegalStateException("Cannot open input stream")
            stream.use { input ->
                val buf = ByteArray(EcoSyncProtocol.MAX_FILE_CHUNK_BYTES)
                var offset = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    val frame = BinaryChunkCodec.encode(tx.id, offset, buf, read)
                    if (!sendBinary(frame)) {
                        throw IllegalStateException("WebSocket send failed")
                    }
                    offset += read
                    onProgress(TransferProgress(transferId, tx.fileName, offset, tx.sizeBytes, isOutbound = true))
                }
            }
            sendComplete(tx.sha256, true)
            DiagnosticsLog.record("File", "Sent ${tx.fileName} (${tx.sizeBytes} bytes)")
            onFileSent(tx.fileName)
        } catch (e: Exception) {
            DiagnosticsLog.record("File", "Send failed for ${tx.fileName}: ${e.message}")
            sendComplete(tx.sha256, false)
        } finally {
            onProgress(null)
        }
    }

    fun cancelOutbound(transferId: String) {
        try {
            outbound.remove(UUID.fromString(transferId))
        } catch (_: Exception) {
        }
        onProgress(null)
    }

    fun cancelAll() {
        inbound.values.forEach { tx ->
            try {
                tx.raf.close()
            } catch (_: Exception) {
            }
            tx.tempFile.delete()
        }
        inbound.clear()
        outbound.clear()
        onProgress(null)
    }

    private fun saveToDownloads(tempFile: File, fileName: String, mimeType: String) {
        val ctx = context ?: return
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/EcoSync")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert failed")
        resolver.openOutputStream(uri)?.use { out ->
            tempFile.inputStream().use { it.copyTo(out) }
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }

    private fun sha256File(file: File): String =
        file.inputStream().use { sha256AndCount(it).first }

    private fun sha256AndCount(input: InputStream): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var counted = 0L
        val buf = ByteArray(65_536)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
            counted += read
        }
        return digest.digest().joinToString("") { "%02x".format(it) } to counted
    }

    companion object {
        const val DEFAULT_MAX_IN_FLIGHT_BYTES = 524_288_000L // 500 MB
        const val FREE_SPACE_HEADROOM_BYTES = 67_108_864L    // 64 MB

        fun cleanupStaleTempFiles(cacheDir: File) {
            cacheDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("ecosync_") && f.name.endsWith(".part")) {
                    f.delete()
                }
            }
        }

        fun queryAvailableBytes(dir: File): Long {
            return try {
                StatFs(dir.absolutePath).availableBytes
            } catch (_: Exception) {
                Long.MAX_VALUE
            }
        }
    }
}
