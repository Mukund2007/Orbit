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
    static let defaultMaxInFlightBytes: Int64 = 524_288_000 // 500 MB
    static let freeSpaceHeadroomBytes: Int64 = 67_108_864   // 64 MB safety headroom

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
    private let tempDir: URL
    private let maxInFlightBytes: Int64
    private let freeSpaceProvider: () -> Int64?
    private var inbound: [UUID: InboundTransfer] = [:]
    private var outbound: [UUID: OutboundTransfer] = [:]

    var onProgress: ((FileTransferProgress?) -> Void)?
    var onFileReceived: ((URL) -> Void)?
    var onFileSent: ((String) -> Void)?

    init(
        destinationDir: URL? = nil,
        tempDir: URL = FileManager.default.temporaryDirectory,
        maxInFlightBytes: Int64 = FileTransferManager.defaultMaxInFlightBytes,
        freeSpaceProvider: (() -> Int64?)? = nil
    ) {
        if let destinationDir {
            self.destinationDir = destinationDir
        } else {
            let downloads = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
                ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
            self.destinationDir = downloads.appendingPathComponent("EcoSync", isDirectory: true)
        }
        self.tempDir = tempDir
        self.maxInFlightBytes = maxInFlightBytes
        let dirForSpace = self.destinationDir
        self.freeSpaceProvider = freeSpaceProvider ?? { Self.availableDiskSpace(for: dirForSpace) }
        Self.cleanupStaleTempFiles(in: tempDir)
    }

    // MARK: - Inbound

    func handleOffer(_ offer: FileOfferPayload) -> Result<FileAcceptPayload, FileRejectPayload> {
        guard let uuid = UUID(uuidString: offer.transferId) else {
            return .failure(FileRejectPayload(transferId: offer.transferId, reason: "invalid_id"))
        }
        guard offer.sizeBytes >= 0, offer.sizeBytes <= EcoSyncProtocol.maxFileSizeBytes else {
            return .failure(FileRejectPayload(transferId: offer.transferId, reason: "too_large"))
        }

        if let freeBytes = freeSpaceProvider(), freeBytes < (offer.sizeBytes + Self.freeSpaceHeadroomBytes) {
            EcoSyncLogger.log("File", "Rejected offer: insufficient disk space (\(freeBytes) bytes free)")
            return .failure(FileRejectPayload(transferId: offer.transferId, reason: "insufficient_space"))
        }

        let safeName = BinaryChunkCodec.sanitizeFileName(offer.fileName)
        let tempURL = tempDir.appendingPathComponent("ecosync_\(uuid.uuidString).part")
        FileManager.default.createFile(atPath: tempURL.path, contents: nil)

        do {
            let handle = try FileHandle(forWritingTo: tempURL)
            let capExceeded: Bool = lock.withLock {
                let currentInFlight = inbound.values.reduce(Int64(0)) { $0 + $1.sizeBytes }
                if currentInFlight + offer.sizeBytes > maxInFlightBytes {
                    return true
                }
                inbound[uuid] = InboundTransfer(
                    transferId: uuid,
                    fileName: safeName,
                    sizeBytes: offer.sizeBytes,
                    expectedSha256: offer.sha256.lowercased(),
                    tempURL: tempURL,
                    handle: handle
                )
                return false
            }
            if capExceeded {
                try? handle.close()
                try? FileManager.default.removeItem(at: tempURL)
                EcoSyncLogger.log("File", "Rejected offer: in-flight cap exceeded")
                return .failure(FileRejectPayload(transferId: offer.transferId, reason: "busy"))
            }

            EcoSyncLogger.logPublic("File", "Accepted inbound offer id=\(offer.transferId) size=\(offer.sizeBytes)")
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

    @discardableResult
    func handleBinaryChunk(_ data: Data) -> Bool {
        guard let decoded = BinaryChunkCodec.decode(data) else {
            EcoSyncLogger.log("File", "Dropped malformed binary chunk (\(data.count) bytes)")
            return false
        }
        var progress: FileTransferProgress?
        var invalidTx: InboundTransfer?
        var accepted = false

        lock.withLock {
            guard var tx = inbound[decoded.transferId] else { return }
            let chunkLen = Int64(decoded.chunk.count)
            let endOffset = Int64(decoded.offset) + chunkLen

            // Reject out-of-bounds or overlapping/out-of-order chunks
            guard decoded.offset <= UInt64(tx.sizeBytes),
                  Int64(decoded.offset) == tx.bytesWritten,
                  endOffset <= tx.sizeBytes,
                  chunkLen > 0 else {
                EcoSyncLogger.log("File", "Rejected invalid chunk offset=\(decoded.offset) len=\(chunkLen) expected=\(tx.bytesWritten) size=\(tx.sizeBytes)")
                invalidTx = inbound.removeValue(forKey: decoded.transferId)
                return
            }

            do {
                try tx.handle.seek(toOffset: decoded.offset)
                try tx.handle.write(contentsOf: decoded.chunk)
                tx.bytesWritten += chunkLen
                inbound[decoded.transferId] = tx
                accepted = true
                progress = FileTransferProgress(
                    transferId: decoded.transferId.uuidString.lowercased(),
                    fileName: tx.fileName,
                    bytesTransferred: tx.bytesWritten,
                    totalBytes: tx.sizeBytes,
                    isOutbound: false
                )
            } catch {
                EcoSyncLogger.log("File", "Chunk write failed: \(error)")
                invalidTx = inbound.removeValue(forKey: decoded.transferId)
            }
        }

        if let invalidTx {
            try? invalidTx.handle.close()
            try? FileManager.default.removeItem(at: invalidTx.tempURL)
            onProgress?(nil)
            return false
        }
        if let progress {
            onProgress?(progress)
        }
        return accepted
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
                EcoSyncLogger.logPublic("File", "SHA-256 mismatch for transfer id=\(complete.transferId)")
                return false
            }

            try FileManager.default.createDirectory(at: destinationDir, withIntermediateDirectories: true)
            let destURL = uniqueDestinationURL(fileName: tx.fileName)
            try FileManager.default.moveItem(at: tx.tempURL, to: destURL)
            EcoSyncLogger.logPublic("File", "Saved transfer id=\(complete.transferId) (\(tx.sizeBytes) bytes)")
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
            EcoSyncLogger.logPublic("File", "Sent transfer id=\(transferId) (\(tx.sizeBytes) bytes)")
            onProgress?(nil)
            onFileSent?(tx.fileName)
        } catch {
            EcoSyncLogger.log("File", "Outbound stream failed: \(error)")
            try? await sendComplete(FileCompletePayload(transferId: transferId, sha256: tx.sha256, ok: false))
            onProgress?(nil)
        }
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

    static func cleanupStaleTempFiles(in tempDir: URL) {
        let fm = FileManager.default
        guard let items = try? fm.contentsOfDirectory(at: tempDir, includingPropertiesForKeys: nil) else { return }
        for url in items where url.lastPathComponent.hasPrefix("ecosync_") && url.pathExtension == "part" {
            try? fm.removeItem(at: url)
        }
    }

    static func availableDiskSpace(for directory: URL) -> Int64? {
        let probe = FileManager.default.fileExists(atPath: directory.path)
            ? directory
            : FileManager.default.homeDirectoryForCurrentUser
        let values = try? probe.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeAvailableCapacityKey])
        if let important = values?.volumeAvailableCapacityForImportantUsage {
            return important
        }
        if let regular = values?.volumeAvailableCapacity {
            return Int64(regular)
        }
        return nil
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
