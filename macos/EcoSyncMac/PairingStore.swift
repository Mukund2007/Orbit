import Foundation
import CryptoKit
import Security

protocol CredentialStorage: Sendable {
    func saveData(_ data: Data, forKey key: String) throws
    func loadData(forKey key: String) throws -> Data?
    func deleteData(forKey key: String) throws
}

final class KeychainCredentialStorage: CredentialStorage, @unchecked Sendable {
    private let service: String

    init(service: String = "com.ecosync.mac.credentials") {
        self.service = service
    }

    func saveData(_ data: Data, forKey key: String) throws {
        try? deleteData(forKey: key)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecValueData as String: data,
        ]
        let status = SecItemAdd(query as CFDictionary, nil)
        guard status == errSecSuccess else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(status))
        }
    }

    func loadData(forKey key: String) throws -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecReturnData as String: true,
        ]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(status))
        }
        return result as? Data
    }

    func deleteData(forKey key: String) throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
        ]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(status))
        }
    }
}

struct PairedDeviceRecord: Codable, Equatable {
    let deviceId: String
    let deviceName: String
    let deviceSecretHash: String
}

enum HelloAuthResult {
    case paired(record: PairedDeviceRecord, issuedSecret: String)
    case reconnected(record: PairedDeviceRecord)
    case rejected(code: String, message: String)
}

final class PairingStore: @unchecked Sendable {
    static let pairedRecordKey = "paired_device_record"
    static let macDeviceIdKey = "mac_device_id"

    private let lock = NSLock()
    private let storage: CredentialStorage
    private let defaults: UserDefaults
    private let pairTokenTTL: TimeInterval
    private let maxPairingFailures: Int
    private let failureCooldown: TimeInterval
    private let nowProvider: () -> Date

    private struct ActivePairingWindow {
        let token: String
        let expiresAt: Date
        var failedAttempts: Int = 0
        var lastFailureAt: Date?
    }

    private var activeWindow: ActivePairingWindow?
    private var cachedPairedDevice: PairedDeviceRecord?

    let macDeviceId: String
    var macDeviceName: String

    init(
        storage: CredentialStorage = KeychainCredentialStorage(),
        defaults: UserDefaults = .standard,
        pairTokenTTL: TimeInterval = 300.0,
        maxPairingFailures: Int = 3,
        failureCooldown: TimeInterval = 1.0,
        nowProvider: @escaping () -> Date = Date.init
    ) {
        self.storage = storage
        self.defaults = defaults
        self.pairTokenTTL = pairTokenTTL
        self.maxPairingFailures = maxPairingFailures
        self.failureCooldown = failureCooldown
        self.nowProvider = nowProvider

        if let existingId = defaults.string(forKey: Self.macDeviceIdKey), !existingId.isEmpty {
            self.macDeviceId = existingId
        } else {
            let newId = UUID().uuidString.lowercased()
            defaults.set(newId, forKey: Self.macDeviceIdKey)
            self.macDeviceId = newId
        }
        self.macDeviceName = Host.current().localizedName ?? ProcessInfo.processInfo.hostName

        if let data = try? storage.loadData(forKey: Self.pairedRecordKey),
           let record = try? JSONDecoder().decode(PairedDeviceRecord.self, from: data) {
            self.cachedPairedDevice = record
        }
    }

    var pairedDevice: PairedDeviceRecord? {
        lock.withLock { cachedPairedDevice }
    }

    var isPairingWindowOpen: Bool {
        lock.withLock {
            guard let window = activeWindow else { return false }
            if nowProvider() >= window.expiresAt {
                activeWindow = nil
                return false
            }
            return true
        }
    }

    @discardableResult
    func openPairingWindow(numeric: Bool = false) -> String {
        lock.withLock {
            let token = numeric
                ? String(format: "%08d", Int.random(in: 0..<100_000_000))
                : Self.randomHex(byteCount: 32)
            activeWindow = ActivePairingWindow(
                token: token,
                expiresAt: nowProvider().addingTimeInterval(pairTokenTTL)
            )
            EcoSyncLogger.log("Pairing", "Pairing window opened (ttl=\(Int(pairTokenTTL))s)")
            return token
        }
    }

    func closePairingWindow(reason: String = "closed") {
        lock.withLock {
            if activeWindow != nil {
                activeWindow = nil
                EcoSyncLogger.log("Pairing", "Pairing window closed (reason=\(reason))")
            }
        }
    }

    func handleHello(_ hello: HelloPayload) -> HelloAuthResult {
        lock.withLock {
            let hasToken = !(hello.pairToken?.isEmpty ?? true)
            let hasSecret = !(hello.deviceSecret?.isEmpty ?? true)

            guard hasToken != hasSecret else {
                return .rejected(code: "BAD_ENVELOPE", message: "Provide exactly one of pairToken or deviceSecret")
            }

            if let token = hello.pairToken, !token.isEmpty {
                return authenticateInitialPairLocked(hello: hello, token: token)
            } else if let secret = hello.deviceSecret, !secret.isEmpty {
                return authenticateReconnectLocked(hello: hello, secret: secret)
            }

            return .rejected(code: "BAD_ENVELOPE", message: "Missing credentials")
        }
    }

    func unpair(source: String = "other") {
        lock.withLock {
            let devicePrefix = String((cachedPairedDevice?.deviceId ?? "none").prefix(8))
            let ts = EcoSyncLogger.currentTimestamp()
            cachedPairedDevice = nil
            activeWindow = nil
            try? storage.deleteData(forKey: Self.pairedRecordKey)
            EcoSyncLogger.logPublic(
                "Pairing",
                "Cleared paired device source=\(source) deviceIdPrefix=\(devicePrefix) ts=\(ts)"
            )
        }
    }

    // MARK: - Private

    private func authenticateInitialPairLocked(hello: HelloPayload, token: String) -> HelloAuthResult {
        let now = nowProvider()
        guard var window = activeWindow else {
            return .rejected(code: "INVALID_TOKEN", message: "Pairing window is not open")
        }

        if now >= window.expiresAt {
            activeWindow = nil
            EcoSyncLogger.log("Pairing", "Rejected expired pairToken")
            return .rejected(code: "TOKEN_EXPIRED", message: "Pairing token expired")
        }

        if let lastFail = window.lastFailureAt, now.timeIntervalSince(lastFail) < failureCooldown {
            return .rejected(code: "RATE_LIMITED", message: "Too many attempts; wait before retrying")
        }

        guard Self.constantTimeEqual(token, window.token) else {
            window.failedAttempts += 1
            window.lastFailureAt = now
            if window.failedAttempts >= maxPairingFailures {
                activeWindow = nil
                EcoSyncLogger.log("Pairing", "Pairing window locked out after \(maxPairingFailures) failed attempts")
                return .rejected(code: "RATE_LIMITED", message: "Pairing window closed after \(maxPairingFailures) failed attempts")
            } else {
                activeWindow = window
                EcoSyncLogger.log("Pairing", "Invalid pairToken attempt \(window.failedAttempts)/\(maxPairingFailures)")
                return .rejected(code: "INVALID_TOKEN", message: "Invalid pairing token")
            }
        }

        // Single-use: consume token immediately
        activeWindow = nil

        let issuedSecret = Self.randomHex(byteCount: 32)
        let secretHash = Self.sha256Hex(issuedSecret)
        let previousDevice = cachedPairedDevice
        let record = PairedDeviceRecord(
            deviceId: hello.deviceId,
            deviceName: hello.deviceName,
            deviceSecretHash: secretHash
        )
        do {
            let encoded = try JSONEncoder().encode(record)
            try storage.saveData(encoded, forKey: Self.pairedRecordKey)
            cachedPairedDevice = record
        } catch {
            EcoSyncLogger.log("Pairing", "Failed to persist paired record: \(error)")
            return .rejected(code: "INTERNAL_ERROR", message: "Failed to store pairing credentials")
        }

        let ts = EcoSyncLogger.currentTimestamp()
        let newPrefix = String(record.deviceId.prefix(8))
        if let previous = previousDevice {
            let previousPrefix = String(previous.deviceId.prefix(8))
            EcoSyncLogger.logPublic(
                "Pairing",
                "Replaced paired device source=pairing_replaced deviceIdPrefix=\(previousPrefix) newDeviceIdPrefix=\(newPrefix) ts=\(ts)"
            )
        } else {
            EcoSyncLogger.logPublic(
                "Pairing",
                "Paired device source=initial_pairing deviceIdPrefix=\(newPrefix) ts=\(ts)"
            )
        }
        return .paired(record: record, issuedSecret: issuedSecret)
    }

    private func authenticateReconnectLocked(hello: HelloPayload, secret: String) -> HelloAuthResult {
        guard let paired = cachedPairedDevice else {
            return .rejected(code: "UNAUTHORIZED", message: "No paired device")
        }
        guard paired.deviceId == hello.deviceId else {
            return .rejected(code: "UNAUTHORIZED", message: "Unknown deviceId")
        }
        let candidateHash = Self.sha256Hex(secret)
        guard Self.constantTimeEqual(candidateHash, paired.deviceSecretHash) else {
            return .rejected(code: "UNAUTHORIZED", message: "Invalid deviceSecret")
        }

        // Update deviceName if changed
        if paired.deviceName != hello.deviceName {
            let updated = PairedDeviceRecord(
                deviceId: paired.deviceId,
                deviceName: hello.deviceName,
                deviceSecretHash: paired.deviceSecretHash
            )
            if let encoded = try? JSONEncoder().encode(updated) {
                try? storage.saveData(encoded, forKey: Self.pairedRecordKey)
                cachedPairedDevice = updated
            }
        }

        EcoSyncLogger.log("Pairing", "Reconnected deviceId=\(hello.deviceId)")
        return .reconnected(record: cachedPairedDevice ?? paired)
    }

    static func randomHex(byteCount: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        let status = SecRandomCopyBytes(kSecRandomDefault, byteCount, &bytes)
        precondition(status == errSecSuccess, "SecRandomCopyBytes failed: \(status)")
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    static func sha256Hex(_ string: String) -> String {
        let digest = SHA256.hash(data: Data(string.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    static func constantTimeEqual(_ lhs: String, _ rhs: String) -> Bool {
        let a = Array(lhs.utf8)
        let b = Array(rhs.utf8)
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count {
            diff |= a[i] ^ b[i]
        }
        return diff == 0
    }
}
