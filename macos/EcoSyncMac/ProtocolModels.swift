import Foundation

enum EcoSyncProtocol {
    static let version = 1
    static let bonjourServiceType = "_ecosync._tcp"
    static let preferredPort: UInt16 = 8765
    static let heartbeatIntervalMs = 15_000
    static let serverIdleTimeoutSeconds: TimeInterval = 35.0
}

enum MessageType: String, Codable {
    case hello
    case pairOk = "pair_ok"
    case ping
    case pong
    case error
    case unpair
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
