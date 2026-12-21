import Foundation
import Network
import Observation
import AppKit
import UniformTypeIdentifiers

struct PhoneAppItem: Identifiable {
    let packageName: String
    let appName: String
    let icon: NSImage?
    var id: String { packageName }
}

@Observable
@MainActor
final class AppState {
    var isConnected: Bool = false
    var nearbyPhones: [String: NWEndpoint] = [:]
    var nearbyMessage: String?
    var nearbyError: String?
    var connectedNearbyName: String?
    @ObservationIgnored private var phoneBrowser: NWBrowser?
    @ObservationIgnored private var hintConnection: NWConnection?

    func scanNearbyPhones() {
        phoneBrowser?.cancel()
        nearbyError = nil
        nearbyPhones = [:]
        nearbyMessage = nil
        let browser = NWBrowser(for: .bonjourWithTXTRecord(type: "_ecosync._tcp", domain: nil), using: .tcp)
        phoneBrowser = browser
        browser.stateUpdateHandler = { [weak self, weak browser] state in
            Task { @MainActor in
                guard let self, let browser, self.phoneBrowser === browser else { return }
                switch state {
                case .failed(let error), .waiting(let error):
                    EcoSyncLogger.logPublic("Nearby", "Browse unavailable: \(error)")
                    self.nearbyError = "Check Local Network access and Wi-Fi, then rescan."
                case .ready:
                    self.nearbyError = nil
                default: break
                }
            }
        }
        browser.browseResultsChangedHandler = { [weak self, weak browser] results, _ in
            Task { @MainActor in
                guard let self, let browser, self.phoneBrowser === browser else { return }
                let phones = results.filter { result in
                    guard case let .bonjour(txt) = result.metadata else { return false }
                    return txt.dictionary["role"] == "phone"
                }
                self.nearbyPhones = Self.phoneEndpoints(phones.map(\.endpoint))
                self.logNearbyStatus()
            }
        }
        browser.start(queue: .main)
    }

    nonisolated static func phoneEndpoints(_ endpoints: [NWEndpoint]) -> [String: NWEndpoint] {
        var phones: [String: NWEndpoint] = [:]
        for endpoint in endpoints {
            guard case let .service(name, type, _, _) = endpoint,
                  type.trimmingCharacters(in: CharacterSet(charactersIn: ".")) == "_ecosync._tcp",
                  !name.isEmpty else { continue }
            phones[name] = endpoint
        }
        return phones
    }

    private func logNearbyStatus() {
        let match = isConnected && connectedNearbyName.map { nearbyPhones[$0] != nil } == true
        EcoSyncLogger.logPublic("Nearby", "phones=\(nearbyPhones.count) connectedMatch=\(match)")
    }

    func requestReconnect(_ name: String) {
        guard !isConnected, let store = pairingStore, store.pairedDevice != nil,
              let endpoint = nearbyPhones[name] else { return }
        hintConnection?.cancel()
        let connection = NWConnection(to: endpoint, using: .tcp)
        hintConnection = connection
        nearbyMessage = "Requesting reconnect…"
        connection.start(queue: .main)
        connection.send(content: Data("EcoSync/1 reconnect \(store.macDeviceId)\n".utf8),
                        completion: .contentProcessed { [weak self, weak connection] error in
            Task { @MainActor in
                guard let self, let connection, self.hintConnection === connection else { return }
                connection.cancel()
                self.nearbyMessage = self.isConnected ? nil : (error == nil ? "Waiting for the paired phone…" : "Couldn’t reach phone.")
            }
        })
        Task { @MainActor [weak self, weak connection] in
            try? await Task.sleep(for: .seconds(8))
            guard let self, let connection, self.hintConnection === connection else { return }
            connection.cancel()
            self.hintConnection = nil
            self.nearbyMessage = nil
        }
    }

    var connectedDeviceName: String?
    var pairedDeviceName: String?
    var boundPort: UInt16 = 0
    var startupError: String?

    var isListenerReady: Bool { boundPort > 0 }

    var pairingCode: String?
    var pairingIdentity: String { String(certFingerprint.replacingOccurrences(of: ":", with: "").prefix(12)) }
    var pairingHost: String?
    var pairingSecondsRemaining: Int = 0
    var isPairWindowOpen: Bool = false
    var recentEvents: [EcoSyncLogEntry] = []

    private enum DefaultsKey {
        static let autoSyncClipboard = "ecosync.autoSyncClipboard"
        static let mirrorNotifications = "ecosync.mirrorNotifications"
        static let customPhoneName = "ecosync.customPhoneName"
        static let customMacName = "ecosync.customMacName"
        static let preferredPort = "ecosync.preferredPort"
        static let connectionMode = "ecosync.connectionMode"
        static let networkAdapter = "ecosync.networkAdapter"
        static let autoConnectWifi = "ecosync.autoConnectWifi"
        static let autoSwitchNearby = "ecosync.autoSwitchNearby"
        static let fallbackMdns = "ecosync.fallbackMdns"
        static let suppressFailedMessages = "ecosync.suppressFailedMessages"
        static let autoOpenSharedLinks = "ecosync.autoOpenSharedLinks"
        static let syncBatteryAndSound = "ecosync.syncBatteryAndSound"
        static let syncPhoneWallpaper = "ecosync.syncPhoneWallpaper"
        static let syncNotifDismissals = "ecosync.syncNotifDismissals"
        static let openAppOnNotifClick = "ecosync.openAppOnNotifClick"
        static let systemNotifMode = "ecosync.systemNotifMode"
        static let hideMessageContent = "ecosync.hideMessageContent"
        static let showCallerIdentity = "ecosync.showCallerIdentity"
        static let callAlertMode = "ecosync.callAlertMode"
        static let ringForCalls = "ecosync.ringForCalls"
        static let callRingtone = "ecosync.callRingtone"
        static let playNotificationSound = "ecosync.playNotificationSound"
        static let notificationSound = "ecosync.notificationSound"
        static let mutedNotifPackages = "ecosync.mutedNotifPackages"
    }

    var syncNotifDismissals: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.syncNotifDismissals) as? Bool) ?? true {
        didSet {
            UserDefaults.standard.set(syncNotifDismissals, forKey: DefaultsKey.syncNotifDismissals)
            notificationBridge?.syncDismissals = syncNotifDismissals
        }
    }

    var openAppOnNotifClick: Bool = UserDefaults.standard.bool(forKey: DefaultsKey.openAppOnNotifClick) {
        didSet { UserDefaults.standard.set(openAppOnNotifClick, forKey: DefaultsKey.openAppOnNotifClick) }
    }

    var systemNotifMode: String = UserDefaults.standard.string(forKey: DefaultsKey.systemNotifMode) ?? "default" {
        didSet {
            UserDefaults.standard.set(systemNotifMode, forKey: DefaultsKey.systemNotifMode)
            syncNotificationPresentationFlags()
        }
    }

    var hideMessageContent: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.hideMessageContent) as? Bool) ?? true {
        didSet {
            UserDefaults.standard.set(hideMessageContent, forKey: DefaultsKey.hideMessageContent)
            notificationBridge?.hideMessageContent = hideMessageContent
        }
    }

    var showCallerIdentity: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.showCallerIdentity) as? Bool) ?? true {
        didSet {
            UserDefaults.standard.set(showCallerIdentity, forKey: DefaultsKey.showCallerIdentity)
            notificationBridge?.showCallerIdentity = showCallerIdentity
        }
    }

    var callAlertMode: String = UserDefaults.standard.string(forKey: DefaultsKey.callAlertMode) ?? "popup" {
        didSet {
            UserDefaults.standard.set(callAlertMode, forKey: DefaultsKey.callAlertMode)
            syncNotificationPresentationFlags()
            soundAlerts.syncCallRingState(
                callState: notificationBridge?.activeCall?.callState,
                ringEnabled: ringForCalls,
                callAlertMode: callAlertMode
            )
        }
    }

    var ringForCalls: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.ringForCalls) as? Bool) ?? true {
        didSet {
            UserDefaults.standard.set(ringForCalls, forKey: DefaultsKey.ringForCalls)
            soundAlerts.syncCallRingState(
                callState: notificationBridge?.activeCall?.callState,
                ringEnabled: ringForCalls,
                callAlertMode: callAlertMode
            )
        }
    }

    var playNotificationSound: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.playNotificationSound) as? Bool) ?? true {
        didSet { UserDefaults.standard.set(playNotificationSound, forKey: DefaultsKey.playNotificationSound) }
    }

    var callRingtone: String = UserDefaults.standard.string(forKey: DefaultsKey.callRingtone) ?? SoundCatalog.defaultSelectionId {
        didSet {
            UserDefaults.standard.set(callRingtone, forKey: DefaultsKey.callRingtone)
            soundAlerts.selectedRingtonePath = callRingtone
        }
    }

    var notificationSound: String = UserDefaults.standard.string(forKey: DefaultsKey.notificationSound) ?? SoundCatalog.defaultSelectionId {
        didSet {
            UserDefaults.standard.set(notificationSound, forKey: DefaultsKey.notificationSound)
            soundAlerts.selectedNotificationSoundPath = notificationSound
        }
    }

    var mutedNotifPackages: Set<String> = Set(UserDefaults.standard.stringArray(forKey: DefaultsKey.mutedNotifPackages) ?? []) {
        didSet {
            UserDefaults.standard.set(Array(mutedNotifPackages), forKey: DefaultsKey.mutedNotifPackages)
            notificationBridge?.mutedPackages = mutedNotifPackages
        }
    }

    var fallbackMdns: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.fallbackMdns) as? Bool) ?? true {
        didSet { UserDefaults.standard.set(fallbackMdns, forKey: DefaultsKey.fallbackMdns) }
    }

    var suppressFailedMessages: Bool = UserDefaults.standard.bool(forKey: DefaultsKey.suppressFailedMessages) {
        didSet { UserDefaults.standard.set(suppressFailedMessages, forKey: DefaultsKey.suppressFailedMessages) }
    }

    var autoOpenSharedLinks: Bool = UserDefaults.standard.bool(forKey: DefaultsKey.autoOpenSharedLinks) {
        didSet { UserDefaults.standard.set(autoOpenSharedLinks, forKey: DefaultsKey.autoOpenSharedLinks) }
    }

    var syncBatteryAndSound: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.syncBatteryAndSound) as? Bool) ?? true {
        didSet { UserDefaults.standard.set(syncBatteryAndSound, forKey: DefaultsKey.syncBatteryAndSound) }
    }

    var syncPhoneWallpaper: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.syncPhoneWallpaper) as? Bool) ?? true {
        didSet { UserDefaults.standard.set(syncPhoneWallpaper, forKey: DefaultsKey.syncPhoneWallpaper) }
    }

    var connectionMode: String = UserDefaults.standard.string(forKey: DefaultsKey.connectionMode) ?? "network" {
        didSet { UserDefaults.standard.set(connectionMode, forKey: DefaultsKey.connectionMode) }
    }

    var networkAdapter: String = UserDefaults.standard.string(forKey: DefaultsKey.networkAdapter) ?? "auto" {
        didSet { UserDefaults.standard.set(networkAdapter, forKey: DefaultsKey.networkAdapter) }
    }

    var autoConnectWifi: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.autoConnectWifi) as? Bool) ?? true {
        didSet { UserDefaults.standard.set(autoConnectWifi, forKey: DefaultsKey.autoConnectWifi) }
    }

    var autoSwitchNearby: Bool = (UserDefaults.standard.object(forKey: DefaultsKey.autoSwitchNearby) as? Bool) ?? true {
        didSet { UserDefaults.standard.set(autoSwitchNearby, forKey: DefaultsKey.autoSwitchNearby) }
    }

    var customMacName: String = UserDefaults.standard.string(forKey: DefaultsKey.customMacName) ?? "" {
        didSet {
            UserDefaults.standard.set(customMacName, forKey: DefaultsKey.customMacName)
        }
    }

    var preferredServerPort: UInt16 = {
        let saved = UserDefaults.standard.integer(forKey: DefaultsKey.preferredPort)
        return (saved > 0 && saved <= 65535) ? UInt16(saved) : EcoSyncProtocol.preferredPort
    }() {
        didSet {
            UserDefaults.standard.set(Int(preferredServerPort), forKey: DefaultsKey.preferredPort)
        }
    }

    var displayMacName: String {
        let trimmed = customMacName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        return Host.current().localizedName ?? ProcessInfo.processInfo.hostName
    }

    var customPhoneName: String = UserDefaults.standard.string(forKey: DefaultsKey.customPhoneName) ?? "" {
        didSet {
            UserDefaults.standard.set(customPhoneName, forKey: DefaultsKey.customPhoneName)
        }
    }

    var displayPhoneName: String {
        let trimmed = customPhoneName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        return connectedDeviceName ?? pairedDeviceName ?? "No Device Paired"
    }

    var autoSyncClipboard: Bool = UserDefaults.standard.bool(forKey: DefaultsKey.autoSyncClipboard) {
        didSet {
            UserDefaults.standard.set(autoSyncClipboard, forKey: DefaultsKey.autoSyncClipboard)
            clipboardMonitor?.isEnabled = autoSyncClipboard
        }
    }
    var mirrorNotifications: Bool = UserDefaults.standard.bool(forKey: DefaultsKey.mirrorNotifications) {
        didSet {
            UserDefaults.standard.set(mirrorNotifications, forKey: DefaultsKey.mirrorNotifications)
            notificationBridge?.isEnabled = mirrorNotifications
            if mirrorNotifications {
                notificationBridge?.requestPermission()
            } else {
                soundAlerts.stopRing()
                floatingPopup.hide()
            }
        }
    }

    var transferProgress: FileTransferProgress?
    var lastReceivedFileName: String?
    var recentTransferBanner: RecentTransferBanner?
    var mirroredNotifications: [NotifPostPayload] = []
    var notificationHistory: [MirroredHistoryItem] = []
    var activeCall: NotifPostPayload?
    var callStatusMessage: String?
    var phoneVolume: Double = 0.5
    var phoneMuted: Bool = false
    var phoneRingerMode: String = "normal"
    var phoneBatteryPercent: Int?
    var phoneIsCharging: Bool = false
    var phoneWallpaperImage: NSImage?
    var wallpaperSource: String?
    var phoneApps: [PhoneAppItem] = []
    var launchAppError: String?
    var hasPhoneDeviceState: Bool = false
    var phoneControlError: String?
    var isTestRinging: Bool = false
    var macAudioWarning: String?

    private var server: EcoSyncServer?
    private var pairingStore: PairingStore?
    private var clipboardMonitor: ClipboardMonitor?
    private var fileTransferManager: FileTransferManager?
    private var notificationBridge: NotificationBridge?
    private let deviceController = MacSystemDeviceController()
    private let floatingPopup = FloatingPopupController()
    private let soundAlerts: SoundAlertController
    let availableRingtones: [SystemSoundOption]
    let availableSystemSounds: [SystemSoundOption]
    private var certFingerprint: String = ""
    private var countdownTimer: Timer?
    private var batteryRefreshTimer: Timer?
    private var transferBannerDismissTask: Task<Void, Never>?

    struct RecentTransferBanner: Equatable {
        let id: UUID
        let fileName: String
        let isOutbound: Bool
        let fileURL: URL?
    }

    init() {
        let discovered = SoundCatalog.discoverRingtones()
        self.availableRingtones = discovered.ringtones
        self.availableSystemSounds = discovered.systemSounds
        let preferredDefault = SoundCatalog.preferredDefaultRingtonePath(
            ringtones: discovered.ringtones,
            systemSounds: discovered.systemSounds
        )
        let ringDefaults = (preferredDefault == SoundCatalog.defaultSelectionId)
            ? SoundAlertController.defaultRingCandidates
            : [preferredDefault] + SoundAlertController.defaultRingCandidates.filter { $0 != preferredDefault }
        self.soundAlerts = SoundAlertController(ringCandidates: ringDefaults)

        EcoSyncLogger.logPublic("App", "EcoSyncMac startup version=\(BuildInfo.version) sha=\(BuildInfo.gitSha)")
        EcoSyncLogger.logPublic("Sound", "Discovered ringtones=\(discovered.ringtones.count) systemSounds=\(discovered.systemSounds.count)")
        let validRingtonePaths = Set((discovered.ringtones + discovered.systemSounds).map(\.path))
        if self.callRingtone != SoundCatalog.defaultSelectionId && !validRingtonePaths.contains(self.callRingtone) {
            self.callRingtone = SoundCatalog.defaultSelectionId
        }
        let validNotifPaths = Set(discovered.systemSounds.map(\.path))
        if self.notificationSound != SoundCatalog.defaultSelectionId && !validNotifPaths.contains(self.notificationSound) {
            self.notificationSound = SoundCatalog.defaultSelectionId
        }
        self.soundAlerts.selectedRingtonePath = self.callRingtone
        self.soundAlerts.selectedNotificationSoundPath = self.notificationSound
        self.phoneWallpaperImage = Self.loadSavedWallpaper()
        self.soundAlerts.onStateChange = { [weak self] in
            self?.isTestRinging = self?.soundAlerts.isTestRinging ?? false
        }
        self.refreshMacAudioWarning()
        EcoSyncLogger.onNewEntry = { [weak self] in
            Task { @MainActor [weak self] in
                self?.recentEvents = EcoSyncLogger.recentEvents()
            }
        }
    }

    func startServerIfNeeded() {
        guard server == nil else { return }
        if phoneBrowser == nil { scanNearbyPhones() }
        do {
            let bundle = try CertManager.loadOrCreateIdentity(reset: false)
            certFingerprint = bundle.fingerprint

            let store = PairingStore()
            if !customMacName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                store.macDeviceName = displayMacName
            }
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
                    self?.handleFileTransferCompleted(
                        fileName: url.lastPathComponent,
                        isOutbound: false,
                        fileURL: url
                    )
                }
            }
            ftm.onFileSent = { [weak self] fileName in
                Task { @MainActor [weak self] in
                    self?.handleFileTransferCompleted(
                        fileName: fileName,
                        isOutbound: true,
                        fileURL: nil
                    )
                }
            }
            self.fileTransferManager = ftm

            let clip = ClipboardMonitor(selfDeviceId: store.macDeviceId)
            clip.isEnabled = autoSyncClipboard
            self.clipboardMonitor = clip

            let systemCenter = SystemNotificationCenter()
            let notifBridge = NotificationBridge(presenter: systemCenter)
            notifBridge.isEnabled = mirrorNotifications
            notifBridge.syncDismissals = syncNotifDismissals
            notifBridge.mutedPackages = mutedNotifPackages
            notifBridge.hideMessageContent = hideMessageContent
            notifBridge.showCallerIdentity = showCallerIdentity
            self.notificationBridge = notifBridge
            syncNotificationPresentationFlags()

            var serverConfig = EcoSyncServer.Configuration()
            serverConfig.preferredPort = preferredServerPort
            let srv = EcoSyncServer(
                identity: bundle.identity,
                fingerprint: bundle.fingerprint,
                pairingStore: store,
                fileTransferManager: ftm,
                config: serverConfig
            )

            systemCenter.onReply = { [weak notifBridge] notifId, replyText in
                notifBridge?.sendReply(notifId: notifId, replyText: replyText)
            }
            systemCenter.onDismiss = { [weak notifBridge] notifId in
                notifBridge?.dismissFromMac(notifId: notifId)
            }
            systemCenter.onCallAction = { [weak notifBridge] notifId, action in
                notifBridge?.sendCallAction(notifId: notifId, action: action)
            }

            notifBridge.onSendReply = { [weak srv] payload in
                srv?.sendNotifReply(payload)
            }
            notifBridge.onSendDismiss = { [weak srv] payload in
                srv?.sendNotifDismiss(payload)
            }
            notifBridge.onSendCallAction = { [weak srv] payload in
                srv?.sendCallAction(payload)
            }
            notifBridge.onUpdate = { [weak self, weak notifBridge] in
                guard let self, let notifBridge else { return }
                self.mirroredNotifications = notifBridge.activeNotifications
                self.notificationHistory = notifBridge.history
                self.activeCall = notifBridge.activeCall
                self.callStatusMessage = notifBridge.callStatusMessage
            }

            clip.onLocalClipboardChanged = { [weak srv] payload in
                srv?.sendClip(payload)
            }
            srv.onClipReceived = { [weak self, weak clip] payload in
                Task { @MainActor in
                    let applied = clip?.applyRemoteClipboard(payload) ?? false
                    if applied, let self, self.autoOpenSharedLinks,
                       let url = SharedLinkValidator.validatedHttpUrl(from: payload.text) {
                        NSWorkspace.shared.open(url)
                    }
                }
            }
            srv.onNotifPost = { [weak self, weak notifBridge] payload in
                Task { @MainActor in
                    guard let self, let notifBridge, notifBridge.isEnabled else { return }
                    if !payload.isCall && self.mutedNotifPackages.contains(payload.packageName) {
                        return
                    }
                    notifBridge.handleInboundPost(payload)
                    if payload.isCall {
                        if let call = notifBridge.activeCall {
                            if NotificationPresentationPolicy.decideCall(callAlertMode: self.callAlertMode, callState: call.callState).showFloatingHud {
                                self.floatingPopup.showCall(
                                    call,
                                    statusMessage: notifBridge.callStatusMessage,
                                    showCallerIdentity: self.showCallerIdentity
                                ) { action in
                                    self.sendCallAction(notifId: call.notifId, action: action)
                                }
                            }
                            self.soundAlerts.syncCallRingState(
                                callState: call.callState,
                                ringEnabled: self.ringForCalls,
                                callAlertMode: self.callAlertMode
                            )
                        } else {
                            self.floatingPopup.hide()
                            self.soundAlerts.stopRing()
                        }
                    } else if NotificationPresentationPolicy.decideNonCall(systemNotifMode: self.systemNotifMode).showFloatingHud {
                        let popupPayload = notifBridge.displayPayload(for: payload)
                        self.floatingPopup.showNotification(
                            popupPayload,
                            onReply: { replyText in
                                notifBridge.sendReply(notifId: payload.notifId, replyText: replyText)
                            },
                            onDismiss: {
                                notifBridge.dismissFromMac(notifId: payload.notifId)
                            }
                        )
                        self.soundAlerts.playNotificationSound(
                            enabled: self.playNotificationSound,
                            isMutedPackage: self.mutedNotifPackages.contains(payload.packageName),
                            showFloatingHud: true
                        )
                    }
                }
            }
            srv.onNotifDismiss = { [weak self, weak notifBridge] payload in
                Task { @MainActor in
                    guard let self, let notifBridge else { return }
                    if self.activeCall?.notifId == payload.notifId {
                        self.floatingPopup.hide()
                        self.soundAlerts.stopRing()
                    }
                    notifBridge.handleInboundDismiss(payload)
                }
            }
            srv.onNotifReplyResult = { result in
                EcoSyncLogger.log("Notif", "Reply result ok=\(result.ok) err=\(result.error ?? "none")")
            }
            srv.onCallActionResult = { [weak self, weak notifBridge] result in
                Task { @MainActor in
                    guard let self, let notifBridge else { return }
                    notifBridge.handleCallActionResult(result)
                    if result.ok && (result.action == "decline" || result.action == "end") {
                        Task { @MainActor [weak self, weak notifBridge] in
                            try? await Task.sleep(nanoseconds: 2_500_000_000)
                            guard let self, let notifBridge else { return }
                            if notifBridge.activeCall?.notifId == result.notifId && notifBridge.activeCall?.callState == "ending" {
                                self.floatingPopup.hide()
                                notifBridge.finalizePendingEndIfNeeded(notifId: result.notifId)
                            }
                        }
                    } else if !result.ok, let current = notifBridge.activeCall {
                        self.floatingPopup.showCall(
                            current,
                            statusMessage: notifBridge.callStatusMessage,
                            showCallerIdentity: self.showCallerIdentity
                        ) { nextAction in
                            self.sendCallAction(notifId: current.notifId, action: nextAction)
                        }
                    }
                    self.soundAlerts.syncCallRingState(
                        callState: notifBridge.activeCall?.callState,
                        ringEnabled: self.ringForCalls,
                        callAlertMode: self.callAlertMode
                    )
                }
            }
            srv.onDeviceState = { [weak self] state in
                Task { @MainActor in
                    guard let self else { return }
                    if self.connectedNearbyName != state.nearbyName {
                        self.connectedNearbyName = state.nearbyName
                        self.logNearbyStatus()
                    }
                    self.phoneVolume = state.volume
                    self.phoneMuted = state.muted
                    if let ringer = state.ringerMode {
                        self.phoneRingerMode = ringer
                    }
                    if let pct = state.batteryPercent {
                        self.phoneBatteryPercent = pct
                    }
                    if let charging = state.isCharging {
                        self.phoneIsCharging = charging
                    }
                    self.hasPhoneDeviceState = true
                    self.phoneControlError = nil
                }
            }
            srv.onDeviceControl = { [weak self, weak srv] control in
                Task { @MainActor in
                    guard let self, let srv else { return }
                    let (updated, err) = self.deviceController.applyControl(control)
                    self.refreshMacAudioWarning()
                    srv.sendDeviceState(updated)
                    if let err {
                        srv.sendDeviceControlResult(DeviceControlResultPayload(target: control.target, ok: false, error: err))
                    }
                }
            }
            srv.onDeviceControlResult = { [weak self] res in
                Task { @MainActor in
                    self?.phoneControlError = res.ok ? nil : (res.error ?? "Phone control failed")
                }
            }
            srv.onWallpaperSync = { [weak self] payload in
                Task { @MainActor in
                    self?.applyPhoneWallpaper(payload)
                }
            }
            srv.onAppsList = { [weak self] payload in
                Task { @MainActor in
                    self?.applyAppsList(payload)
                }
            }
            srv.onLaunchAppResult = { [weak self] res in
                Task { @MainActor in
                    self?.launchAppError = res.ok ? nil : (res.error ?? "Failed to launch \(res.packageName)")
                }
            }

            srv.onConnectionStateChange = { [weak self] connected, deviceName in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.isConnected = connected
                    if connected { self.nearbyMessage = nil } else { self.connectedNearbyName = nil }
                    self.connectedDeviceName = deviceName
                    self.pairedDeviceName = self.pairingStore?.pairedDevice?.deviceName
                    if connected {
                        self.clipboardMonitor?.start()
                        self.server?.sendDeviceState(self.deviceController.currentState())
                        self.startBatteryRefreshTimer()
                        if self.isPairWindowOpen {
                            self.endPairingSession(reason: "paired")
                        }
                    } else {
                        self.clipboardMonitor?.stop()
                        self.stopBatteryRefreshTimer()
                        self.soundAlerts.stopRing()
                        self.floatingPopup.hide()
                        self.hasPhoneDeviceState = false
                        self.phoneBatteryPercent = nil
                        self.phoneIsCharging = false
                        self.phoneControlError = nil
                        self.launchAppError = nil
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
            pairingCode = nil
            boundPort = 0
            return
        }
        isPairWindowOpen = true
        pairingCode = store.openPairingWindow(numeric: true)
        pairingHost = QRCodeGenerator.primaryWiFiIPv4()
        boundPort = actualPort
        pairingSecondsRemaining = 300
        startCountdown()
    }

    func endPairingSession(reason: String = "window_closed") {
        countdownTimer?.invalidate()
        countdownTimer = nil
        isPairWindowOpen = false
        pairingCode = nil
        pairingSecondsRemaining = 0
        pairingStore?.closePairingWindow(reason: reason)
    }

    func confirmForgetPhone() {
        let alert = NSAlert()
        alert.messageText = "Forget this phone?"
        alert.informativeText = "This deletes the pairing. You’ll need a new code to connect again. You can close Orbit without forgetting your phone."
        alert.addButton(withTitle: "Cancel")
        alert.addButton(withTitle: "Forget phone")
        if alert.runModal() == .alertSecondButtonReturn { unpair() }
    }

    func unpair() {
        clipboardMonitor?.stop()
        soundAlerts.stopRing()
        notificationBridge?.clearAll()
        floatingPopup.hide()
        server?.unpairConnectedClient()
        isConnected = false
        connectedDeviceName = nil
        pairedDeviceName = nil
        customPhoneName = ""
        transferProgress = nil
        phoneWallpaperImage = nil
        wallpaperSource = nil
        phoneApps = []
        Self.deleteSavedWallpaper()
    }

    func launchPhoneApp(_ packageName: String) {
        launchAppError = nil
        server?.sendLaunchApp(LaunchAppPayload(packageName: packageName))
    }

    func isAppNotificationEnabled(_ packageName: String) -> Bool {
        !mutedNotifPackages.contains(packageName)
    }

    func setAppNotificationEnabled(_ packageName: String, enabled: Bool) {
        if enabled {
            mutedNotifPackages.remove(packageName)
        } else {
            mutedNotifPackages.insert(packageName)
        }
    }

    private func applyAppsList(_ payload: AppsListPayload) {
        var existing: [String: PhoneAppItem] = payload.replace
            ? [:]
            : Dictionary(uniqueKeysWithValues: phoneApps.map { ($0.packageName, $0) })

        for app in payload.apps {
            let icon = Data(base64Encoded: app.iconBase64).flatMap { NSImage(data: $0) }
            existing[app.packageName] = PhoneAppItem(
                packageName: app.packageName,
                appName: app.appName,
                icon: icon
            )
        }
        phoneApps = existing.values.sorted {
            $0.appName.localizedCaseInsensitiveCompare($1.appName) == .orderedAscending
        }
    }

    func sendQuickReply(notifId: String, text: String) {
        notificationBridge?.sendReply(notifId: notifId, replyText: text)
    }

    func dismissNotification(notifId: String) {
        notificationBridge?.dismissFromMac(notifId: notifId)
    }

    func clearHistory() {
        notificationBridge?.clearHistory()
    }

    func sendCallAction(notifId: String, action: String) {
        if action == "dismiss_hud" {
            floatingPopup.hide()
            return
        }
        notificationBridge?.sendCallAction(notifId: notifId, action: action)
        soundAlerts.syncCallRingState(
            callState: notificationBridge?.activeCall?.callState,
            ringEnabled: ringForCalls,
            callAlertMode: callAlertMode
        )
        if let updated = notificationBridge?.activeCall {
            floatingPopup.showCall(
                updated,
                statusMessage: notificationBridge?.callStatusMessage,
                showCallerIdentity: showCallerIdentity
            ) { nextAction in
                self.sendCallAction(notifId: updated.notifId, action: nextAction)
            }
        }
    }

    func refreshMacAudioWarning() {
        macAudioWarning = Self.audioWarningMessage(
            muted: deviceController.isMuted() ?? false,
            volume: deviceController.getVolume() ?? 0.5
        )
    }

    static func audioWarningMessage(muted: Bool, volume: Double) -> String? {
        if muted {
            return "Mac audio output is muted — call rings and notification sounds won't be heard."
        }
        if volume <= 0.01 {
            return "Mac output volume is 0% — raise speaker volume to hear call rings and alerts."
        }
        return nil
    }

    func testCallRing() {
        refreshMacAudioWarning()
        soundAlerts.toggleTestRing(timeoutSeconds: 8.0)
        isTestRinging = soundAlerts.isTestRinging
    }

    func testNotificationSound() {
        refreshMacAudioWarning()
        soundAlerts.playTestNotificationSound()
    }

    func saveAndRestartServer(macName: String, portText: String) {
        customMacName = macName.trimmingCharacters(in: .whitespacesAndNewlines)
        if let parsed = UInt16(portText.trimmingCharacters(in: .whitespacesAndNewlines)), parsed > 0 {
            preferredServerPort = parsed
        }
        stopBatteryRefreshTimer()
        clipboardMonitor?.stop()
        server?.stop()
        server = nil
        isConnected = false
        connectedDeviceName = nil
        boundPort = 0
        startupError = nil
        startServerIfNeeded()
    }

    func setPhoneVolume(_ value: Double) {
        let clamped = min(max(value, 0.0), 1.0)
        phoneVolume = clamped
        phoneControlError = nil
        server?.sendDeviceControl(DeviceControlPayload(target: "volume", value: clamped))
    }

    func setPhoneMuted(_ muted: Bool) {
        phoneMuted = muted
        phoneControlError = nil
        server?.sendDeviceControl(DeviceControlPayload(target: "mute", boolValue: muted))
    }

    func setPhoneRingerMode(_ mode: String) {
        phoneRingerMode = mode
        phoneControlError = nil
        server?.sendDeviceControl(DeviceControlPayload(target: "ringer_mode", stringValue: mode))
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

    private static func wallpaperFileURL() -> URL? {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("EcoSyncMac", isDirectory: true)
            .appendingPathComponent("phone_wallpaper.jpg")
    }

    private static func loadSavedWallpaper() -> NSImage? {
        guard let url = wallpaperFileURL(),
              let data = try? Data(contentsOf: url) else { return nil }
        return NSImage(data: data)
    }

    private static func deleteSavedWallpaper() {
        guard let url = wallpaperFileURL() else { return }
        try? FileManager.default.removeItem(at: url)
    }

    private func applyPhoneWallpaper(_ payload: WallpaperSyncPayload) {
        guard let data = payload.verifiedImageData,
              let image = NSImage(data: data) else {
            return
        }
        wallpaperSource = payload.source
        phoneWallpaperImage = image
        if let url = Self.wallpaperFileURL() {
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
        }
        EcoSyncLogger.logPublic("Device", "Wallpaper verified source=\(payload.source ?? "unknown") bytes=\(data.count) digest=\(payload.sha256.prefix(12))")
    }

    private func startBatteryRefreshTimer() {
        batteryRefreshTimer?.invalidate()
        batteryRefreshTimer = Timer.scheduledTimer(withTimeInterval: 45.0, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.isConnected else { return }
                self.server?.sendDeviceState(self.deviceController.currentState())
            }
        }
    }

    private func stopBatteryRefreshTimer() {
        batteryRefreshTimer?.invalidate()
        batteryRefreshTimer = nil
    }

    private func syncNotificationPresentationFlags() {
        notificationBridge?.postSystemBannerForNonCalls = NotificationPresentationPolicy.decideNonCall(
            systemNotifMode: systemNotifMode
        ).postSystemBanner
        notificationBridge?.postSystemBannerForCalls = NotificationPresentationPolicy.decideCall(
            callAlertMode: callAlertMode,
            callState: "ringing"
        ).postSystemBanner
    }

    private func handleFileTransferCompleted(
        fileName: String,
        isOutbound: Bool,
        fileURL: URL?
    ) {
        transferProgress = nil
        if !isOutbound {
            lastReceivedFileName = fileName
        }
        let banner = RecentTransferBanner(
            id: UUID(),
            fileName: fileName,
            isOutbound: isOutbound,
            fileURL: fileURL
        )
        recentTransferBanner = banner
        transferBannerDismissTask?.cancel()
        transferBannerDismissTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled, self?.recentTransferBanner?.id == banner.id else { return }
            self?.recentTransferBanner = nil
        }

        guard activeCall == nil else { return }
        floatingPopup.showFileTransfer(
            fileName: fileName,
            isOutbound: isOutbound,
            onRevealInFinder: fileURL.map { url in
                { NSWorkspace.shared.activateFileViewerSelecting([url]) }
            }
        )
        soundAlerts.playNotificationSound(
            enabled: playNotificationSound,
            isMutedPackage: false,
            showFloatingHud: true
        )
    }

    func dismissRecentTransferBanner() {
        transferBannerDismissTask?.cancel()
        transferBannerDismissTask = nil
        recentTransferBanner = nil
    }

    func revealRecentTransferFile() {
        guard let url = recentTransferBanner?.fileURL else { return }
        NSWorkspace.shared.activateFileViewerSelecting([url])
        dismissRecentTransferBanner()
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
