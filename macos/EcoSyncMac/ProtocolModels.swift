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
    case notifPost = "notif_post"
    case notifDismiss = "notif_dismiss"
    case notifReply = "notif_reply"
    case notifReplyResult = "notif_reply_result"
    case callAction = "call_action"
    case callActionResult = "call_action_result"
    case deviceState = "device_state"
    case deviceControl = "device_control"
    case deviceControlResult = "device_control_result"
    case wallpaperSync = "wallpaper_sync"
    case appsList = "apps_list"
    case launchApp = "launch_app"
    case launchAppResult = "launch_app_result"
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

// MARK: - Phase 3 Payloads (Notifications & Call Control)

struct NotifPostPayload: Codable, Identifiable, Equatable {
    let notifId: String
    let packageName: String
    let appName: String
    let title: String
    let text: String
    let timestampMs: Int64
    let canReply: Bool
    let replyLabel: String?
    let isCall: Bool
    let callState: String?
    let callConnectedAtMs: Int64?
    let callElapsedMs: Int64?

    var id: String { notifId }

    init(
        notifId: String,
        packageName: String,
        appName: String,
        title: String,
        text: String,
        timestampMs: Int64,
        canReply: Bool,
        replyLabel: String?,
        isCall: Bool,
        callState: String? = nil,
        callConnectedAtMs: Int64? = nil,
        callElapsedMs: Int64? = nil
    ) {
        self.notifId = notifId
        self.packageName = packageName
        self.appName = appName
        self.title = title
        self.text = text
        self.timestampMs = timestampMs
        self.canReply = canReply
        self.replyLabel = replyLabel
        self.isCall = isCall
        self.callState = callState
        self.callConnectedAtMs = callConnectedAtMs
        self.callElapsedMs = callElapsedMs
    }
}

struct NotifDismissPayload: Codable, Equatable {
    let notifId: String
}

struct NotifReplyPayload: Codable, Equatable {
    let notifId: String
    let replyText: String
}

struct NotifReplyResultPayload: Codable, Equatable {
    let notifId: String
    let ok: Bool
    let error: String?
}

struct CallActionPayload: Codable, Equatable {
    let notifId: String
    let action: String // "answer" | "decline" | "end"
}

struct CallActionResultPayload: Codable, Equatable {
    let notifId: String
    let action: String
    let ok: Bool
    let error: String?
}

// MARK: - Phase 4 Payloads (Sound & Brightness Controls)

struct DeviceStatePayload: Codable, Equatable {
    var nearbyName: String?
    let volume: Double
    let muted: Bool
    let brightness: Double?
    let ringerMode: String?
    let batteryPercent: Int?
    let isCharging: Bool?

    init(
        volume: Double,
        muted: Bool,
        brightness: Double?,
        ringerMode: String?,
        batteryPercent: Int? = nil,
        isCharging: Bool? = nil
    ) {
        self.volume = volume
        self.muted = muted
        self.brightness = brightness
        self.ringerMode = ringerMode
        self.batteryPercent = batteryPercent
        self.isCharging = isCharging
    }
}

struct DeviceControlPayload: Codable, Equatable {
    let target: String // "volume" | "mute" | "brightness" | "ringer_mode"
    let value: Double?
    let boolValue: Bool?
    let stringValue: String?

    init(target: String, value: Double? = nil, boolValue: Bool? = nil, stringValue: String? = nil) {
        self.target = target
        self.value = value
        self.boolValue = boolValue
        self.stringValue = stringValue
    }
}

struct DeviceControlResultPayload: Codable, Equatable {
    let target: String
    let ok: Bool
    let error: String?
}

struct WallpaperSyncPayload: Codable, Equatable {
    let imageBase64: String
    let sha256: String
    var source: String? = nil

    var verifiedImageData: Data? {
        guard let bytes = Data(base64Encoded: imageBase64), !bytes.isEmpty,
              ClipboardMonitor.sha256Hex(bytes) == sha256.lowercased() else { return nil }
        return bytes
    }
}

struct PhoneAppInfoPayload: Codable, Equatable, Identifiable {
    let packageName: String
    let appName: String
    let iconBase64: String

    var id: String { packageName }
}

struct AppsListPayload: Codable, Equatable {
    let replace: Bool
    let apps: [PhoneAppInfoPayload]
}

struct LaunchAppPayload: Codable, Equatable {
    let packageName: String
}

struct LaunchAppResultPayload: Codable, Equatable {
    let packageName: String
    let ok: Bool
    let error: String?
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

    static func sanitizeFileName(_ raw: String, maxLength: Int = 128) -> String {
        let base = URL(fileURLWithPath: raw).lastPathComponent
        let noSeparators = base
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "\\", with: "_")
        let noControlScalars = noSeparators.unicodeScalars.filter { scalar in
            scalar.value >= 0x20 && scalar.value != 0x7F
        }
        var cleaned = String(String.UnicodeScalarView(noControlScalars))
        while cleaned.hasPrefix(".") {
            cleaned.removeFirst()
        }
        cleaned = cleaned.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleaned.isEmpty {
            return "ecosync_file_\(Int(Date().timeIntervalSince1970))"
        }
        if cleaned.count > maxLength {
            let ext = (cleaned as NSString).pathExtension
            if !ext.isEmpty && ext.count < maxLength - 2 {
                let stemMax = maxLength - ext.count - 1
                let stem = String((cleaned as NSString).deletingPathExtension.prefix(stemMax))
                return "\(stem).\(ext)"
            }
            return String(cleaned.prefix(maxLength))
        }
        return cleaned
    }
}
