import Foundation

enum EcoSyncProtocol {
    static let version = 1
    static let bonjourServiceType = "_ecosync._tcp"
    static let preferredPort: UInt16 = 8765
    static let heartbeatIntervalMs = 15_000
    static let serverIdleTimeoutSeconds: TimeInterval = 35.0
    static let maxClipboardBytes = 49_152
    static let maxFileChunkBytes = 49_152
    static let maxFileSizeBytes: Int64 = 524_288_000
}

enum MessageType: String, Codable {
    case hello
    case pairOk = "pair_ok"
    case ping
    case pong
    case error
    case unpair
    case clipSet = "clip_set"
    case fileOffer = "file_offer"
    case fileAccept = "file_accept"
    case fileReject = "file_reject"
    case fileComplete = "file_complete"
}

struct EnvelopeHeader: Decodable {
    let v: Int
    let type: String
    let id: String
    let ts: Int64
}

struct Envelope<Payload: Codable>: Codable {
    let v: Int
    let type: MessageType
    let id: String
    let ts: Int64
    let payload: Payload

    init(type: MessageType, id: String = UUID().uuidString, ts: Int64 = Int64(Date().timeIntervalSince1970 * 1000), payload: Payload) {
        self.v = EcoSyncProtocol.version
        self.type = type
        self.id = id
        self.ts = ts
        self.payload = payload
    }
}

struct HelloPayload: Codable {
    let deviceId: String
    let deviceName: String
    let platform: String
    let appVersion: String
    let pairToken: String?
    let deviceSecret: String?
}

struct PairOkPayload: Codable {
    let deviceId: String
    let deviceName: String
    let sessionId: String
    let heartbeatIntervalMs: Int
    let deviceSecret: String?
}

struct PingPayload: Codable {
    let seq: Int
}

struct PongPayload: Codable {
    let seq: Int
}

struct ErrorPayload: Codable {
    let code: String
    let message: String
    let fatal: Bool
}

struct UnpairPayload: Codable {
    let reason: String
}

struct PairingQRPayload: Codable {
    let v: Int
    let deviceId: String
    let deviceName: String
    let host: String
    let port: UInt16
    let certFingerprint: String
    let pairToken: String
}

// MARK: - Phase 2 Payloads

struct ClipSetPayload: Codable {
    let mimeType: String
    let text: String
    let sha256: String
    let originDeviceId: String
}

struct FileOfferPayload: Codable {
    let transferId: String
    let fileName: String
    let sizeBytes: Int64
    let mimeType: String
    let sha256: String
}

struct FileAcceptPayload: Codable {
    let transferId: String
}

struct FileRejectPayload: Codable, Error {
    let transferId: String
    let reason: String
}

struct FileCompletePayload: Codable {
    let transferId: String
    let sha256: String
    let ok: Bool
}

enum BinaryChunkCodec {
    static let headerSize = 24 // 16-byte UUID + 8-byte UInt64 big-endian offset

    static func encode(transferId: UUID, offset: UInt64, chunk: Data) -> Data {
        var data = Data(capacity: headerSize + chunk.count)
        withUnsafeBytes(of: transferId.uuid) { data.append(contentsOf: $0) }
        var beOffset = offset.bigEndian
        withUnsafeBytes(of: &beOffset) { data.append(contentsOf: $0) }
        data.append(chunk)
        return data
    }

    static func decode(_ data: Data) -> (transferId: UUID, offset: UInt64, chunk: Data)? {
        guard data.count >= headerSize else { return nil }
        let uuidBytes = data.prefix(16)
        let uuid = uuidBytes.withUnsafeBytes { ptr -> UUID in
            let raw = ptr.load(as: uuid_t.self)
            return UUID(uuid: raw)
        }
        let offset = data[16..<24].withUnsafeBytes { ptr -> UInt64 in
            var val: UInt64 = 0
            _ = withUnsafeMutableBytes(of: &val) { ptr.copyBytes(to: $0) }
            return UInt64(bigEndian: val)
        }
        let chunk = data.subdata(in: 24..<data.count)
        return (uuid, offset, chunk)
    }

    static func sanitizeFileName(_ raw: String) -> String {
        let base = URL(fileURLWithPath: raw).lastPathComponent
        let cleaned = base.replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "\\", with: "_")
        if cleaned.isEmpty || cleaned == "." || cleaned == ".." {
            return "ecosync_file_\(Int(Date().timeIntervalSince1970))"
        }
        return cleaned
    }
}
