import Foundation
import Observation
import AppKit
import UniformTypeIdentifiers

@Observable
@MainActor
final class AppState {
    var isConnected: Bool = false
    var connectedDeviceName: String?
    var pairedDeviceName: String?
    var boundPort: UInt16 = 0
    var startupError: String?

    var isListenerReady: Bool { boundPort > 0 }

    var qrImage: NSImage?
    var pairingHost: String?
    var pairingSecondsRemaining: Int = 0
    var isPairWindowOpen: Bool = false
    var recentEvents: [EcoSyncLogEntry] = []

    var autoSyncClipboard: Bool = false {
        didSet { clipboardMonitor?.isEnabled = autoSyncClipboard }
    }
    var transferProgress: FileTransferProgress?
    var lastReceivedFileName: String?

    private var server: EcoSyncServer?
    private var pairingStore: PairingStore?
    private var clipboardMonitor: ClipboardMonitor?
    private var fileTransferManager: FileTransferManager?
    private var certFingerprint: String = ""
    private var countdownTimer: Timer?

    init() {
        EcoSyncLogger.onNewEntry = { [weak self] in
            Task { @MainActor [weak self] in
                self?.recentEvents = EcoSyncLogger.recentEvents()
            }
        }
    }

    func startServerIfNeeded() {
        guard server == nil else { return }
        do {
            let bundle = try CertManager.loadOrCreateIdentity(reset: false)
            certFingerprint = bundle.fingerprint

            let store = PairingStore()
            self.pairingStore = store
            self.pairedDeviceName = store.pairedDevice?.deviceName

            let ftm = FileTransferManager()
            ftm.onProgress = { [weak self] progress in
                Task { @MainActor [weak self] in
                    self?.transferProgress = progress
                }
            }
            ftm.onFileReceived = { [weak self] url in
                Task { @MainActor [weak self] in
                    self?.lastReceivedFileName = url.lastPathComponent
                }
            }
            self.fileTransferManager = ftm

            let clip = ClipboardMonitor(selfDeviceId: store.macDeviceId)
            clip.isEnabled = autoSyncClipboard
            self.clipboardMonitor = clip

            let srv = EcoSyncServer(
                identity: bundle.identity,
                fingerprint: bundle.fingerprint,
                pairingStore: store,
                fileTransferManager: ftm
            )
            clip.onLocalClipboardChanged = { [weak srv] payload in
                srv?.sendClip(payload)
            }
            srv.onClipReceived = { [weak clip] payload in
                Task { @MainActor in
                    _ = clip?.applyRemoteClipboard(payload)
                }
            }
            srv.onConnectionStateChange = { [weak self] connected, deviceName in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.isConnected = connected
                    self.connectedDeviceName = deviceName
                    self.pairedDeviceName = self.pairingStore?.pairedDevice?.deviceName
                    if connected {
                        self.clipboardMonitor?.start()
                        if self.isPairWindowOpen {
                            self.endPairingSession(reason: "paired")
                        }
                    } else {
                        self.clipboardMonitor?.stop()
                    }
                }
            }
            srv.onBoundPortChange = { [weak self] port in
                Task { @MainActor [weak self] in
                    self?.boundPort = port
                }
            }
            try srv.start()
            self.server = srv
            self.boundPort = srv.boundPort
            self.recentEvents = EcoSyncLogger.recentEvents()
        } catch {
            self.startupError = error.localizedDescription
            EcoSyncLogger.log("App", "Failed to start server: \(error)")
        }
    }

    func beginPairingSession() {
        guard let store = pairingStore, let server else { return }
        let actualPort = server.boundPort
        guard actualPort > 0 else {
            EcoSyncLogger.log("Pairing", "Cannot open pairing session: listener not ready (port=0)")
            qrImage = nil
            boundPort = 0
            return
        }
        isPairWindowOpen = true
        let token = store.openPairingWindow()
        let host = QRCodeGenerator.primaryWiFiIPv4() ?? "127.0.0.1"
        pairingHost = host
        boundPort = actualPort

        let payload = PairingQRPayload(
            v: EcoSyncProtocol.version,
            deviceId: store.macDeviceId,
            deviceName: store.macDeviceName,
            host: host,
            port: actualPort,
            certFingerprint: certFingerprint,
            pairToken: token
        )
        if let json = try? QRCodeGenerator.encodePayload(payload) {
            qrImage = QRCodeGenerator.generateNSImage(from: json)
        }
        pairingSecondsRemaining = 300
        startCountdown()
    }

    func endPairingSession(reason: String = "window_closed") {
        countdownTimer?.invalidate()
        countdownTimer = nil
        isPairWindowOpen = false
        qrImage = nil
        pairingSecondsRemaining = 0
        pairingStore?.closePairingWindow(reason: reason)
    }

    func unpair() {
        clipboardMonitor?.stop()
        server?.unpairConnectedClient()
        isConnected = false
        connectedDeviceName = nil
        pairedDeviceName = nil
        transferProgress = nil
    }

    func pickAndSendFile() {
        guard isConnected, let server else { return }
        NSApplication.shared.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        panel.prompt = "Send to Android"
        if panel.runModal() == .OK, let url = panel.url {
            do {
                try server.sendFile(url: url)
            } catch {
                EcoSyncLogger.log("File", "Failed to prepare file: \(error.localizedDescription)")
            }
        }
    }

    private func startCountdown() {
        countdownTimer?.invalidate()
        countdownTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.isPairWindowOpen else { return }
                if self.pairingSecondsRemaining > 1 && (self.pairingStore?.isPairingWindowOpen ?? false) {
                    self.pairingSecondsRemaining -= 1
                } else {
                    self.endPairingSession(reason: "expired_or_locked")
                }
            }
        }
    }
}
