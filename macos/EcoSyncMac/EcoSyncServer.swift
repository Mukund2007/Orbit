import Foundation
import Network
import Security
import AppKit

struct RestartDecision: Equatable {
    let shouldRestart: Bool
    let reason: String
}

enum ListenerRestartPolicy {
    static func evaluatePathUpdate(
        pathSatisfied: Bool,
        listenerIsReady: Bool,
        previousAddresses: Set<String>,
        currentAddresses: Set<String>
    ) -> RestartDecision {
        if !listenerIsReady {
            return RestartDecision(shouldRestart: true, reason: "listener not ready")
        }
        if !pathSatisfied {
            return RestartDecision(shouldRestart: false, reason: "path unsatisfied and listener ready")
        }
        if currentAddresses != previousAddresses {
            return RestartDecision(shouldRestart: true, reason: "addresses changed")
        }
        return RestartDecision(shouldRestart: false, reason: "addresses unchanged")
    }

    static func evaluateWake(listenerIsReady: Bool) -> RestartDecision {
        if !listenerIsReady {
            return RestartDecision(shouldRestart: true, reason: "listener not ready")
        }
        return RestartDecision(shouldRestart: false, reason: "listener already ready")
    }
}

final class EcoSyncServer: @unchecked Sendable {
    struct Configuration {
        var preferredPort: UInt16 = EcoSyncProtocol.preferredPort
        var idleTimeout: TimeInterval = EcoSyncProtocol.serverIdleTimeoutSeconds
        var helloTimeout: TimeInterval = 10.0
        var maxMessageBytes: Int = 65_536
        var maxUnauthenticatedConnections: Int = 4
        var enableSystemMonitors: Bool = true
        var enableBonjour: Bool = true
        var logInboundDetails: Bool = false
        var restartDebounceInterval: TimeInterval = 0.5
        var preferredPortRetryTimeout: TimeInterval = 10.0
        var preferredPortRetryInterval: TimeInterval = 1.0
    }

    private let identity: SecIdentity
    let fingerprint: String
    let pairingStore: PairingStore
    let fileTransferManager: FileTransferManager
    private let config: Configuration

    private let queue = DispatchQueue(label: "com.ecosync.mac.server")
    private var listener: NWListener?
    private var pathMonitor: NWPathMonitor?
    private var hasSeenInitialPath = false
    private var lastPathStatus: NWPath.Status = .unsatisfied
    private var lastWiFiIPv4Addresses: Set<String> = []
    private(set) var isListenerReady: Bool = false
    private var wakeObserver: NSObjectProtocol?
    private var activeConnections: [ObjectIdentifier: ClientSession] = [:]
    private var pendingRestartWorkItem: DispatchWorkItem?
    private var pendingRetryWorkItem: DispatchWorkItem?
    private var restartGeneration: Int = 0

    private let portLock = NSLock()
    private var _boundPort: UInt16 = 0
    private(set) var boundPort: UInt16 {
        get { portLock.withLock { _boundPort } }
        set { portLock.withLock { _boundPort = newValue } }
    }
    private(set) var restartCount: Int = 0
    var onConnectionStateChange: ((Bool, String?) -> Void)?
    var onBoundPortChange: ((UInt16) -> Void)?
    var onClipReceived: ((ClipSetPayload) -> Void)?
    var onNotifPost: ((NotifPostPayload) -> Void)?
    var onNotifDismiss: ((NotifDismissPayload) -> Void)?
    var onNotifReplyResult: ((NotifReplyResultPayload) -> Void)?
    var onCallActionResult: ((CallActionResultPayload) -> Void)?
    var onDeviceState: ((DeviceStatePayload) -> Void)?
    var onDeviceControl: ((DeviceControlPayload) -> Void)?
    var onDeviceControlResult: ((DeviceControlResultPayload) -> Void)?
    var onWallpaperSync: ((WallpaperSyncPayload) -> Void)?
    var onAppsList: ((AppsListPayload) -> Void)?
    var onLaunchAppResult: ((LaunchAppResultPayload) -> Void)?

    init(
        identity: SecIdentity,
        fingerprint: String,
        pairingStore: PairingStore,
        fileTransferManager: FileTransferManager = FileTransferManager(),
        config: Configuration = Configuration()
    ) {
        self.identity = identity
        self.fingerprint = fingerprint
        self.pairingStore = pairingStore
        self.fileTransferManager = fileTransferManager
        self.config = config
    }

    deinit {
        stop()
    }

    func start() throws {
        let readySem = DispatchSemaphore(value: 0)
        var startError: Error?
        var signaled = false

        try queue.sync {
            try startListenerLocked(usePreferredPort: true, readySem: readySem, onResult: { err in
                if !signaled {
                    startError = err
                    signaled = true
                    readySem.signal()
                }
            })
            if config.enableSystemMonitors {
                startMonitorsLocked()
            }
        }

        _ = readySem.wait(timeout: .now() + 5.0)

        if let err = startError {
            queue.sync { stopListenerLocked() }
            if config.preferredPort != 0 {
                EcoSyncLogger.log("Server", "Preferred port \(config.preferredPort) unavailable (\(err)); falling back to .any")
                let fallbackSem = DispatchSemaphore(value: 0)
                var fallbackErr: Error?
                var fallbackSignaled = false
                try queue.sync {
                    try startListenerLocked(usePreferredPort: false, readySem: fallbackSem, onResult: { fErr in
                        if !fallbackSignaled {
                            fallbackErr = fErr
                            fallbackSignaled = true
                            fallbackSem.signal()
                        }
                    })
                }
                _ = fallbackSem.wait(timeout: .now() + 5.0)
                if let fallbackErr {
                    queue.sync { stopListenerLocked() }
                    throw fallbackErr
                }
            } else {
                throw err
            }
        }

        if boundPort == 0 {
            queue.sync { stopListenerLocked() }
            throw CertManager.CertError.message("NWListener did not bind a port in time")
        }
    }

    func stop() {
        queue.sync {
            restartGeneration += 1
            pendingRestartWorkItem?.cancel()
            pendingRestartWorkItem = nil
            pendingRetryWorkItem?.cancel()
            pendingRetryWorkItem = nil
            stopMonitorsLocked()
            stopListenerLocked()
        }
    }

    func restartListener() {
        queue.async { [weak self] in
            guard let self else { return }
            self.pendingRestartWorkItem?.cancel()
            let item = DispatchWorkItem { [weak self] in
                guard let self else { return }
                self.pendingRestartWorkItem = nil
                self.performRestartLocked()
            }
            self.pendingRestartWorkItem = item
            if self.config.restartDebounceInterval <= 0 {
                item.perform()
            } else {
                self.queue.asyncAfter(deadline: .now() + self.config.restartDebounceInterval, execute: item)
            }
        }
    }

    private func performRestartLocked() {
        restartCount += 1
        restartGeneration += 1
        let generation = restartGeneration
        pendingRetryWorkItem?.cancel()
        pendingRetryWorkItem = nil
        EcoSyncLogger.log("Server", "Restarting listener (count=\(restartCount), previousPort=\(boundPort))")
        stopListenerLocked()
        let deadline = Date().addingTimeInterval(config.preferredPortRetryTimeout)
        startRestartBindLocked(deadline: deadline, attempt: 1, generation: generation)
    }

    private func startRestartBindLocked(deadline: Date, attempt: Int, generation: Int) {
        guard generation == restartGeneration else { return }
        if config.preferredPort == 0 {
            do {
                try startListenerLocked(usePreferredPort: false, readySem: nil, onResult: nil)
            } catch {
                EcoSyncLogger.log("Server", "Listener restart failed: \(error)")
            }
            return
        }

        var handled = false
        do {
            try startListenerLocked(usePreferredPort: true, readySem: nil, onResult: { [weak self] err in
                guard let self, !handled, generation == self.restartGeneration else { return }
                handled = true
                guard let err else { return }

                if Date() < deadline {
                    EcoSyncLogger.log(
                        "Server",
                        "Preferred port \(self.config.preferredPort) retry #\(attempt) failed (\(err)); retrying in \(self.config.preferredPortRetryInterval)s"
                    )
                    self.stopListenerLocked()
                    let retryItem = DispatchWorkItem { [weak self] in
                        guard let self else { return }
                        self.pendingRetryWorkItem = nil
                        self.startRestartBindLocked(deadline: deadline, attempt: attempt + 1, generation: generation)
                    }
                    self.pendingRetryWorkItem = retryItem
                    self.queue.asyncAfter(deadline: .now() + self.config.preferredPortRetryInterval, execute: retryItem)
                } else {
                    EcoSyncLogger.log(
                        "Server",
                        "Preferred port \(self.config.preferredPort) unavailable after \(attempt) attempts; falling back to ephemeral port"
                    )
                    self.stopListenerLocked()
                    try? self.startListenerLocked(usePreferredPort: false, readySem: nil, onResult: nil)
                }
            })
        } catch {
            EcoSyncLogger.log("Server", "Listener restart failed: \(error)")
        }
    }

    func simulatePathChangeForTesting() {
        EcoSyncLogger.log("Server", "Simulated NWPathMonitor path change")
        restartListener()
    }

    func unpairConnectedClient() {
        queue.async { [weak self] in
            guard let self else { return }
            let sessions = Array(self.activeConnections.values)
            self.pairingStore.unpair()
            self.fileTransferManager.cancelAll()
            for session in sessions where session.isAuthenticated {
                session.sendUnpairAndClose(reason: "user_requested")
            }
            self.onConnectionStateChange?(false, nil)
        }
    }

    func sendClip(_ payload: ClipSetPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .clipSet, payload: payload))
            }
        }
    }

    func sendFile(url: URL) throws {
        let offer = try fileTransferManager.prepareOutbound(fileURL: url)
        queue.async { [weak self] in
            guard let self else { return }
            guard let session = self.activeConnections.values.first(where: { $0.isAuthenticated }) else {
                self.fileTransferManager.cancelOutbound(transferId: offer.transferId)
                return
            }
            session.sendEnvelope(Envelope(type: .fileOffer, payload: offer))
        }
    }

    func sendNotifReply(_ payload: NotifReplyPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .notifReply, payload: payload))
            }
        }
    }

    func sendNotifDismiss(_ payload: NotifDismissPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .notifDismiss, payload: payload))
            }
        }
    }

    func sendCallAction(_ payload: CallActionPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .callAction, payload: payload))
            }
        }
    }

    func sendDeviceState(_ payload: DeviceStatePayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .deviceState, payload: payload))
            }
        }
    }

    func sendDeviceControl(_ payload: DeviceControlPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .deviceControl, payload: payload))
            }
        }
    }

    func sendDeviceControlResult(_ payload: DeviceControlResultPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .deviceControlResult, payload: payload))
            }
        }
    }

    func sendLaunchApp(_ payload: LaunchAppPayload) {
        queue.async { [weak self] in
            guard let self else { return }
            for session in self.activeConnections.values where session.isAuthenticated {
                session.sendEnvelope(Envelope(type: .launchApp, payload: payload))
            }
        }
    }

    // MARK: - Listener Lifecycle

    private func startListenerLocked(
        usePreferredPort: Bool,
        readySem: DispatchSemaphore?,
        onResult: ((Error?) -> Void)?
    ) throws {
        let tlsOptions = NWProtocolTLS.Options()
        guard let secIdentity = sec_identity_create(identity) else {
            throw CertManager.CertError.message("sec_identity_create returned nil")
        }
        sec_protocol_options_set_local_identity(tlsOptions.securityProtocolOptions, secIdentity)
        sec_protocol_options_set_min_tls_protocol_version(tlsOptions.securityProtocolOptions, .TLSv13)

        let wsOptions = NWProtocolWebSocket.Options()
        wsOptions.autoReplyPing = true
        wsOptions.maximumMessageSize = max(config.maxMessageBytes * 2, 131_072)

        let params = NWParameters(tls: tlsOptions)
        params.allowLocalEndpointReuse = true
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        let requestedPort: NWEndpoint.Port = usePreferredPort
            ? (NWEndpoint.Port(rawValue: config.preferredPort) ?? .any)
            : .any

        let newListener = try NWListener(using: params, on: requestedPort)
        if config.enableBonjour {
            let txt = NWTXTRecord([
                "deviceId": pairingStore.macDeviceId,
                "v": "\(EcoSyncProtocol.version)",
            ])
            let asciiName = Self.asciiBonjourName(
                from: pairingStore.macDeviceName,
                fallbackId: pairingStore.macDeviceId
            )
            newListener.service = NWListener.Service(
                name: asciiName,
                type: EcoSyncProtocol.bonjourServiceType,
                txtRecord: txt
            )
        }

        newListener.stateUpdateHandler = { [weak self, weak newListener] state in
            guard let self, let newListener, self.listener === newListener else { return }
            switch state {
            case .ready:
                let port = newListener.port?.rawValue ?? 0
                self.boundPort = port
                self.isListenerReady = true
                EcoSyncLogger.log("Server", "NWListener ready on *:\(port) (restartCount=\(self.restartCount), TLS 1.3 + WebSocket)")
                self.onBoundPortChange?(port)
                onResult?(nil)
            case .failed(let err):
                self.isListenerReady = false
                EcoSyncLogger.log("Server", "NWListener failed (restartCount=\(self.restartCount), port=\(self.boundPort)): \(err)")
                if let onResult {
                    onResult(err)
                } else if usePreferredPort {
                    EcoSyncLogger.log("Server", "Restart on preferred port \(self.config.preferredPort) failed (\(err)); falling back to .any")
                    self.stopListenerLocked()
                    try? self.startListenerLocked(usePreferredPort: false, readySem: nil, onResult: nil)
                }
            case .cancelled:
                self.isListenerReady = false
                EcoSyncLogger.log("Server", "NWListener cancelled")
            default:
                break
            }
        }

        newListener.newConnectionHandler = { [weak self] conn in
            self?.handleNewConnection(conn)
        }

        self.listener = newListener
        newListener.start(queue: queue)
    }

    private func stopListenerLocked() {
        isListenerReady = false
        for session in activeConnections.values {
            session.sendErrorAndClose(code: "SERVER_RESTART", message: "Listener restarting")
        }
        activeConnections.removeAll()
        listener?.cancel()
        listener = nil
        boundPort = 0
        onBoundPortChange?(0)
    }

    private func startMonitorsLocked() {
        let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
        hasSeenInitialPath = false
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let currentAddresses = Self.wifiIPv4Addresses()
            if !self.hasSeenInitialPath {
                self.hasSeenInitialPath = true
                self.lastPathStatus = path.status
                self.lastWiFiIPv4Addresses = currentAddresses
                EcoSyncLogger.log("Monitor", "Initial Wi-Fi path status=\(path.status) addresses=\(currentAddresses.sorted())")
                return
            }

            let prevAddresses = self.lastWiFiIPv4Addresses
            self.lastPathStatus = path.status
            self.lastWiFiIPv4Addresses = currentAddresses
            self.handlePathEvaluationLocked(
                pathSatisfied: path.status == .satisfied,
                previousAddresses: prevAddresses,
                currentAddresses: currentAddresses
            )
        }
        monitor.start(queue: queue)
        self.pathMonitor = monitor

        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            guard let self else { return }
            self.queue.async { [weak self] in
                self?.handleWakeLocked()
            }
        }
    }

    func handlePathEvaluationLocked(
        pathSatisfied: Bool,
        previousAddresses: Set<String>,
        currentAddresses: Set<String>
    ) {
        let decision = ListenerRestartPolicy.evaluatePathUpdate(
            pathSatisfied: pathSatisfied,
            listenerIsReady: isListenerReady,
            previousAddresses: previousAddresses,
            currentAddresses: currentAddresses
        )
        EcoSyncLogger.log("Monitor", "path update: restart=\(decision.shouldRestart), reason=\(decision.reason)")
        if decision.shouldRestart {
            restartListener()
        }
    }

    func handleWakeLocked() {
        let decision = ListenerRestartPolicy.evaluateWake(listenerIsReady: isListenerReady)
        EcoSyncLogger.log("Monitor", "wake: restart=\(decision.shouldRestart), reason=\(decision.reason)")
        if decision.shouldRestart {
            restartListener()
        }
    }

    func evaluatePathForTesting(
        pathSatisfied: Bool,
        previousAddresses: Set<String>,
        currentAddresses: Set<String>
    ) {
        queue.sync {
            handlePathEvaluationLocked(
                pathSatisfied: pathSatisfied,
                previousAddresses: previousAddresses,
                currentAddresses: currentAddresses
            )
        }
    }

    func simulateFailedListenerForTesting() {
        queue.sync {
            isListenerReady = false
        }
    }

    static func wifiIPv4Addresses() -> Set<String> {
        var result: Set<String> = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return result }
        defer { freeifaddrs(ifaddr) }

        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let current = ptr {
            let flags = Int32(current.pointee.ifa_flags)
            let isUp = (flags & (IFF_UP | IFF_RUNNING)) == (IFF_UP | IFF_RUNNING)
            let isLoopback = (flags & IFF_LOOPBACK) != 0
            if isUp, !isLoopback, let addr = current.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
                let name = String(cString: current.pointee.ifa_name)
                if name.hasPrefix("en") {
                    var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                        let ip = String(cString: host)
                        if !ip.isEmpty {
                            result.insert(ip)
                        }
                    }
                }
            }
            ptr = current.pointee.ifa_next
        }
        return result
    }

    private func stopMonitorsLocked() {
        pathMonitor?.cancel()
        pathMonitor = nil
        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
            self.wakeObserver = nil
        }
    }

    static func asciiBonjourName(from deviceName: String, fallbackId: String) -> String {
        let normalized = deviceName
            .replacingOccurrences(of: "’", with: "'")
            .replacingOccurrences(of: "‘", with: "'")
            .replacingOccurrences(of: "“", with: "\"")
            .replacingOccurrences(of: "”", with: "\"")
        let asciiOnly = String(normalized.unicodeScalars.filter { $0.isASCII && $0.value >= 0x20 })
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return asciiOnly.isEmpty ? "EcoSync-\(fallbackId.prefix(8))" : asciiOnly
    }

    // MARK: - Connections

    private func handleNewConnection(_ conn: NWConnection) {
        let unauthCount = activeConnections.values.filter { !$0.isAuthenticated }.count
        if unauthCount >= config.maxUnauthenticatedConnections {
            EcoSyncLogger.log("Server", "Rejecting inbound connection: unauthenticated cap (\(config.maxUnauthenticatedConnections)) reached")
            conn.cancel()
            return
        }

        if config.logInboundDetails {
            EcoSyncLogger.log("LAN", "Inbound connection from remote endpoint: \(conn.endpoint)")
        } else {
            EcoSyncLogger.log("Server", "Inbound connection from \(conn.endpoint)")
        }

        let session = ClientSession(
            connection: conn,
            queue: queue,
            pairingStore: pairingStore,
            fileTransferManager: fileTransferManager,
            idleTimeout: config.idleTimeout,
            helloTimeout: config.helloTimeout,
            maxMessageBytes: config.maxMessageBytes,
            logInboundDetails: config.logInboundDetails,
            onAuthenticated: { [weak self] deviceId, deviceName in
                guard let self else { return }
                for (otherId, otherSession) in self.activeConnections where otherSession.connection !== conn && otherSession.authenticatedDeviceId == deviceId {
                    otherSession.sendErrorAndClose(code: "SUPERSEDED", message: "Replaced by newer session")
                }
                self.onConnectionStateChange?(true, deviceName)
            },
            onClipReceived: { [weak self] payload in
                self?.onClipReceived?(payload)
            },
            onNotifPost: { [weak self] payload in
                self?.onNotifPost?(payload)
            },
            onNotifDismiss: { [weak self] payload in
                self?.onNotifDismiss?(payload)
            },
            onNotifReplyResult: { [weak self] payload in
                self?.onNotifReplyResult?(payload)
            },
            onCallActionResult: { [weak self] payload in
                self?.onCallActionResult?(payload)
            },
            onDeviceState: { [weak self] payload in
                self?.onDeviceState?(payload)
            },
            onDeviceControl: { [weak self] payload in
                self?.onDeviceControl?(payload)
            },
            onDeviceControlResult: { [weak self] payload in
                self?.onDeviceControlResult?(payload)
            },
            onWallpaperSync: { [weak self] payload in
                self?.onWallpaperSync?(payload)
            },
            onAppsList: { [weak self] payload in
                self?.onAppsList?(payload)
            },
            onLaunchAppResult: { [weak self] payload in
                self?.onLaunchAppResult?(payload)
            },
            onClosed: { [weak self] sessionId, wasAuth in
                self?.activeConnections.removeValue(forKey: sessionId)
                if wasAuth {
                    self?.fileTransferManager.cancelAll()
                    self?.onConnectionStateChange?(false, nil)
                }
            }
        )
        activeConnections[session.identifier] = session
        session.start()
    }
}

// MARK: - ClientSession

private final class ClientSession {
    let connection: NWConnection
    let identifier: ObjectIdentifier
    private let queue: DispatchQueue
    private let pairingStore: PairingStore
    private let fileTransferManager: FileTransferManager
    private let idleTimeout: TimeInterval
    private let helloTimeout: TimeInterval
    private let maxMessageBytes: Int
    private let logInboundDetails: Bool
    private let onAuthenticated: (String, String) -> Void
    private let onClipReceived: (ClipSetPayload) -> Void
    private let onNotifPost: (NotifPostPayload) -> Void
    private let onNotifDismiss: (NotifDismissPayload) -> Void
    private let onNotifReplyResult: (NotifReplyResultPayload) -> Void
    private let onCallActionResult: (CallActionResultPayload) -> Void
    private let onDeviceState: (DeviceStatePayload) -> Void
    private let onDeviceControl: (DeviceControlPayload) -> Void
    private let onDeviceControlResult: (DeviceControlResultPayload) -> Void
    private let onWallpaperSync: (WallpaperSyncPayload) -> Void
    private let onAppsList: (AppsListPayload) -> Void
    private let onLaunchAppResult: (LaunchAppResultPayload) -> Void
    private let onClosed: (ObjectIdentifier, Bool) -> Void

    private var idleTimer: DispatchSourceTimer?
    private var helloTimer: DispatchSourceTimer?
    private(set) var isAuthenticated = false
    private(set) var authenticatedDeviceId: String?
    private var isClosed = false

    init(
        connection: NWConnection,
        queue: DispatchQueue,
        pairingStore: PairingStore,
        fileTransferManager: FileTransferManager,
        idleTimeout: TimeInterval,
        helloTimeout: TimeInterval,
        maxMessageBytes: Int,
        logInboundDetails: Bool,
        onAuthenticated: @escaping (String, String) -> Void,
        onClipReceived: @escaping (ClipSetPayload) -> Void,
        onNotifPost: @escaping (NotifPostPayload) -> Void,
        onNotifDismiss: @escaping (NotifDismissPayload) -> Void,
        onNotifReplyResult: @escaping (NotifReplyResultPayload) -> Void,
        onCallActionResult: @escaping (CallActionResultPayload) -> Void,
        onDeviceState: @escaping (DeviceStatePayload) -> Void,
        onDeviceControl: @escaping (DeviceControlPayload) -> Void,
        onDeviceControlResult: @escaping (DeviceControlResultPayload) -> Void,
        onWallpaperSync: @escaping (WallpaperSyncPayload) -> Void,
        onAppsList: @escaping (AppsListPayload) -> Void,
        onLaunchAppResult: @escaping (LaunchAppResultPayload) -> Void,
        onClosed: @escaping (ObjectIdentifier, Bool) -> Void
    ) {
        self.connection = connection
        self.identifier = ObjectIdentifier(connection)
        self.queue = queue
        self.pairingStore = pairingStore
        self.fileTransferManager = fileTransferManager
        self.idleTimeout = idleTimeout
        self.helloTimeout = helloTimeout
        self.maxMessageBytes = maxMessageBytes
        self.logInboundDetails = logInboundDetails
        self.onAuthenticated = onAuthenticated
        self.onClipReceived = onClipReceived
        self.onNotifPost = onNotifPost
        self.onNotifDismiss = onNotifDismiss
        self.onNotifReplyResult = onNotifReplyResult
        self.onCallActionResult = onCallActionResult
        self.onDeviceState = onDeviceState
        self.onDeviceControl = onDeviceControl
        self.onDeviceControlResult = onDeviceControlResult
        self.onWallpaperSync = onWallpaperSync
        self.onAppsList = onAppsList
        self.onLaunchAppResult = onLaunchAppResult
        self.onClosed = onClosed
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            if self.logInboundDetails {
                let tlsState: String
                if let tlsMeta = self.connection.metadata(definition: NWProtocolTLS.definition) as? NWProtocolTLS.Metadata {
                    let ver = sec_protocol_metadata_get_negotiated_tls_protocol_version(tlsMeta.securityProtocolMetadata)
                    tlsState = "tlsVersion=\(ver.rawValue)"
                } else {
                    tlsState = "tls=pending/none"
                }
                EcoSyncLogger.log("LAN", "Connection \(self.connection.endpoint) state=\(state) (\(tlsState))")
            }
            switch state {
            case .ready:
                self.startHelloTimer()
                self.resetIdleTimer()
                self.receiveLoop()
            case .failed(let err):
                EcoSyncLogger.log("Server", "Connection failed endpoint=\(self.connection.endpoint) error=\(err)")
                self.close()
            case .cancelled:
                self.close()
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    func sendUnpairAndClose(reason: String) {
        let env = Envelope(type: .unpair, payload: UnpairPayload(reason: reason))
        sendEnvelope(env) { [weak self] in
            self?.close()
        }
    }

    func close() {
        guard !isClosed else { return }
        isClosed = true
        helloTimer?.cancel()
        helloTimer = nil
        idleTimer?.cancel()
        idleTimer = nil
        let wasAuth = isAuthenticated
        isAuthenticated = false
        connection.cancel()
        onClosed(identifier, wasAuth)
    }

    private func startHelloTimer() {
        helloTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + helloTimeout)
        timer.setEventHandler { [weak self] in
            guard let self, !self.isClosed, !self.isAuthenticated else { return }
            EcoSyncLogger.log("Server", "Closing unauthenticated connection after \(self.helloTimeout)s hello timeout endpoint=\(self.connection.endpoint)")
            self.close()
        }
        timer.resume()
        helloTimer = timer
    }

    private func resetIdleTimer() {
        idleTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + idleTimeout)
        timer.setEventHandler { [weak self] in
            guard let self, !self.isClosed else { return }
            EcoSyncLogger.log("Server", "Closing idle connection after \(self.idleTimeout)s endpoint=\(self.connection.endpoint)")
            self.close()
        }
        timer.resume()
        idleTimer = timer
    }

    private func receiveLoop() {
        connection.receiveMessage { [weak self] data, context, _, error in
            guard let self, !self.isClosed else { return }
            if let error {
                EcoSyncLogger.log("Server", "Receive error endpoint=\(self.connection.endpoint) error=\(error)")
                self.close()
                return
            }
            if let data, !data.isEmpty {
                self.resetIdleTimer()
                let wsMeta = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata
                if wsMeta?.opcode == .binary {
                    self.handleBinaryFrame(data)
                } else {
                    self.handleFrame(data)
                }
            }
            if !self.isClosed {
                self.receiveLoop()
            }
        }
    }

    private func handleBinaryFrame(_ data: Data) {
        guard isAuthenticated else {
            sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
            return
        }
        guard data.count <= maxMessageBytes else {
            sendError(code: "MESSAGE_TOO_LARGE", message: "Binary chunk exceeds 64 KB limit", fatal: true)
            return
        }
        fileTransferManager.handleBinaryChunk(data)
    }

    private func handleFrame(_ data: Data) {
        if data.count > maxMessageBytes {
            EcoSyncLogger.log("Server", "Rejected oversized message (\(data.count) bytes > \(maxMessageBytes))")
            sendError(code: "MESSAGE_TOO_LARGE", message: "Message exceeds 64 KB limit", fatal: true)
            return
        }

        let decoder = JSONDecoder()
        guard let header = try? decoder.decode(EnvelopeHeader.self, from: data) else {
            EcoSyncLogger.log("Server", "Received malformed envelope")
            sendError(code: "BAD_ENVELOPE", message: "Invalid JSON envelope", fatal: true)
            return
        }

        EcoSyncLogger.log("Server", "Received type=\(header.type) id=\(header.id)")

        guard header.v == EcoSyncProtocol.version else {
            sendError(code: "UNSUPPORTED_VERSION", message: "Unsupported protocol version \(header.v)", fatal: true)
            return
        }

        guard let msgType = MessageType(rawValue: header.type) else {
            sendError(code: "BAD_ENVELOPE", message: "Unknown message type", fatal: true)
            return
        }

        switch msgType {
        case .hello:
            guard let env = try? decoder.decode(Envelope<HelloPayload>.self, from: data) else {
                sendError(code: "BAD_ENVELOPE", message: "Invalid hello payload", fatal: true)
                return
            }
            handleHello(env.payload)

        case .ping:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
                return
            }
            guard let env = try? decoder.decode(Envelope<PingPayload>.self, from: data) else {
                sendError(code: "BAD_ENVELOPE", message: "Invalid ping payload", fatal: false)
                return
            }
            let pong = Envelope(type: .pong, payload: PongPayload(seq: env.payload.seq))
            sendEnvelope(pong)

        case .unpair:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Not authenticated", fatal: true)
                return
            }
            EcoSyncLogger.log("Server", "Peer requested unpair")
            pairingStore.unpair()
            close()

        case .clipSet:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
                return
            }
            guard let env = try? decoder.decode(Envelope<ClipSetPayload>.self, from: data) else {
                sendError(code: "BAD_ENVELOPE", message: "Invalid clip_set payload", fatal: false)
                return
            }
            onClipReceived(env.payload)

        case .fileOffer:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
                return
            }
            guard let env = try? decoder.decode(Envelope<FileOfferPayload>.self, from: data) else {
                sendError(code: "BAD_ENVELOPE", message: "Invalid file_offer payload", fatal: false)
                return
            }
            switch fileTransferManager.handleOffer(env.payload) {
            case .success(let accept):
                sendEnvelope(Envelope(type: .fileAccept, payload: accept))
            case .failure(let reject):
                sendEnvelope(Envelope(type: .fileReject, payload: reject))
            }

        case .fileAccept:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
                return
            }
            guard let env = try? decoder.decode(Envelope<FileAcceptPayload>.self, from: data) else {
                sendError(code: "BAD_ENVELOPE", message: "Invalid file_accept payload", fatal: false)
                return
            }
            let transferId = env.payload.transferId
            Task { [weak self] in
                guard let self else { return }
                await self.fileTransferManager.streamOutbound(
                    transferId: transferId,
                    sendBinary: { [weak self] frame in
                        try await self?.sendBinary(frame)
                    },
                    sendComplete: { [weak self] complete in
                        self?.sendEnvelope(Envelope(type: .fileComplete, payload: complete))
                    }
                )
            }

        case .fileReject:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<FileRejectPayload>.self, from: data) {
                fileTransferManager.cancelOutbound(transferId: env.payload.transferId)
            }

        case .fileComplete:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<FileCompletePayload>.self, from: data) {
                _ = fileTransferManager.handleComplete(env.payload)
            }

        case .notifPost:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
                return
            }
            guard let env = try? decoder.decode(Envelope<NotifPostPayload>.self, from: data) else {
                sendError(code: "BAD_ENVELOPE", message: "Invalid notif_post payload", fatal: false)
                return
            }
            onNotifPost(env.payload)

        case .notifDismiss:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<NotifDismissPayload>.self, from: data) {
                onNotifDismiss(env.payload)
            }

        case .notifReplyResult:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<NotifReplyResultPayload>.self, from: data) {
                onNotifReplyResult(env.payload)
            }

        case .callActionResult:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<CallActionResultPayload>.self, from: data) {
                onCallActionResult(env.payload)
            }

        case .deviceState:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<DeviceStatePayload>.self, from: data) {
                onDeviceState(env.payload)
            }

        case .deviceControl:
            guard isAuthenticated else {
                sendError(code: "UNAUTHORIZED", message: "Authenticate with hello first", fatal: true)
                return
            }
            if let env = try? decoder.decode(Envelope<DeviceControlPayload>.self, from: data) {
                onDeviceControl(env.payload)
            }

        case .deviceControlResult:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<DeviceControlResultPayload>.self, from: data) {
                onDeviceControlResult(env.payload)
            }

        case .wallpaperSync:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<WallpaperSyncPayload>.self, from: data) {
                onWallpaperSync(env.payload)
            }

        case .appsList:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<AppsListPayload>.self, from: data) {
                onAppsList(env.payload)
            }

        case .launchAppResult:
            guard isAuthenticated else { return }
            if let env = try? decoder.decode(Envelope<LaunchAppResultPayload>.self, from: data) {
                onLaunchAppResult(env.payload)
            }

        case .pairOk, .pong, .error, .notifReply, .callAction, .launchApp:
            sendError(code: "BAD_ENVELOPE", message: "Unexpected message type \(header.type)", fatal: false)
        }
    }

    private func handleHello(_ payload: HelloPayload) {
        switch pairingStore.handleHello(payload) {
        case .paired(let record, let issuedSecret):
            isAuthenticated = true
            authenticatedDeviceId = payload.deviceId
            helloTimer?.cancel()
            helloTimer = nil
            let ok = Envelope(
                type: .pairOk,
                payload: PairOkPayload(
                    deviceId: pairingStore.macDeviceId,
                    deviceName: pairingStore.macDeviceName,
                    sessionId: UUID().uuidString.lowercased(),
                    heartbeatIntervalMs: EcoSyncProtocol.heartbeatIntervalMs,
                    deviceSecret: issuedSecret
                )
            )
            sendEnvelope(ok)
            onAuthenticated(payload.deviceId, record.deviceName)

        case .reconnected(let record):
            isAuthenticated = true
            authenticatedDeviceId = payload.deviceId
            helloTimer?.cancel()
            helloTimer = nil
            let ok = Envelope(
                type: .pairOk,
                payload: PairOkPayload(
                    deviceId: pairingStore.macDeviceId,
                    deviceName: pairingStore.macDeviceName,
                    sessionId: UUID().uuidString.lowercased(),
                    heartbeatIntervalMs: EcoSyncProtocol.heartbeatIntervalMs,
                    deviceSecret: nil
                )
            )
            sendEnvelope(ok)
            onAuthenticated(payload.deviceId, record.deviceName)

        case .rejected(let code, let message):
            sendError(code: code, message: message, fatal: true)
        }
    }

    func sendErrorAndClose(code: String, message: String) {
        guard !isClosed else { return }
        sendError(code: code, message: message, fatal: true)
        queue.asyncAfter(deadline: .now() + 0.15) { [weak self] in
            self?.close()
        }
    }

    private func sendError(code: String, message: String, fatal: Bool) {
        let env = Envelope(type: .error, payload: ErrorPayload(code: code, message: message, fatal: fatal))
        sendEnvelope(env) { [weak self] in
            if fatal {
                self?.close()
            }
        }
    }

    func sendEnvelope<P: Codable>(_ envelope: Envelope<P>, completion: (() -> Void)? = nil) {
        guard let data = try? JSONEncoder().encode(envelope) else {
            completion?()
            return
        }
        EcoSyncLogger.log("Server", "Sending type=\(envelope.type.rawValue) id=\(envelope.id)")
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let ctx = NWConnection.ContentContext(identifier: "ws-text", metadata: [metadata])
        connection.send(content: data, contentContext: ctx, isComplete: true, completion: .contentProcessed { [weak self] err in
            if let err {
                EcoSyncLogger.log("Server", "Send error: \(err)")
                self?.close()
            }
            completion?()
        })
    }

    private func sendBinary(_ data: Data) async throws {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .binary)
        let ctx = NWConnection.ContentContext(identifier: "ws-binary", metadata: [metadata])
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            connection.send(content: data, contentContext: ctx, isComplete: true, completion: .contentProcessed { err in
                if let err {
                    cont.resume(throwing: err)
                } else {
                    cont.resume()
                }
            })
        }
    }
}
