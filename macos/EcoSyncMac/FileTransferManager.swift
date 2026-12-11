import Foundation
import CryptoKit

struct FileTransferProgress: Equatable {
    let transferId: String
    let fileName: String
    let bytesTransferred: Int64
    let totalBytes: Int64
    let isOutbound: Bool
}

final class FileTransferManager: @unchecked Sendable {
    private struct InboundTransfer {
        let transferId: UUID
        let fileName: String
        let sizeBytes: Int64
        let expectedSha256: String
        let tempURL: URL
        let handle: FileHandle
        var bytesWritten: Int64 = 0
    }

    private struct OutboundTransfer {
        let transferId: UUID
        let fileURL: URL
        let fileName: String
        let sizeBytes: Int64
        let sha256: String
    }

    private let lock = NSLock()
    private let destinationDir: URL
    private var inbound: [UUID: InboundTransfer] = [:]
    private var outbound: [UUID: OutboundTransfer] = [:]

    var onProgress: ((FileTransferProgress?) -> Void)?
    var onFileReceived: ((URL) -> Void)?

    init(destinationDir: URL? = nil) {
        if let destinationDir {
            self.destinationDir = destinationDir
        } else {
            let downloads = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
                ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
            self.destinationDir = downloads.appendingPathComponent("EcoSync", isDirectory: true)
        }
    }

    // MARK: - Inbound

    func handleOffer(_ offer: FileOfferPayload) -> Result<FileAcceptPayload, FileRejectPayload> {
        guard let uuid = UUID(uuidString: offer.transferId) else {
            return .failure(FileRejectPayload(transferId: offer.transferId, reason: "invalid_id"))
        }
        guard offer.sizeBytes >= 0, offer.sizeBytes <= EcoSyncProtocol.maxFileSizeBytes else {
            return .failure(FileRejectPayload(transferId: offer.transferId, reason: "too_large"))
        }

        let safeName = BinaryChunkCodec.sanitizeFileName(offer.fileName)
        let tempURL = FileManager.default.temporaryDirectory.appendingPathComponent("ecosync_\(uuid.uuidString).part")
        FileManager.default.createFile(atPath: tempURL.path, contents: nil)

        do {
            let handle = try FileHandle(forWritingTo: tempURL)
            lock.withLock {
                inbound[uuid] = InboundTransfer(
                    transferId: uuid,
                    fileName: safeName,
                    sizeBytes: offer.sizeBytes,
                    expectedSha256: offer.sha256.lowercased(),
                    tempURL: tempURL,
                    handle: handle
                )
            }
            EcoSyncLogger.log("File", "Accepted inbound offer file=\(safeName) size=\(offer.sizeBytes)")
            onProgress?(FileTransferProgress(
                transferId: offer.transferId,
                fileName: safeName,
                bytesTransferred: 0,
                totalBytes: offer.sizeBytes,
                isOutbound: false
            ))
            return .success(FileAcceptPayload(transferId: offer.transferId))
        } catch {
            try? FileManager.default.removeItem(at: tempURL)
            return .failure(FileRejectPayload(transferId: offer.transferId, reason: "io_error"))
        }
    }

    func handleBinaryChunk(_ data: Data) {
        guard let decoded = BinaryChunkCodec.decode(data) else {
            EcoSyncLogger.log("File", "Dropped malformed binary chunk (\(data.count) bytes)")
            return
        }
        var progress: FileTransferProgress?
        lock.withLock {
            guard var tx = inbound[decoded.transferId] else { return }
            do {
                try tx.handle.seek(toOffset: decoded.offset)
                try tx.handle.write(contentsOf: decoded.chunk)
                tx.bytesWritten += Int64(decoded.chunk.count)
                inbound[decoded.transferId] = tx
                progress = FileTransferProgress(
                    transferId: decoded.transferId.uuidString.lowercased(),
                    fileName: tx.fileName,
                    bytesTransferred: tx.bytesWritten,
                    totalBytes: tx.sizeBytes,
                    isOutbound: false
                )
            } catch {
                EcoSyncLogger.log("File", "Chunk write failed: \(error)")
            }
        }
        if let progress {
            onProgress?(progress)
        }
    }

    func handleComplete(_ complete: FileCompletePayload) -> Bool {
        guard let uuid = UUID(uuidString: complete.transferId) else { return false }
        let removed: InboundTransfer? = lock.withLock {
            inbound.removeValue(forKey: uuid)
        }
        guard let tx = removed else { return false }
        try? tx.handle.close()
        onProgress?(nil)

        guard complete.ok, tx.bytesWritten == tx.sizeBytes else {
            try? FileManager.default.removeItem(at: tx.tempURL)
            EcoSyncLogger.log("File", "Inbound transfer incomplete or failed (\(tx.bytesWritten)/\(tx.sizeBytes))")
            return false
        }

        do {
            let actualHash = try Self.sha256File(at: tx.tempURL)
            guard actualHash == tx.expectedSha256 else {
                try? FileManager.default.removeItem(at: tx.tempURL)
                EcoSyncLogger.log("File", "SHA-256 mismatch for \(tx.fileName)")
                return false
            }

            try FileManager.default.createDirectory(at: destinationDir, withIntermediateDirectories: true)
            let destURL = uniqueDestinationURL(fileName: tx.fileName)
            try FileManager.default.moveItem(at: tx.tempURL, to: destURL)
            EcoSyncLogger.log("File", "Saved \(destURL.lastPathComponent) (\(tx.sizeBytes) bytes)")
            onFileReceived?(destURL)
            return true
        } catch {
            try? FileManager.default.removeItem(at: tx.tempURL)
            EcoSyncLogger.log("File", "Failed to finalize file: \(error)")
            return false
        }
    }

    // MARK: - Outbound

    func prepareOutbound(fileURL: URL) throws -> FileOfferPayload {
        let accessed = fileURL.startAccessingSecurityScopedResource()
        defer { if accessed { fileURL.stopAccessingSecurityScopedResource() } }

        let attrs = try FileManager.default.attributesOfItem(atPath: fileURL.path)
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        guard size <= EcoSyncProtocol.maxFileSizeBytes else {
            throw NSError(domain: "FileTransferManager", code: -1, userInfo: [NSLocalizedDescriptionKey: "File exceeds 500 MB limit"])
        }
        let sha = try Self.sha256File(at: fileURL)
        let uuid = UUID()
        let name = BinaryChunkCodec.sanitizeFileName(fileURL.lastPathComponent)

        lock.withLock {
            outbound[uuid] = OutboundTransfer(
                transferId: uuid,
                fileURL: fileURL,
                fileName: name,
                sizeBytes: size,
                sha256: sha
            )
        }
        return FileOfferPayload(
            transferId: uuid.uuidString.lowercased(),
            fileName: name,
            sizeBytes: size,
            mimeType: "application/octet-stream",
            sha256: sha
        )
    }

    func streamOutbound(
        transferId: String,
        sendBinary: @escaping (Data) async throws -> Void,
        sendComplete: @escaping (FileCompletePayload) async throws -> Void
    ) async {
        guard let uuid = UUID(uuidString: transferId),
              let tx = lock.withLock({ outbound.removeValue(forKey: uuid) }) else {
            return
        }

        let accessed = tx.fileURL.startAccessingSecurityScopedResource()
        defer { if accessed { tx.fileURL.stopAccessingSecurityScopedResource() } }

        do {
            let handle = try FileHandle(forReadingFrom: tx.fileURL)
            defer { try? handle.close() }

            var offset: UInt64 = 0
            while true {
                let chunk = try handle.read(upToCount: EcoSyncProtocol.maxFileChunkBytes) ?? Data()
                if chunk.isEmpty { break }
                let frame = BinaryChunkCodec.encode(transferId: tx.transferId, offset: offset, chunk: chunk)
                try await sendBinary(frame)
                offset += UInt64(chunk.count)
                onProgress?(FileTransferProgress(
                    transferId: transferId,
                    fileName: tx.fileName,
                    bytesTransferred: Int64(offset),
                    totalBytes: tx.sizeBytes,
                    isOutbound: true
                ))
            }
            try await sendComplete(FileCompletePayload(transferId: transferId, sha256: tx.sha256, ok: true))
            EcoSyncLogger.log("File", "Sent \(tx.fileName) (\(tx.sizeBytes) bytes)")
        } catch {
            EcoSyncLogger.log("File", "Outbound stream failed: \(error)")
            try? await sendComplete(FileCompletePayload(transferId: transferId, sha256: tx.sha256, ok: false))
        }
        onProgress?(nil)
    }

    func cancelOutbound(transferId: String) {
        if let uuid = UUID(uuidString: transferId) {
            lock.withLock { _ = outbound.removeValue(forKey: uuid) }
        }
        onProgress?(nil)
    }

    func cancelAll() {
        let activeInbound: [InboundTransfer] = lock.withLock {
            let values = Array(inbound.values)
            inbound.removeAll()
            outbound.removeAll()
            return values
        }
        for tx in activeInbound {
            try? tx.handle.close()
            try? FileManager.default.removeItem(at: tx.tempURL)
        }
        onProgress?(nil)
    }

    private func uniqueDestinationURL(fileName: String) -> URL {
        let fm = FileManager.default
        let candidate = destinationDir.appendingPathComponent(fileName)
        if !fm.fileExists(atPath: candidate.path) {
            return candidate
        }
        let stem = candidate.deletingPathExtension().lastPathComponent
        let ext = candidate.pathExtension
        for idx in 1...999 {
            let name = ext.isEmpty ? "\(stem) (\(idx))" : "\(stem) (\(idx)).\(ext)"
            let next = destinationDir.appendingPathComponent(name)
            if !fm.fileExists(atPath: next.path) {
                return next
            }
        }
        return destinationDir.appendingPathComponent("\(UUID().uuidString)_\(fileName)")
    }

    static func sha256File(at url: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hasher = SHA256()
        while true {
            let data = try handle.read(upToCount: 65_536) ?? Data()
            if data.isEmpty { break }
            hasher.update(data: data)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
