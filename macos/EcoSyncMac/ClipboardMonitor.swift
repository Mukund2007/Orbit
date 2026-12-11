import Foundation
import AppKit
import CryptoKit

@MainActor
final class ClipboardMonitor {
    private let selfDeviceId: String
    private var timer: Timer?
    private var lastChangeCount: Int
    private var lastSyncedHash: String?
    var isEnabled: Bool = true
    var onLocalClipboardChanged: ((ClipSetPayload) -> Void)?

    init(selfDeviceId: String) {
        self.selfDeviceId = selfDeviceId
        self.lastChangeCount = NSPasteboard.general.changeCount
    }

    func start() {
        guard timer == nil else { return }
        lastChangeCount = NSPasteboard.general.changeCount
        timer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.pollPasteboard()
            }
        }
    }

    func stop() {
        timer?.invalidate()
        timer = nil
    }

    private func pollPasteboard() {
        guard isEnabled else { return }
        let pb = NSPasteboard.general
        guard pb.changeCount != lastChangeCount else { return }
        lastChangeCount = pb.changeCount

        guard let text = pb.string(forType: .string), !text.isEmpty else { return }
        let utf8 = Data(text.utf8)
        guard utf8.count <= EcoSyncProtocol.maxClipboardBytes else {
            EcoSyncLogger.log("Clip", "Skipped clipboard text > 48 KB (\(utf8.count) bytes)")
            return
        }
        let hash = Self.sha256Hex(utf8)
        guard hash != lastSyncedHash else { return }
        lastSyncedHash = hash

        EcoSyncLogger.log("Clip", "Local clipboard changed (\(utf8.count) bytes)")
        onLocalClipboardChanged?(
            ClipSetPayload(
                mimeType: "text/plain",
                text: text,
                sha256: hash,
                originDeviceId: selfDeviceId
            )
        )
    }

    @discardableResult
    func applyRemoteClipboard(_ payload: ClipSetPayload) -> Bool {
        guard payload.originDeviceId != selfDeviceId else { return false }
        let utf8 = Data(payload.text.utf8)
        let computed = Self.sha256Hex(utf8)
        guard computed == payload.sha256, computed != lastSyncedHash else { return false }

        lastSyncedHash = computed
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(payload.text, forType: .string)
        lastChangeCount = pb.changeCount
        EcoSyncLogger.log("Clip", "Applied remote clipboard (\(utf8.count) bytes)")
        return true
    }

    nonisolated static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
}
