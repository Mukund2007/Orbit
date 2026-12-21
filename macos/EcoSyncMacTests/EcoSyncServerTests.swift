import XCTest
import Network
import Security
import CryptoKit
import CoreImage
import SwiftUI
@testable import EcoSyncMac

private final class ContinuationResumeGate: @unchecked Sendable {
    private let lock = NSLock()
    private var resumed = false

    func shouldResume() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !resumed else { return false }
        resumed = true
        return true
    }
}

private final class InMemoryCredentialStorage: CredentialStorage, @unchecked Sendable {
    private let lock = NSLock()
    private var map: [String: Data] = [:]

    func saveData(_ data: Data, forKey key: String) throws {
        lock.withLock { map[key] = data }
    }

    func loadData(forKey key: String) throws -> Data? {
        lock.withLock { map[key] }
    }

    func deleteData(forKey key: String) throws {
        lock.withLock { _ = map.removeValue(forKey: key) }
    }
}

final class EcoSyncServerTests: XCTestCase {
    @MainActor
    func testCompanionDashboardLayout() throws {
        let state = AppState()
        state.phoneWallpaperImage = nil
        state.connectedDeviceName = "Galaxy S23"
        state.phoneBatteryPercent = 78
        state.phoneVolume = 0.42
        for width in [840, 954] {
            state.isConnected = width == 954
            let height: CGFloat = state.isConnected ? 644 : 580
            let view = MainCompanionView(appState: state, openPairWindow: {}, openEventsWindow: {})
                .frame(width: CGFloat(width), height: height)
                .environment(\.colorScheme, .dark)
            let host = NSHostingView(rootView: view)
            host.appearance = NSAppearance(named: .darkAqua)
            host.frame = NSRect(x: 0, y: 0, width: CGFloat(width), height: height)
            host.layoutSubtreeIfNeeded()
            let rep = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
            host.cacheDisplay(in: host.bounds, to: rep)
            let data = try XCTUnwrap(rep.representation(using: .png, properties: [:]))
            XCTAssertGreaterThan(data.count, 10000)
            let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.png")
            attachment.name = "Dashboard-\(width).png"
            attachment.lifetime = .keepAlways
            add(attachment)
        }
    }

    func testWallpaperChecksBytesBeforeDisplayingAndAcceptsLegacySource() throws {
        let bytes = Data("wallpaper preview".utf8)
        let hash = ClipboardMonitor.sha256Hex(bytes)
        let payload = WallpaperSyncPayload(imageBase64: bytes.base64EncodedString(), sha256: hash, source: "system")
        let decoded = try JSONDecoder().decode(WallpaperSyncPayload.self, from: JSONEncoder().encode(payload))
        XCTAssertEqual(decoded.source, "system")
        XCTAssertEqual(decoded.verifiedImageData, bytes)
        let legacy = WallpaperSyncPayload(imageBase64: bytes.base64EncodedString(), sha256: hash)
        XCTAssertEqual(legacy.verifiedImageData, bytes)
        XCTAssertNil(WallpaperSyncPayload(imageBase64: "YQ==", sha256: hash).verifiedImageData)
    }

    func testOneTimeCodePairing() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }
        let code = store.openPairingWindow(numeric: true)
        XCTAssertEqual(code.count, 8)
        XCTAssertTrue(code.allSatisfy { $0.isNumber })
        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "test", deviceName: "Phone", platform: "android", appVersion: "1",
            pairToken: code, deviceSecret: nil)))
        let reply: Envelope<PairOkPayload> = try await client.receive(Envelope<PairOkPayload>.self)
        XCTAssertNotNil(reply.payload.deviceSecret)
        XCTAssertFalse(store.isPairingWindowOpen)
        client.close()
    }

    func testPhoneDiscoveryFiltersOtherServicesAndDuplicates() {
        let phone = NWEndpoint.service(name: "Phone - abc123", type: "_ecosync._tcp.", domain: "local.", interface: nil)
        let mac = NWEndpoint.service(name: "Other", type: "_other._tcp", domain: "local.", interface: nil)
        XCTAssertEqual(AppState.phoneEndpoints([phone, mac, phone]), ["Phone - abc123": phone])
        XCTAssertTrue(AppState.phoneEndpoints([]).isEmpty)
    }

    func testNearbyNameIsOptionalInDeviceState() throws {
        let decoder = JSONDecoder()
        let hidden = Data(#"{"volume":0.5,"muted":false}"#.utf8)
        let visible = Data(#"{"volume":0.5,"muted":false,"nearbyName":"Phone - abc123"}"#.utf8)
        XCTAssertNil(try decoder.decode(DeviceStatePayload.self, from: hidden).nearbyName)
        XCTAssertEqual(try decoder.decode(DeviceStatePayload.self, from: visible).nearbyName, "Phone - abc123")
    }

    private var certBundle: CertManager.IdentityBundle!
    private var defaultsSuiteName: String!
    private var testDefaults: UserDefaults!

    override func setUpWithError() throws {
        try super.setUpWithError()
        certBundle = try CertManager.loadOrCreateIdentity(reset: false)
        defaultsSuiteName = "com.ecosync.mac.tests.\(UUID().uuidString)"
        testDefaults = UserDefaults(suiteName: defaultsSuiteName)!
    }

    override func tearDownWithError() throws {
        if let defaultsSuiteName {
            UserDefaults.standard.removePersistentDomain(forName: defaultsSuiteName)
        }
        try super.tearDownWithError()
    }

    private func makeStore(
        pairTokenTTL: TimeInterval = 300,
        failureCooldown: TimeInterval = 0,
        nowProvider: @escaping () -> Date = Date.init
    ) -> PairingStore {
        PairingStore(
            storage: InMemoryCredentialStorage(),
            defaults: testDefaults,
            pairTokenTTL: pairTokenTTL,
            maxPairingFailures: 3,
            failureCooldown: failureCooldown,
            nowProvider: nowProvider
        )
    }

    private func makeServer(
        store: PairingStore,
        idleTimeout: TimeInterval = 10.0,
        helloTimeout: TimeInterval = 10.0,
        maxUnauthenticatedConnections: Int = 4
    ) throws -> EcoSyncServer {
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.idleTimeout = idleTimeout
        config.helloTimeout = helloTimeout
        config.maxUnauthenticatedConnections = maxUnauthenticatedConnections
        config.enableSystemMonitors = false
        config.enableBonjour = false
        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        return server
    }

    private func pairClient(server: EcoSyncServer, store: PairingStore, deviceId: String = "android-1") async throws -> (LoopbackClient, String) {
        let token = store.openPairingWindow()
        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: deviceId, deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let pairOk: Envelope<PairOkPayload> = try await client.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(pairOk.type, .pairOk)
        let secret = try XCTUnwrap(pairOk.payload.deviceSecret)
        return (client, secret)
    }

    // MARK: - Unit Tests (PairingStore)

    func testPairTokenExpiryViaInjectedClock() {
        var fakeNow = Date(timeIntervalSince1970: 1_700_000_000)
        let store = makeStore(pairTokenTTL: 300, nowProvider: { fakeNow })

        let token = store.openPairingWindow()
        XCTAssertTrue(store.isPairingWindowOpen)

        fakeNow = fakeNow.addingTimeInterval(301)
        let expiredRes = store.handleHello(HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        ))
        guard case .rejected(let code, _) = expiredRes else {
            return XCTFail("Expected TOKEN_EXPIRED")
        }
        XCTAssertEqual(code, "TOKEN_EXPIRED")
        XCTAssertFalse(store.isPairingWindowOpen)
    }

    func testLockoutAfterThreeFailedHellos() {
        let store = makeStore(failureCooldown: 0)
        _ = store.openPairingWindow()

        for attempt in 1...3 {
            let res = store.handleHello(HelloPayload(
                deviceId: "android-bad", deviceName: "Bad", platform: "android", appVersion: "0.1.0",
                pairToken: "wrong-token-\(attempt)", deviceSecret: nil
            ))
            guard case .rejected(let code, _) = res else {
                return XCTFail("Expected rejection on attempt \(attempt)")
            }
            if attempt < 3 {
                XCTAssertEqual(code, "INVALID_TOKEN")
                XCTAssertTrue(store.isPairingWindowOpen)
            } else {
                XCTAssertEqual(code, "RATE_LIMITED")
                XCTAssertFalse(store.isPairingWindowOpen)
            }
        }
    }

    // MARK: - Individual Loopback TLS WebSocket Tests

    func testValidPair() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client, secret) = try await pairClient(server: server, store: store)
        XCTAssertEqual(secret.count, 64)
        XCTAssertEqual(store.pairedDevice?.deviceSecretHash, PairingStore.sha256Hex(secret))
        XCTAssertNotEqual(store.pairedDevice?.deviceSecretHash, secret)
        client.close()
    }

    func testPingPong() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client, _) = try await pairClient(server: server, store: store)
        try await client.send(Envelope(type: .ping, payload: PingPayload(seq: 7)))
        let pong: Envelope<PongPayload> = try await client.receive(Envelope<PongPayload>.self)
        XCTAssertEqual(pong.type, .pong)
        XCTAssertEqual(pong.payload.seq, 7)
        client.close()
    }

    func testReusedTokenRejected() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let token = store.openPairingWindow()
        let client1 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client1.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let _: Envelope<PairOkPayload> = try await client1.receive(Envelope<PairOkPayload>.self)
        client1.close()

        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-2", deviceName: "Other", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let err: Envelope<ErrorPayload> = try await client2.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "INVALID_TOKEN")
        client2.close()
    }

    func testWrongDeviceSecretRejected() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client1, _) = try await pairClient(server: server, store: store)
        client1.close()

        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: nil, deviceSecret: String(repeating: "a", count: 64)
        )))
        let err: Envelope<ErrorPayload> = try await client2.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "UNAUTHORIZED")
        client2.close()
    }

    func testReconnectWithDeviceSecret() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client1, secret) = try await pairClient(server: server, store: store)
        client1.close()

        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: nil, deviceSecret: secret
        )))
        let reconOk: Envelope<PairOkPayload> = try await client2.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(reconOk.type, .pairOk)
        XCTAssertNil(reconOk.payload.deviceSecret)
        client2.close()
    }

    func testListenerRestartAfterSimulatedPathChange() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client1, secret) = try await pairClient(server: server, store: store)
        client1.close()

        let prevRestarts = server.restartCount
        server.simulatePathChangeForTesting()
        try await Task.sleep(nanoseconds: 750_000_000)
        XCTAssertGreaterThan(server.restartCount, prevRestarts)
        XCTAssertGreaterThan(server.boundPort, 0)

        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: nil, deviceSecret: secret
        )))
        let ok: Envelope<PairOkPayload> = try await client2.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(ok.type, .pairOk)
        client2.close()
    }

    func testUnpair() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client, _) = try await pairClient(server: server, store: store)
        server.unpairConnectedClient()
        let unpairMsg: Envelope<UnpairPayload> = try await client.receive(Envelope<UnpairPayload>.self)
        XCTAssertEqual(unpairMsg.type, .unpair)
        try await Task.sleep(nanoseconds: 200_000_000)
        XCTAssertNil(store.pairedDevice)
        client.close()
    }

    func testIdleConnectionClosesAfterShortTimeout() async throws {
        let store = makeStore()
        let server = try makeServer(store: store, idleTimeout: 0.5)
        defer { server.stop() }

        let (client, _) = try await pairClient(server: server, store: store, deviceId: "android-idle")
        try await Task.sleep(nanoseconds: 900_000_000)
        do {
            let _: Envelope<PongPayload> = try await client.receive(Envelope<PongPayload>.self)
            XCTFail("Expected connection to be closed due to idle timeout")
        } catch {
            // Expected closure/error
        }
        client.close()
    }

    // MARK: - Hardening Tests

    func testUnauthenticatedConnectionClosedAfterHelloTimeout() async throws {
        let store = makeStore()
        let server = try makeServer(store: store, idleTimeout: 10.0, helloTimeout: 0.4)
        defer { server.stop() }

        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await Task.sleep(nanoseconds: 800_000_000)
        do {
            let _: Envelope<PairOkPayload> = try await client.receive(Envelope<PairOkPayload>.self)
            XCTFail("Expected unauthenticated connection to close after hello timeout")
        } catch {
            // Expected closure
        }
        client.close()
    }

    func testOversizedMessageOver64KBRejectedAndClosed() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        let oversized = Data(repeating: 0x41, count: 65_537)
        try await client.sendRaw(oversized)
        let err: Envelope<ErrorPayload> = try await client.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "MESSAGE_TOO_LARGE")
        XCTAssertTrue(err.payload.fatal)

        // Verify server closed connection
        do {
            let _: Envelope<PongPayload> = try await client.receive(Envelope<PongPayload>.self)
            XCTFail("Expected connection to close after MESSAGE_TOO_LARGE")
        } catch {
            // Expected
        }
        client.close()
    }

    func testMalformedJsonGetsBadEnvelopeAndCloses() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client.sendRaw(Data("{not-json".utf8))
        let err: Envelope<ErrorPayload> = try await client.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "BAD_ENVELOPE")
        XCTAssertTrue(err.payload.fatal)

        do {
            let _: Envelope<PongPayload> = try await client.receive(Envelope<PongPayload>.self)
            XCTFail("Expected connection to close after BAD_ENVELOPE")
        } catch {
            // Expected
        }
        client.close()
    }

    func testUnsupportedVersionGetsUnsupportedVersionAndCloses() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        let badVersion = #"{"v":99,"type":"hello","id":"bad-v","ts":0,"payload":{}}"#
        try await client.sendRaw(Data(badVersion.utf8))
        let err: Envelope<ErrorPayload> = try await client.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "UNSUPPORTED_VERSION")
        XCTAssertTrue(err.payload.fatal)

        do {
            let _: Envelope<PongPayload> = try await client.receive(Envelope<PongPayload>.self)
            XCTFail("Expected connection to close after UNSUPPORTED_VERSION")
        } catch {
            // Expected
        }
        client.close()
    }

    func testConcurrentUnauthenticatedConnectionsCapped() async throws {
        let store = makeStore()
        let server = try makeServer(store: store, maxUnauthenticatedConnections: 2)
        defer { server.stop() }

        let c1 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        let c2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        defer { c1.close(); c2.close() }

        // 3rd unauthenticated connection should be rejected/closed immediately
        do {
            let c3 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
            let _: Envelope<PairOkPayload> = try await c3.receive(Envelope<PairOkPayload>.self)
            c3.close()
            XCTFail("Expected 3rd unauthenticated connection to be closed")
        } catch {
            // Expected rejection/closure
        }
    }

    func testConstantTimeEqual() {
        let hash = PairingStore.sha256Hex("secret-1")
        XCTAssertTrue(PairingStore.constantTimeEqual(hash, hash))
        XCTAssertFalse(PairingStore.constantTimeEqual(hash, PairingStore.sha256Hex("secret-2")))
        XCTAssertFalse(PairingStore.constantTimeEqual("abc", "abcd"))
    }

    func testQRCodeFromRealServerAndSingleUseToken() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = EcoSyncProtocol.preferredPort
        config.idleTimeout = 10.0
        config.enableSystemMonitors = false
        config.enableBonjour = false

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        XCTAssertGreaterThan(server.boundPort, 0)
        let expectedHost = QRCodeGenerator.primaryWiFiIPv4() ?? "127.0.0.1"
        let token = store.openPairingWindow()

        let qrPayload = PairingQRPayload(
            v: EcoSyncProtocol.version,
            deviceId: store.macDeviceId,
            deviceName: store.macDeviceName,
            host: expectedHost,
            port: server.boundPort,
            certFingerprint: certBundle.fingerprint,
            pairToken: token
        )
        let json = try QRCodeGenerator.encodePayload(qrPayload)
        let ciImage = try XCTUnwrap(QRCodeGenerator.generateCIImage(from: json, scale: 10.0))

        let detector = try XCTUnwrap(CIDetector(
            ofType: CIDetectorTypeQRCode,
            context: nil,
            options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]
        ))
        let features = detector.features(in: ciImage).compactMap { $0 as? CIQRCodeFeature }
        let decodedString = try XCTUnwrap(features.first?.messageString)
        let decoded = try JSONDecoder().decode(PairingQRPayload.self, from: Data(decodedString.utf8))

        XCTAssertEqual(decoded.port, server.boundPort)
        XCTAssertGreaterThan(decoded.port, 0)
        XCTAssertEqual(decoded.host, expectedHost)
        XCTAssertEqual(decoded.certFingerprint, certBundle.fingerprint)

        // Token works for exactly one pairing
        let c1 = try await LoopbackClient.connect(port: decoded.port, expectedFingerprint: decoded.certFingerprint)
        try await c1.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-qr-1", deviceName: "Galaxy S23", platform: "android", appVersion: "0.1.0",
            pairToken: decoded.pairToken, deviceSecret: nil
        )))
        let pairOk: Envelope<PairOkPayload> = try await c1.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(pairOk.type, .pairOk)
        c1.close()

        // Second pairing with same decoded token must be rejected
        let c2 = try await LoopbackClient.connect(port: decoded.port, expectedFingerprint: decoded.certFingerprint)
        try await c2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-qr-2", deviceName: "Other", platform: "android", appVersion: "0.1.0",
            pairToken: decoded.pairToken, deviceSecret: nil
        )))
        let err: Envelope<ErrorPayload> = try await c2.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "INVALID_TOKEN")
        c2.close()
    }

    func testPreferredPortBusyFallsBackToAnotherPortInQR() throws {
        // Hold preferred port 8765 with a raw NWListener (no SO_REUSEPORT conflict if bound)
        let blockerParams = NWParameters.tcp
        let blocker = try NWListener(using: blockerParams, on: NWEndpoint.Port(rawValue: EcoSyncProtocol.preferredPort)!)
        let blockerReady = DispatchSemaphore(value: 0)
        blocker.stateUpdateHandler = { state in
            if case .ready = state { blockerReady.signal() }
            if case .failed = state { blockerReady.signal() }
        }
        blocker.start(queue: .global())
        _ = blockerReady.wait(timeout: .now() + 2.0)
        defer { blocker.cancel() }

        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = EcoSyncProtocol.preferredPort
        config.enableSystemMonitors = false
        config.enableBonjour = false

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        XCTAssertGreaterThan(server.boundPort, 0)
        XCTAssertNotEqual(server.boundPort, EcoSyncProtocol.preferredPort)

        let token = store.openPairingWindow()
        let qrPayload = PairingQRPayload(
            v: EcoSyncProtocol.version,
            deviceId: store.macDeviceId,
            deviceName: store.macDeviceName,
            host: QRCodeGenerator.primaryWiFiIPv4() ?? "127.0.0.1",
            port: server.boundPort,
            certFingerprint: certBundle.fingerprint,
            pairToken: token
        )
        let json = try QRCodeGenerator.encodePayload(qrPayload)
        let ciImage = try XCTUnwrap(QRCodeGenerator.generateCIImage(from: json, scale: 10.0))
        let detector = try XCTUnwrap(CIDetector(
            ofType: CIDetectorTypeQRCode,
            context: nil,
            options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]
        ))
        let decodedString = try XCTUnwrap((detector.features(in: ciImage).first as? CIQRCodeFeature)?.messageString)
        let decoded = try JSONDecoder().decode(PairingQRPayload.self, from: Data(decodedString.utf8))
        XCTAssertEqual(decoded.port, server.boundPort)
    }

    func testClosingPairWindowInvalidatesToken() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let token = store.openPairingWindow()
        store.closePairingWindow(reason: "user_closed")
        XCTAssertFalse(store.isPairingWindowOpen)

        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-closed", deviceName: "Galaxy", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let err: Envelope<ErrorPayload> = try await client.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "INVALID_TOKEN")
        client.close()
    }

    func testReopeningPairWindowProducesDifferentToken() {
        let store = makeStore()
        let t1 = store.openPairingWindow()
        store.closePairingWindow(reason: "user_closed")
        let t2 = store.openPairingWindow()
        XCTAssertNotEqual(t1, t2)
    }

    // MARK: - Phase 2 Tests (Clipboard & File Transfer)

    func testBinaryChunkCodecRoundTripAndSanitization() {
        let id = UUID()
        let payload = Data("hello-chunk-bytes".utf8)
        let encoded = BinaryChunkCodec.encode(transferId: id, offset: 98_304, chunk: payload)
        let decoded = BinaryChunkCodec.decode(encoded)
        XCTAssertEqual(decoded?.transferId, id)
        XCTAssertEqual(decoded?.offset, 98_304)
        XCTAssertEqual(decoded?.chunk, payload)
        XCTAssertEqual(BinaryChunkCodec.sanitizeFileName("../../evil/photo.jpg"), "photo.jpg")
        XCTAssertEqual(BinaryChunkCodec.sanitizeFileName("...secret\u{0007}\nfile.txt"), "secretfile.txt")
        let longName = String(repeating: "a", count: 200) + ".pdf"
        let sanitizedLong = BinaryChunkCodec.sanitizeFileName(longName)
        XCTAssertLessThanOrEqual(sanitizedLong.count, 128)
        XCTAssertTrue(sanitizedLong.hasSuffix(".pdf"))
    }

    @MainActor
    func testClipboardMonitorSkipsSensitivePasteboardTypes() {
        let pb = NSPasteboard.withUniqueName()
        defer { pb.releaseGlobally() }

        let monitor = ClipboardMonitor(selfDeviceId: "mac-test", pasteboard: pb)
        monitor.isEnabled = true
        var sentPayloads: [ClipSetPayload] = []
        monitor.onLocalClipboardChanged = { sentPayloads.append($0) }

        for sensitiveType in [
            "org.nspasteboard.ConcealedType",
            "org.nspasteboard.TransientType",
            "org.nspasteboard.AutoGeneratedType",
            "com.agilebits.onepassword",
        ] {
            pb.clearContents()
            let item = NSPasteboardItem()
            item.setString("super-secret-password", forType: .string)
            item.setData(Data([0x01]), forType: NSPasteboard.PasteboardType(sensitiveType))
            pb.writeObjects([item])
            monitor.pollPasteboard()
            XCTAssertTrue(sentPayloads.isEmpty, "Should not send clipboard with \(sensitiveType)")
        }

        // Normal item IS sent
        pb.clearContents()
        pb.setString("normal clipboard text", forType: .string)
        monitor.pollPasteboard()
        XCTAssertEqual(sentPayloads.count, 1)
    }

    func testFileTransferRejectsInvalidChunksDeletesTempAndChecksCaps() throws {
        let fm = FileManager.default
        let tempDir = fm.temporaryDirectory.appendingPathComponent("ecosync_ft_temp_\(UUID().uuidString)", isDirectory: true)
        let destDir = fm.temporaryDirectory.appendingPathComponent("ecosync_ft_dest_\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer {
            try? fm.removeItem(at: tempDir)
            try? fm.removeItem(at: destDir)
        }

        // Create stale temp file -> must be removed on init
        let stale = tempDir.appendingPathComponent("ecosync_stale.part")
        fm.createFile(atPath: stale.path, contents: Data([1, 2, 3]))
        XCTAssertTrue(fm.fileExists(atPath: stale.path))

        let ftm = FileTransferManager(
            destinationDir: destDir,
            tempDir: tempDir,
            maxInFlightBytes: 100,
            freeSpaceProvider: { 100_000_000 } // 100 MB free
        )
        XCTAssertFalse(fm.fileExists(atPath: stale.path), "Stale .part file must be deleted on init")

        // Out-of-bounds chunk -> rejected and temp file deleted
        let tx1 = UUID()
        let offer1 = FileOfferPayload(transferId: tx1.uuidString.lowercased(), fileName: "a.bin", sizeBytes: 10, mimeType: "application/octet-stream", sha256: String(repeating: "0", count: 64))
        guard case .success = ftm.handleOffer(offer1) else { return XCTFail("Expected offer1 accept") }
        let part1 = tempDir.appendingPathComponent("ecosync_\(tx1.uuidString).part")
        XCTAssertTrue(fm.fileExists(atPath: part1.path))

        // Chunk exceeding declared size (offset 0, len 11 > 10)
        let badChunk = BinaryChunkCodec.encode(transferId: tx1, offset: 0, chunk: Data(repeating: 0x41, count: 11))
        XCTAssertFalse(ftm.handleBinaryChunk(badChunk))
        XCTAssertFalse(fm.fileExists(atPath: part1.path), "Temp file must be deleted on invalid chunk")

        // Overlapping / non-sequential chunk -> rejected and temp file deleted
        let tx2 = UUID()
        let offer2 = FileOfferPayload(transferId: tx2.uuidString.lowercased(), fileName: "b.bin", sizeBytes: 10, mimeType: "application/octet-stream", sha256: String(repeating: "0", count: 64))
        guard case .success = ftm.handleOffer(offer2) else { return XCTFail("Expected offer2 accept") }
        XCTAssertTrue(ftm.handleBinaryChunk(BinaryChunkCodec.encode(transferId: tx2, offset: 0, chunk: Data(repeating: 0x41, count: 5))))
        XCTAssertFalse(ftm.handleBinaryChunk(BinaryChunkCodec.encode(transferId: tx2, offset: 2, chunk: Data(repeating: 0x42, count: 3))))
        let part2 = tempDir.appendingPathComponent("ecosync_\(tx2.uuidString).part")
        XCTAssertFalse(fm.fileExists(atPath: part2.path), "Temp file must be deleted on overlapping chunk")

        // In-flight cap exceeded -> rejected with busy
        let tx3 = UUID()
        let offer3 = FileOfferPayload(transferId: tx3.uuidString.lowercased(), fileName: "c.bin", sizeBytes: 80, mimeType: "application/octet-stream", sha256: String(repeating: "0", count: 64))
        guard case .success = ftm.handleOffer(offer3) else { return XCTFail("Expected offer3 accept") }
        let tx4 = UUID()
        let offer4 = FileOfferPayload(transferId: tx4.uuidString.lowercased(), fileName: "d.bin", sizeBytes: 30, mimeType: "application/octet-stream", sha256: String(repeating: "0", count: 64))
        guard case .failure(let rej) = ftm.handleOffer(offer4) else { return XCTFail("Expected in-flight cap rejection") }
        XCTAssertEqual(rej.reason, "busy")

        // Cancel deletes temp file
        ftm.cancelAll()
        let part3 = tempDir.appendingPathComponent("ecosync_\(tx3.uuidString).part")
        XCTAssertFalse(fm.fileExists(atPath: part3.path), "Temp file must be deleted on cancelAll")

        // Free disk space check
        let lowSpaceFtm = FileTransferManager(
            destinationDir: destDir,
            tempDir: tempDir,
            maxInFlightBytes: 1_000_000,
            freeSpaceProvider: { 10_000_000 } // 10 MB < 64 MB headroom
        )
        let offerLow = FileOfferPayload(transferId: UUID().uuidString.lowercased(), fileName: "e.bin", sizeBytes: 100, mimeType: "application/octet-stream", sha256: String(repeating: "0", count: 64))
        guard case .failure(let lowRej) = lowSpaceFtm.handleOffer(offerLow) else { return XCTFail("Expected insufficient_space rejection") }
        XCTAssertEqual(lowRej.reason, "insufficient_space")
    }

    // MARK: - Phase 3 Tests (Notifications, Quick Replies & Call Controls)

    @MainActor
    func testNotificationBridgePostReplyDismissAndCallAction() {
        let presenter = MockNotificationPresenter()
        let bridge = NotificationBridge(presenter: presenter)

        let msg = NotifPostPayload(
            notifId: "n-1",
            packageName: "com.whatsapp",
            appName: "WhatsApp",
            title: "Alex",
            text: "Coffee?",
            timestampMs: 1_700_000_000,
            canReply: true,
            replyLabel: "Reply",
            isCall: false
        )

        // When disabled, notifications are ignored
        bridge.handleInboundPost(msg)
        XCTAssertTrue(presenter.posted.isEmpty)

        // Muted package is filtered out even when enabled
        bridge.isEnabled = true
        bridge.mutedPackages = ["com.whatsapp"]
        bridge.handleInboundPost(msg)
        XCTAssertTrue(presenter.posted.isEmpty)
        bridge.mutedPackages = []

        // Enable and receive notification + incoming call
        bridge.handleInboundPost(msg)
        XCTAssertEqual(presenter.posted.count, 1)
        XCTAssertEqual(bridge.activeNotifications.count, 1)

        var sentReply: NotifReplyPayload?
        bridge.onSendReply = { sentReply = $0 }
        bridge.sendReply(notifId: "n-1", replyText: "Yes!")
        XCTAssertEqual(sentReply?.replyText, "Yes!")

        var sentDismiss: NotifDismissPayload?
        bridge.onSendDismiss = { sentDismiss = $0 }
        bridge.dismissFromMac(notifId: "n-1")
        XCTAssertEqual(sentDismiss?.notifId, "n-1")
        XCTAssertTrue(bridge.activeNotifications.isEmpty)
        XCTAssertTrue(presenter.removedIds.contains("n-1"))

        let call = NotifPostPayload(
            notifId: "c-1",
            packageName: "com.samsung.android.dialer",
            appName: "Phone",
            title: "Mom",
            text: "Incoming voice call",
            timestampMs: 1_700_000_100,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "ringing",
            callConnectedAtMs: nil
        )
        bridge.handleInboundPost(call)
        XCTAssertEqual(bridge.activeCall?.notifId, "c-1")
        XCTAssertEqual(bridge.activeCall?.callState, "ringing")

        var sentCallAction: CallActionPayload?
        bridge.onSendCallAction = { sentCallAction = $0 }
        bridge.sendCallAction(notifId: "c-1", action: "answer")
        XCTAssertEqual(sentCallAction?.action, "answer")
        XCTAssertEqual(bridge.activeCall?.callState, "connecting")

        let connectedAt: Int64 = 1_700_000_000_000
        let activeCallUpdate = NotifPostPayload(
            notifId: "c-1",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Mom",
            text: "Ongoing call",
            timestampMs: connectedAt,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "active",
            callConnectedAtMs: connectedAt,
            callElapsedMs: 12_000
        )
        bridge.handleInboundPost(activeCallUpdate)
        XCTAssertEqual(bridge.activeCall?.callState, "active")
        // Verify clock-skew-free anchor: nowProvider is used against callElapsedMs when present,
        // or test explicit connectedAt formatting directly:
        XCTAssertEqual(
            CallDurationFormatter.format(since: connectedAt, now: Date(timeIntervalSince1970: 1_700_000_065)),
            "01:05"
        )

        bridge.sendCallAction(notifId: "c-1", action: "end")
        XCTAssertEqual(bridge.activeCall?.callState, "ending")
        bridge.handleCallActionResult(CallActionResultPayload(notifId: "c-1", action: "end", ok: true, error: nil))
        bridge.handleInboundDismiss(NotifDismissPayload(notifId: "c-1"))
        XCTAssertNil(bridge.activeCall)
    }

    @MainActor
    func testCallActionFailureRevertsStateAndSurfacesError() {
        let presenter = MockNotificationPresenter()
        var fakeNow = Date(timeIntervalSince1970: 1_700_000_100)
        let bridge = NotificationBridge(presenter: presenter, nowProvider: { fakeNow })
        bridge.isEnabled = true

        // Incoming -> active for 25s
        bridge.handleInboundPost(NotifPostPayload(
            notifId: "c-fail",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Alex",
            text: "",
            timestampMs: 1_700_000_075_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "active",
            callConnectedAtMs: 1_700_000_075_000,
            callElapsedMs: 25_000
        ))
        XCTAssertEqual(bridge.activeCall?.callConnectedAtMs, 1_700_000_075_000)

        // Repeated update with minor jitter (<1.5s) does NOT reset anchor
        fakeNow = Date(timeIntervalSince1970: 1_700_000_105)
        bridge.handleInboundPost(NotifPostPayload(
            notifId: "c-fail",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Alex",
            text: "",
            timestampMs: 1_700_000_075_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "active",
            callConnectedAtMs: 1_700_000_075_000,
            callElapsedMs: 29_500
        ))
        XCTAssertEqual(bridge.activeCall?.callConnectedAtMs, 1_700_000_075_000)

        // End fails on phone -> stays active and shows error message
        bridge.sendCallAction(notifId: "c-fail", action: "end")
        XCTAssertEqual(bridge.activeCall?.callState, "ending")
        bridge.handleCallActionResult(CallActionResultPayload(
            notifId: "c-fail",
            action: "end",
            ok: false,
            error: "TelecomManager.endCall returned false"
        ))
        XCTAssertEqual(bridge.activeCall?.callState, "active")
        XCTAssertEqual(bridge.callStatusMessage, "TelecomManager.endCall returned false")
        XCTAssertEqual(bridge.history.first?.outcomeBadge, "Active")

        // Real dismiss arrives later -> final duration matches 105s - 75s = 30s
        bridge.handleInboundDismiss(NotifDismissPayload(notifId: "c-fail"))
        XCTAssertNil(bridge.activeCall)
        XCTAssertEqual(bridge.history.first?.outcomeBadge, "Answered · 00:30")
    }

    @MainActor
    func testNotificationAndCallHistoryTracksAnsweredDeclinedAndMissedCalls() {
        let presenter = MockNotificationPresenter()
        var fakeNow = Date(timeIntervalSince1970: 1_700_000_000)
        let bridge = NotificationBridge(presenter: presenter, nowProvider: { fakeNow })
        bridge.isEnabled = true

        // 1. Answered call -> active for 65s -> ended -> "Answered · 01:05"
        let c1 = NotifPostPayload(
            notifId: "call-ans",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Alex",
            text: "Incoming call",
            timestampMs: 1_700_000_000_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "ringing",
            callConnectedAtMs: nil
        )
        bridge.handleInboundPost(c1)
        bridge.sendCallAction(notifId: "call-ans", action: "answer")
        bridge.handleInboundPost(NotifPostPayload(
            notifId: "call-ans",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Alex",
            text: "Ongoing call",
            timestampMs: 1_700_000_000_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "active",
            callConnectedAtMs: 1_700_000_000_000
        ))
        fakeNow = Date(timeIntervalSince1970: 1_700_000_065)
        bridge.handleInboundDismiss(NotifDismissPayload(notifId: "call-ans"))
        XCTAssertEqual(bridge.history.first(where: { $0.notifId == "call-ans" })?.outcomeBadge, "Answered · 01:05")

        // 2. Declined call -> "Declined"
        let c2 = NotifPostPayload(
            notifId: "call-dec",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Sam",
            text: "Incoming call",
            timestampMs: 1_700_000_100_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "ringing",
            callConnectedAtMs: nil
        )
        bridge.handleInboundPost(c2)
        bridge.sendCallAction(notifId: "call-dec", action: "decline")
        bridge.handleCallActionResult(CallActionResultPayload(notifId: "call-dec", action: "decline", ok: true, error: nil))
        bridge.handleInboundDismiss(NotifDismissPayload(notifId: "call-dec"))
        XCTAssertEqual(bridge.history.first(where: { $0.notifId == "call-dec" })?.outcomeBadge, "Declined")

        // 3. Missed call (ringing removed without answer or decline) -> "Missed Call"
        let c3 = NotifPostPayload(
            notifId: "call-miss",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Mom",
            text: "Incoming call",
            timestampMs: 1_700_000_200_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "ringing",
            callConnectedAtMs: nil
        )
        bridge.handleInboundPost(c3)
        bridge.handleInboundDismiss(NotifDismissPayload(notifId: "call-miss"))
        XCTAssertEqual(bridge.history.first(where: { $0.notifId == "call-miss" })?.outcomeBadge, "Missed Call")

        // 4. Message replied -> "Replied"
        let msg = NotifPostPayload(
            notifId: "msg-1",
            packageName: "com.whatsapp",
            appName: "WhatsApp",
            title: "Priya",
            text: "On my way",
            timestampMs: 1_700_000_300_000,
            canReply: true,
            replyLabel: "Reply",
            isCall: false
        )
        bridge.handleInboundPost(msg)
        bridge.sendReply(notifId: "msg-1", replyText: "See you soon")
        XCTAssertEqual(bridge.history.first(where: { $0.notifId == "msg-1" })?.outcomeBadge, "Replied")
    }

    func testServerRoutesNotifPostReplyDismissAndCallActionOverLoopback() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        var receivedPost: NotifPostPayload?
        var receivedDismiss: NotifDismissPayload?
        var receivedCallResult: CallActionResultPayload?
        server.onNotifPost = { receivedPost = $0 }
        server.onNotifDismiss = { receivedDismiss = $0 }
        server.onCallActionResult = { receivedCallResult = $0 }

        let (client, _) = try await pairClient(server: server, store: store)

        let post = NotifPostPayload(
            notifId: "notif-abc",
            packageName: "com.whatsapp",
            appName: "WhatsApp",
            title: "Sam",
            text: "Ping",
            timestampMs: 1_700_000_000,
            canReply: true,
            replyLabel: "Reply",
            isCall: false
        )
        try await client.send(Envelope(type: .notifPost, payload: post))
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedPost, post)

        server.sendNotifReply(NotifReplyPayload(notifId: "notif-abc", replyText: "Pong!"))
        let replyEnv: Envelope<NotifReplyPayload> = try await client.receive(Envelope<NotifReplyPayload>.self)
        XCTAssertEqual(replyEnv.type, .notifReply)
        XCTAssertEqual(replyEnv.payload.replyText, "Pong!")

        server.sendCallAction(CallActionPayload(notifId: "call-1", action: "decline"))
        let callEnv: Envelope<CallActionPayload> = try await client.receive(Envelope<CallActionPayload>.self)
        XCTAssertEqual(callEnv.type, .callAction)
        XCTAssertEqual(callEnv.payload.action, "decline")

        try await client.send(Envelope(type: .callActionResult, payload: CallActionResultPayload(
            notifId: "call-1",
            action: "decline",
            ok: true,
            error: nil
        )))
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedCallResult?.ok, true)

        try await client.send(Envelope(type: .notifDismiss, payload: NotifDismissPayload(notifId: "notif-abc")))
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedDismiss?.notifId, "notif-abc")
        client.close()
    }

    func testDeviceControlApplyAndRoutingOverLoopback() async throws {
        let controller = MockSystemDeviceController()
        let (volState, volErr) = controller.applyControl(DeviceControlPayload(target: "volume", value: 1.5))
        XCTAssertNil(volErr)
        XCTAssertEqual(volState.volume, 1.0, accuracy: 0.001)

        let (muteState, muteErr) = controller.applyControl(DeviceControlPayload(target: "mute", boolValue: true))
        XCTAssertNil(muteErr)
        XCTAssertTrue(muteState.muted)

        let (brightState, brightErr) = controller.applyControl(DeviceControlPayload(target: "brightness", value: -0.2))
        XCTAssertNil(brightErr)
        XCTAssertEqual(brightState.brightness ?? -1, 0.0, accuracy: 0.001)

        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        var receivedControl: DeviceControlPayload?
        var receivedState: DeviceStatePayload?
        server.onDeviceControl = { receivedControl = $0 }
        server.onDeviceState = { receivedState = $0 }

        let (client, _) = try await pairClient(server: server, store: store)

        try await client.send(Envelope(type: .deviceControl, payload: DeviceControlPayload(target: "brightness", value: 0.72)))
        try await client.send(Envelope(type: .deviceState, payload: DeviceStatePayload(
            volume: 0.4,
            muted: false,
            brightness: nil,
            ringerMode: "vibrate",
            batteryPercent: 84,
            isCharging: true
        )))
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedControl?.target, "brightness")
        XCTAssertEqual(receivedControl?.value ?? 0, 0.72, accuracy: 0.001)
        XCTAssertEqual(receivedState?.ringerMode, "vibrate")
        XCTAssertEqual(receivedState?.batteryPercent, 84)
        XCTAssertEqual(receivedState?.isCharging, true)

        server.sendDeviceControl(DeviceControlPayload(target: "ringer_mode", stringValue: "vibrate"))
        let outboundCtrl: Envelope<DeviceControlPayload> = try await client.receive(Envelope<DeviceControlPayload>.self)
        XCTAssertEqual(outboundCtrl.type, .deviceControl)
        XCTAssertEqual(outboundCtrl.payload.stringValue, "vibrate")

        var receivedWallpaper: WallpaperSyncPayload?
        server.onWallpaperSync = { receivedWallpaper = $0 }
        let sampleB64 = Data([0xFF, 0xD8, 0xFF, 0xE0]).base64EncodedString()
        try await client.send(Envelope(type: .wallpaperSync, payload: WallpaperSyncPayload(
            imageBase64: sampleB64,
            sha256: "abc123"
        )))
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedWallpaper?.imageBase64, sampleB64)

        var receivedApps: AppsListPayload?
        server.onAppsList = { receivedApps = $0 }
        try await client.send(Envelope(type: .appsList, payload: AppsListPayload(
            replace: true,
            apps: [PhoneAppInfoPayload(packageName: "com.whatsapp", appName: "WhatsApp", iconBase64: sampleB64)]
        )))
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedApps?.apps.first?.packageName, "com.whatsapp")

        server.sendLaunchApp(LaunchAppPayload(packageName: "com.whatsapp"))
        let launchEnv: Envelope<LaunchAppPayload> = try await client.receive(Envelope<LaunchAppPayload>.self)
        XCTAssertEqual(launchEnv.type, .launchApp)
        XCTAssertEqual(launchEnv.payload.packageName, "com.whatsapp")
        client.close()
    }

    func testClipSetSyncAndLoopPrevention() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        var receivedClips: [ClipSetPayload] = []
        server.onClipReceived = { receivedClips.append($0) }

        let (client, _) = try await pairClient(server: server, store: store)
        let text = "Hello from Galaxy S23"
        let sha = ClipboardMonitor.sha256Hex(Data(text.utf8))
        let clip = ClipSetPayload(mimeType: "text/plain", text: text, sha256: sha, originDeviceId: "android-1")
        try await client.send(Envelope(type: .clipSet, payload: clip))

        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receivedClips.count, 1)
        XCTAssertEqual(receivedClips.first?.text, text)

        // Loop prevention: self-originated clip must be ignored
        let selfClip = ClipSetPayload(mimeType: "text/plain", text: text, sha256: sha, originDeviceId: store.macDeviceId)
        await MainActor.run {
            let monitor = ClipboardMonitor(selfDeviceId: store.macDeviceId)
            XCTAssertFalse(monitor.applyRemoteClipboard(selfClip))
        }
        client.close()
    }

    func testInboundFileTransferOfferChunksAndSha256Verification() async throws {
        let tempDest = FileManager.default.temporaryDirectory.appendingPathComponent("ecosync_test_dest_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDest) }

        let store = makeStore()
        let ftm = FileTransferManager(destinationDir: tempDest)
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            fileTransferManager: ftm,
            config: config
        )
        try server.start()
        defer { server.stop() }

        let (client, _) = try await pairClient(server: server, store: store)

        // 120 KB payload split into 48 KB chunks
        let fileData = Data((0..<122_880).map { UInt8($0 & 0xFF) })
        let expectedSha = ClipboardMonitor.sha256Hex(fileData)
        let transferId = UUID()

        try await client.send(Envelope(type: .fileOffer, payload: FileOfferPayload(
            transferId: transferId.uuidString.lowercased(),
            fileName: "sample.bin",
            sizeBytes: Int64(fileData.count),
            mimeType: "application/octet-stream",
            sha256: expectedSha
        )))
        let accept: Envelope<FileAcceptPayload> = try await client.receive(Envelope<FileAcceptPayload>.self)
        XCTAssertEqual(accept.type, .fileAccept)

        var offset = 0
        while offset < fileData.count {
            let end = min(offset + EcoSyncProtocol.maxFileChunkBytes, fileData.count)
            let frame = BinaryChunkCodec.encode(transferId: transferId, offset: UInt64(offset), chunk: fileData[offset..<end])
            try await client.sendBinary(frame)
            offset = end
        }

        try await client.send(Envelope(type: .fileComplete, payload: FileCompletePayload(
            transferId: transferId.uuidString.lowercased(),
            sha256: expectedSha,
            ok: true
        )))

        try await Task.sleep(nanoseconds: 250_000_000)
        let savedFile = tempDest.appendingPathComponent("sample.bin")
        XCTAssertTrue(FileManager.default.fileExists(atPath: savedFile.path))
        let savedBytes = try Data(contentsOf: savedFile)
        XCTAssertEqual(savedBytes, fileData)
        client.close()
    }

    @MainActor
    func testHideMessageContentDefaultsOnAndRedactsPopupAndHistory() {
        final class SpyPresenter: NotificationPresenting {
            var posted: [NotifPostPayload] = []
            func requestAuthorizationIfNeeded() {}
            func postNotification(_ notif: NotifPostPayload) { posted.append(notif) }
            func removeNotification(notifId: String) {}
            func removeAllMirrored() {}
        }

        let presenter = SpyPresenter()
        let bridge = NotificationBridge(presenter: presenter)
        bridge.isEnabled = true
        XCTAssertTrue(bridge.hideMessageContent)

        let msg = NotifPostPayload(
            notifId: "n-priv-1",
            packageName: "com.whatsapp",
            appName: "WhatsApp",
            title: "Alex",
            text: "Secret message body",
            timestampMs: 1_700_000_000_000,
            canReply: true,
            replyLabel: "Reply",
            isCall: false,
            callState: nil,
            callConnectedAtMs: nil,
            callElapsedMs: nil
        )
        bridge.handleInboundPost(msg)
        XCTAssertEqual(presenter.posted.last?.appName, "WhatsApp")
        XCTAssertEqual(presenter.posted.last?.title, "Alex")
        XCTAssertEqual(presenter.posted.last?.text, "")
        XCTAssertEqual(bridge.history.first?.appName, "WhatsApp")
        XCTAssertEqual(bridge.history.first?.title, "Alex")
        XCTAssertEqual(bridge.history.first?.body, "")

        bridge.hideMessageContent = false
        bridge.handleInboundPost(msg)
        XCTAssertEqual(presenter.posted.last?.text, "Secret message body")
        XCTAssertEqual(bridge.history.first?.body, "Secret message body")
    }

    func testSharedLinkValidatorAllowsOnlyHttpAndHttps() {
        XCTAssertEqual(SharedLinkValidator.validatedHttpUrl(from: "https://example.com/path?a=1")?.absoluteString, "https://example.com/path?a=1")
        XCTAssertEqual(SharedLinkValidator.validatedHttpUrl(from: "  http://192.168.1.5:8080  ")?.absoluteString, "http://192.168.1.5:8080")
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "file:///etc/passwd"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "javascript:alert(1)"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "smb://server/share"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "data:text/html,<script>alert(1)</script>"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "mailto:user@example.com"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "tel:+1234567890"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "https://example.com extra text"))
        XCTAssertNil(SharedLinkValidator.validatedHttpUrl(from: "https://"))
    }

    func testRestartListenerDebouncesMultipleRapidCalls() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0.35

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        server.restartListener()
        try await Task.sleep(nanoseconds: 50_000_000)
        server.restartListener()
        try await Task.sleep(nanoseconds: 50_000_000)
        server.restartListener()

        try await Task.sleep(nanoseconds: 650_000_000)
        XCTAssertEqual(server.restartCount, 1)
        XCTAssertGreaterThan(server.boundPort, 0)
    }

    func testRestartListenerRetriesPreferredPortAndFallsBackWhenStillBusy() async throws {
        let blocker = try NWListener(using: .tcp, on: .any)
        blocker.newConnectionHandler = { _ in }
        let readyExp = expectation(description: "blocker ready")
        blocker.stateUpdateHandler = { state in
            if case .ready = state { readyExp.fulfill() }
        }
        blocker.start(queue: .global())
        await fulfillment(of: [readyExp], timeout: 3.0)
        defer { blocker.cancel() }
        let busyPort = blocker.port!.rawValue

        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = busyPort
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0.05
        config.preferredPortRetryTimeout = 0.35
        config.preferredPortRetryInterval = 0.1

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        server.restartListener()
        try await Task.sleep(nanoseconds: 800_000_000)
        XCTAssertGreaterThan(server.boundPort, 0)
        XCTAssertNotEqual(server.boundPort, busyPort)
    }

    func testRestartListenerRebindsPreferredPortWhenPortBecomesFreeDuringRetry() async throws {
        let probe = try NWListener(using: .tcp, on: .any)
        probe.newConnectionHandler = { _ in }
        let probeReady = expectation(description: "probe ready")
        probe.stateUpdateHandler = { state in
            if case .ready = state { probeReady.fulfill() }
        }
        probe.start(queue: .global())
        await fulfillment(of: [probeReady], timeout: 3.0)
        let targetPort = probe.port!.rawValue

        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = targetPort
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0.05
        config.preferredPortRetryTimeout = 1.5
        config.preferredPortRetryInterval = 0.15

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        // Trigger restart while probe still holds targetPort, then release probe mid-retry
        server.restartListener()
        try await Task.sleep(nanoseconds: 250_000_000)
        probe.cancel()
        try await Task.sleep(nanoseconds: 700_000_000)
        XCTAssertEqual(server.boundPort, targetPort)
    }

    @MainActor
    func testCallHudRendersHeaderCallerAndTimerForRingingActiveAndEndingWithHideContentOnAndOff() throws {
        final class SpyPresenter: NotificationPresenting {
            var posted: [NotifPostPayload] = []
            func requestAuthorizationIfNeeded() {}
            func postNotification(_ notif: NotifPostPayload) { posted.append(notif) }
            func removeNotification(notifId: String) {}
            func removeAllMirrored() {}
        }

        let fixedNow = Date(timeIntervalSince1970: 1_700_000_065) // +65s => "01:05"
        let connectedAtMs = Int64(1_700_000_000) * 1000

        for hideContent in [true, false] {
            let presenter = SpyPresenter()
            let bridge = NotificationBridge(presenter: presenter, nowProvider: { fixedNow })
            bridge.isEnabled = true
            bridge.hideMessageContent = hideContent
            bridge.showCallerIdentity = true

            for state in ["ringing", "active", "ending"] {
                let call = NotifPostPayload(
                    notifId: "call-hud-\(state)-\(hideContent)",
                    packageName: "com.samsung.android.incallui",
                    appName: "Phone",
                    title: "Alex Morgan",
                    text: state == "ringing" ? "Incoming call" : "01:05",
                    timestampMs: connectedAtMs,
                    canReply: false,
                    replyLabel: nil,
                    isCall: true,
                    callState: state,
                    callConnectedAtMs: state == "ringing" ? nil : connectedAtMs,
                    callElapsedMs: state == "ringing" ? nil : 65_000
                )
                bridge.handleInboundPost(call)
                let activeCall = try XCTUnwrap(bridge.activeCall)
                XCTAssertEqual(activeCall.title, "Alex Morgan")
                XCTAssertEqual(bridge.history.first?.title, "Alex Morgan")
                if state == "ringing" {
                    XCTAssertEqual(presenter.posted.last?.title, "Alex Morgan")
                }

                let model = FloatingCallBannerModel(
                    call: activeCall,
                    statusMessage: nil,
                    showCallerIdentity: bridge.showCallerIdentity,
                    fixedNowForTesting: fixedNow,
                    onAction: { _ in }
                )
                let view = FloatingCallBannerView(model: model)
                XCTAssertEqual(view.displayCallerName, "Alex Morgan")
                if state == "active" {
                    XCTAssertEqual(view.displayHeader, "Active Call · Phone")
                    XCTAssertEqual(view.displayDurationText(at: fixedNow), "01:05")
                } else if state == "ending" {
                    XCTAssertEqual(view.displayHeader, "Ending · Phone")
                    XCTAssertEqual(view.displayDurationText(at: fixedNow), "01:05")
                } else {
                    XCTAssertEqual(view.displayHeader, "Incoming Call · Phone")
                    XCTAssertNil(view.displayDurationText(at: fixedNow))
                }

                let renderer = ImageRenderer(content: view.background(Color.black))
                renderer.scale = 1.0
                let cgImage = try XCTUnwrap(renderer.cgImage)
                XCTAssertGreaterThanOrEqual(cgImage.width, 356)
                XCTAssertGreaterThanOrEqual(cgImage.height, 70)

                // Verify middle text region (x in 80..<240) has rendered foreground pixels (not blank)
                let data = try XCTUnwrap(cgImage.dataProvider?.data)
                let ptr = CFDataGetBytePtr(data)!
                let bytesPerRow = cgImage.bytesPerRow
                let bpp = cgImage.bitsPerPixel / 8
                var nonBlackMiddlePixels = 0
                for y in 16..<(cgImage.height - 16) {
                    for x in 80..<240 {
                        let offset = y * bytesPerRow + x * bpp
                        let r = ptr[offset]
                        let g = ptr[offset + 1]
                        let b = ptr[offset + 2]
                        if r > 20 || g > 20 || b > 20 {
                            nonBlackMiddlePixels += 1
                        }
                    }
                }
                XCTAssertGreaterThan(nonBlackMiddlePixels, 100, "Middle HUD region was blank for state=\(state) hideContent=\(hideContent)")
            }
        }
    }

    func testAsciiBonjourNameNormalizesCurlyApostrophe() {
        XCTAssertEqual(
            EcoSyncServer.asciiBonjourName(from: "mukund’s MacBook Air", fallbackId: "7b2f78b9"),
            "mukund's MacBook Air"
        )
        XCTAssertEqual(
            EcoSyncServer.asciiBonjourName(from: "   ", fallbackId: "7b2f78b9-1234"),
            "EcoSync-7b2f78b9"
        )
    }

    func testRestartPolicyDoesNotRestartWhenAddressesUnchangedAndListenerReady() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0.05

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        XCTAssertTrue(server.isListenerReady)
        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: ["10.78.254.141"],
            currentAddresses: ["10.78.254.141"]
        )
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(server.restartCount, 0)
    }

    func testRestartPolicyRestartsWhenAddressesChangeOrListenerFailed() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0.05

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: ["10.78.254.141"],
            currentAddresses: ["10.78.254.200"]
        )
        try await Task.sleep(nanoseconds: 250_000_000)
        XCTAssertEqual(server.restartCount, 1)

        server.simulateFailedListenerForTesting()
        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: ["10.78.254.200"],
            currentAddresses: ["10.78.254.200"]
        )
        try await Task.sleep(nanoseconds: 250_000_000)
        XCTAssertEqual(server.restartCount, 2)
        XCTAssertTrue(server.isListenerReady)
    }

    func testStopListenerSendsServerRestartErrorBeforeClosing() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0.05

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        let (client, _) = try await pairClient(server: server, store: store)
        server.restartListener()

        let err: Envelope<ErrorPayload> = try await client.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(err.type, .error)
        XCTAssertEqual(err.payload.code, "SERVER_RESTART")
        XCTAssertTrue(err.payload.fatal)
        client.close()
    }

    func testSupersededSessionSendsSupersededErrorWithoutFlapping() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (client1, secret) = try await pairClient(server: server, store: store)
        defer { client1.close() }

        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        defer { client2.close() }
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1",
            deviceName: "Galaxy S23",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: nil,
            deviceSecret: secret
        )))

        let ok2: Envelope<PairOkPayload> = try await client2.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(ok2.type, .pairOk)

        let supersededErr: Envelope<ErrorPayload> = try await client1.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(supersededErr.type, .error)
        XCTAssertEqual(supersededErr.payload.code, "SUPERSEDED")
        XCTAssertTrue(supersededErr.payload.fatal)

        // Verify client2 remains healthy and answers ping after client1 is superseded
        try await client2.send(Envelope(type: .ping, payload: PingPayload(seq: 42)))
        let pong: Envelope<PongPayload> = try await client2.receive(Envelope<PongPayload>.self)
        XCTAssertEqual(pong.type, .pong)
        XCTAssertEqual(pong.payload.seq, 42)
    }

    func testIPv6OnlyPathUpdateDoesNotRestartListener() throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        let initialCount = server.restartCount
        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: ["10.0.0.2"],
            currentAddresses: ["10.0.0.2"],
            ipv6OnlyChanged: true
        )
        XCTAssertEqual(server.restartCount, initialCount)

        let events = EcoSyncLogger.recentEvents().map(\.formatted).joined(separator: "\n")
        XCTAssertTrue(events.contains("ipv6Only=true"))
        XCTAssertTrue(events.contains("restart=false"))
    }

    func testNonWiFiEnInterfaceIPv4ChangeDoesNotRestartListener() throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        let initialCount = server.restartCount
        server.evaluateInterfaceMapPathForTesting(
            pathSatisfied: true,
            previousInterfaceAddresses: ["en0": ["10.78.254.141"], "en4": ["192.168.42.10"]],
            currentInterfaceAddresses: ["en0": ["10.78.254.141"], "en4": ["192.168.42.99"]],
            wifiInterfaces: ["en0"]
        )
        Thread.sleep(forTimeInterval: 0.15)
        XCTAssertEqual(server.restartCount, initialCount)
    }

    func testWiFiIPv4ChangeRestartsListener() throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        let initialCount = server.restartCount
        server.evaluateInterfaceMapPathForTesting(
            pathSatisfied: true,
            previousInterfaceAddresses: ["en0": ["10.78.254.141"], "en4": ["192.168.42.10"]],
            currentInterfaceAddresses: ["en0": ["10.78.254.199"], "en4": ["192.168.42.10"]],
            wifiInterfaces: ["en0"]
        )
        Thread.sleep(forTimeInterval: 0.15)
        XCTAssertEqual(server.restartCount, initialCount + 1)
    }

    func testPathUpdateToEmptyIPv4WhileSatisfiedDoesNotRestartListener() throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: ["10.78.254.141"],
            currentAddresses: []
        )
        Thread.sleep(forTimeInterval: 0.15)
        XCTAssertEqual(server.restartCount, 0)
    }

    func testDropAndRejoinWithSameIPv4DoesNotRestartListener() throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        server.evaluatePathForTesting(
            pathSatisfied: false,
            previousAddresses: ["10.78.254.141"],
            currentAddresses: []
        )
        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: [],
            currentAddresses: ["10.78.254.141"]
        )
        Thread.sleep(forTimeInterval: 0.15)
        XCTAssertEqual(server.restartCount, 0)
    }

    func testDropAndRejoinWithDifferentIPv4RestartsListener() throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.restartDebounceInterval = 0

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        server.evaluatePathForTesting(
            pathSatisfied: false,
            previousAddresses: ["10.78.254.141"],
            currentAddresses: []
        )
        server.evaluatePathForTesting(
            pathSatisfied: true,
            previousAddresses: [],
            currentAddresses: ["10.78.254.200"]
        )
        Thread.sleep(forTimeInterval: 0.15)
        XCTAssertEqual(server.restartCount, 1)
    }

    @MainActor
    func testNotificationPresentationPolicyNeverOverlapsSystemBannerAndFloatingHud() {
        for mode in ["default", "hud_only", "system_only", "unexpected"] {
            let d = NotificationPresentationPolicy.decideNonCall(systemNotifMode: mode)
            XCTAssertFalse(d.postSystemBanner && d.showFloatingHud, "mode=\(mode) must not show both banners")
        }
        XCTAssertEqual(
            NotificationPresentationPolicy.decideNonCall(systemNotifMode: "default"),
            NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: true)
        )
        XCTAssertEqual(
            NotificationPresentationPolicy.decideNonCall(systemNotifMode: "system_only"),
            NotificationPresentationDecision(postSystemBanner: true, showFloatingHud: false)
        )

        for callMode in ["popup", "banner", "off"] {
            for state in [nil, "ringing", "active", "ending"] {
                let d = NotificationPresentationPolicy.decideCall(callAlertMode: callMode, callState: state)
                XCTAssertFalse(d.postSystemBanner && d.showFloatingHud, "callMode=\(callMode) state=\(state ?? "nil") must not overlap")
            }
        }
        XCTAssertEqual(
            NotificationPresentationPolicy.decideCall(callAlertMode: "popup", callState: "ringing"),
            NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: true)
        )
        XCTAssertEqual(
            NotificationPresentationPolicy.decideCall(callAlertMode: "banner", callState: "ringing"),
            NotificationPresentationDecision(postSystemBanner: true, showFloatingHud: false)
        )
        XCTAssertEqual(
            NotificationPresentationPolicy.decideCall(callAlertMode: "off", callState: "ringing"),
            NotificationPresentationDecision(postSystemBanner: false, showFloatingHud: false)
        )

        final class SpyPresenter: NotificationPresenting {
            var posted: [NotifPostPayload] = []
            func requestAuthorizationIfNeeded() {}
            func postNotification(_ notif: NotifPostPayload) { posted.append(notif) }
            func removeNotification(notifId: String) {}
            func removeAllMirrored() {}
        }

        let spy = SpyPresenter()
        let bridge = NotificationBridge(presenter: spy)
        bridge.isEnabled = true
        bridge.postSystemBannerForNonCalls = false
        bridge.postSystemBannerForCalls = false

        let msg = NotifPostPayload(
            notifId: "n-hud-1",
            packageName: "com.olx.southasia",
            appName: "OLX India",
            title: "Alert",
            text: "Body",
            timestampMs: 1_700_000_000_000,
            canReply: false,
            replyLabel: nil,
            isCall: false,
            callState: nil,
            callConnectedAtMs: nil,
            callElapsedMs: nil
        )
        bridge.handleInboundPost(msg)
        XCTAssertTrue(spy.posted.isEmpty)
        XCTAssertEqual(bridge.activeNotifications.count, 1)
    }

    func testLogsNeverContainSecretsFingerprintsClipboardNotificationOrFileNames() async throws {
        let store = makeStore()
        let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("ecosync-log-privacy-\(UUID().uuidString)")
        let destDir = FileManager.default.temporaryDirectory.appendingPathComponent("ecosync-log-dest-\(UUID().uuidString)")
        defer {
            try? FileManager.default.removeItem(at: tempDir)
            try? FileManager.default.removeItem(at: destDir)
        }
        let ftm = FileTransferManager(destinationDir: destDir, tempDir: tempDir)

        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            fileTransferManager: ftm,
            config: config
        )
        try server.start()
        defer { server.stop() }

        let token = store.openPairingWindow()
        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        defer { client.close() }

        try await client.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-privacy-test",
            deviceName: "Galaxy S23",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: token,
            deviceSecret: nil
        )))
        let ok: Envelope<PairOkPayload> = try await client.receive(Envelope<PairOkPayload>.self)
        let secret = try XCTUnwrap(ok.payload.deviceSecret)

        let secretClip = "SECRET_CLIP_BODY_9911"
        try await client.send(Envelope(type: .clipSet, payload: ClipSetPayload(
            mimeType: "text/plain",
            text: secretClip,
            sha256: String(repeating: "b", count: 64),
            originDeviceId: "android-privacy-test"
        )))

        let secretNotif = "SECRET_NOTIF_BODY_8822"
        try await client.send(Envelope(type: .notifPost, payload: NotifPostPayload(
            notifId: "notif-1",
            packageName: "com.example.msg",
            appName: "Messages",
            title: "Alice",
            text: secretNotif,
            timestampMs: 123456,
            canReply: false,
            replyLabel: nil,
            isCall: false,
            callState: nil,
            callConnectedAtMs: nil,
            callElapsedMs: nil
        )))

        let secretFileName = "secret_payroll_2026.pdf"
        _ = ftm.handleOffer(FileOfferPayload(
            transferId: UUID().uuidString,
            fileName: secretFileName,
            sizeBytes: 128,
            mimeType: "application/pdf",
            sha256: String(repeating: "a", count: 64)
        ))

        try await Task.sleep(nanoseconds: 200_000_000)

        let allLogs = EcoSyncLogger.recentEvents().map(\.formatted).joined(separator: "\n")
        XCTAssertFalse(allLogs.contains(token), "Logs must not contain pairToken")
        XCTAssertFalse(allLogs.contains(secret), "Logs must not contain deviceSecret")
        XCTAssertFalse(allLogs.contains(certBundle.fingerprint), "Logs must not contain certificate fingerprint")
        XCTAssertFalse(allLogs.contains(secretClip), "Logs must not contain clipboard text")
        XCTAssertFalse(allLogs.contains(secretNotif), "Logs must not contain notification text")
        XCTAssertFalse(allLogs.contains(secretFileName), "Logs must not contain file names")
    }

    func testPairingClearAndReplaceEmitPublicLogsWithoutSecret() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        // 1) Initial pair + UI button unpair
        let token1 = store.openPairingWindow()
        let client1 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client1.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "dev11111-abcd-1234",
            deviceName: "Phone One",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: token1,
            deviceSecret: nil
        )))
        let ok1: Envelope<PairOkPayload> = try await client1.receive(Envelope<PairOkPayload>.self)
        let secret1 = try XCTUnwrap(ok1.payload.deviceSecret)

        server.unpairConnectedClient()
        let _: Envelope<UnpairPayload> = try await client1.receive(Envelope<UnpairPayload>.self)
        client1.close()
        try await Task.sleep(nanoseconds: 100_000_000)

        // 2) Second pair + replace with a third device (pairing_replaced)
        let token2 = store.openPairingWindow()
        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "dev22222-efgh-5678",
            deviceName: "Phone Two",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: token2,
            deviceSecret: nil
        )))
        let ok2: Envelope<PairOkPayload> = try await client2.receive(Envelope<PairOkPayload>.self)
        let secret2 = try XCTUnwrap(ok2.payload.deviceSecret)
        client2.close()

        let token3 = store.openPairingWindow()
        let client3 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client3.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "dev33333-ijkl-9012",
            deviceName: "Phone Three",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: token3,
            deviceSecret: nil
        )))
        let ok3: Envelope<PairOkPayload> = try await client3.receive(Envelope<PairOkPayload>.self)
        let secret3 = try XCTUnwrap(ok3.payload.deviceSecret)

        // 3) Peer unpair message
        try await client3.send(Envelope(type: .unpair, payload: UnpairPayload(reason: "user_requested")))
        client3.close()
        try await Task.sleep(nanoseconds: 100_000_000)

        // 4) Direct fallback clear (other)
        store.unpair()

        let publicPairingLogs = EcoSyncLogger.recentEvents().filter { $0.category == "Pairing" && $0.isPublic }
        let messages = publicPairingLogs.map(\.message)
        XCTAssertTrue(messages.contains { $0.contains("source=ui_button") && $0.contains("deviceIdPrefix=dev11111") && $0.contains("ts=") })
        XCTAssertTrue(messages.contains { $0.contains("source=pairing_replaced") && $0.contains("deviceIdPrefix=dev22222") && $0.contains("newDeviceIdPrefix=dev33333") && $0.contains("ts=") })
        XCTAssertTrue(messages.contains { $0.contains("source=peer_unpair_message") && $0.contains("deviceIdPrefix=dev33333") && $0.contains("ts=") })
        XCTAssertTrue(messages.contains { $0.contains("source=other") && $0.contains("deviceIdPrefix=none") && $0.contains("ts=") })

        let allText = EcoSyncLogger.recentEvents().map(\.formatted).joined(separator: "\n")
        for s in [token1, token2, token3, secret1, secret2, secret3, "dev11111-abcd-1234", "dev22222-efgh-5678", "dev33333-ijkl-9012"] {
            XCTAssertFalse(allText.contains(s), "Log output leaked secret or full deviceId: \(s)")
        }
    }

    func testAuthAndPairingSendErrorsEmitPublicLogsWithCodeReasonAndHelloReceivedFlag() async throws {
        let store = makeStore()
        let server = try makeServer(store: store)
        defer { server.stop() }

        let (pairedClient, validSecret) = try await pairClient(server: server, store: store)
        pairedClient.close()

        // 1) Pre-hello UNAUTHORIZED (helloReceived=false)
        let preHelloClient = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await preHelloClient.send(Envelope(type: .ping, payload: PingPayload(seq: 1)))
        let preErr: Envelope<ErrorPayload> = try await preHelloClient.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(preErr.payload.code, "UNAUTHORIZED")
        preHelloClient.close()

        // 2) Post-hello wrong deviceSecret UNAUTHORIZED (helloReceived=true)
        let badSecret = String(repeating: "f", count: 64)
        let badSecretClient = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await badSecretClient.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1",
            deviceName: "Galaxy S23",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: nil,
            deviceSecret: badSecret
        )))
        let secretErr: Envelope<ErrorPayload> = try await badSecretClient.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(secretErr.payload.code, "UNAUTHORIZED")
        badSecretClient.close()

        // 3) Invalid pairToken (helloReceived=true)
        let badToken = "wrong_pair_token_999"
        _ = store.openPairingWindow()
        let badTokenClient = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await badTokenClient.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-2",
            deviceName: "Galaxy S23",
            platform: "android",
            appVersion: "0.1.0",
            pairToken: badToken,
            deviceSecret: nil
        )))
        let tokenErr: Envelope<ErrorPayload> = try await badTokenClient.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(tokenErr.payload.code, "INVALID_TOKEN")
        badTokenClient.close()

        try await Task.sleep(nanoseconds: 100_000_000)

        let publicServerLogs = EcoSyncLogger.recentEvents().filter { $0.category == "Server" && $0.isPublic }.map(\.message)
        XCTAssertTrue(publicServerLogs.contains {
            $0.contains("code=UNAUTHORIZED") && $0.contains("reason=Authenticate with hello first") && $0.contains("helloReceived=false")
        })
        XCTAssertTrue(publicServerLogs.contains {
            $0.contains("code=UNAUTHORIZED") && $0.contains("reason=Invalid deviceSecret") && $0.contains("helloReceived=true")
        })
        XCTAssertTrue(publicServerLogs.contains {
            $0.contains("code=INVALID_TOKEN") && $0.contains("reason=Invalid pairing token") && $0.contains("helloReceived=true")
        })

        // Also cover INVALID_SECRET and PAIRING_* formatting helper directly
        let invalidSecretLine = EcoSyncServer.sendErrorLogMessage(
            code: "INVALID_SECRET",
            message: "Secret mismatch",
            fatal: true,
            helloReceived: true
        )
        XCTAssertEqual(invalidSecretLine, "sendError code=INVALID_SECRET fatal=true reason=Secret mismatch helloReceived=true")

        let pairingLockedLine = EcoSyncServer.sendErrorLogMessage(
            code: "PAIRING_LOCKED",
            message: "Window locked",
            fatal: true,
            helloReceived: true
        )
        XCTAssertEqual(pairingLockedLine, "sendError code=PAIRING_LOCKED fatal=true reason=Window locked helloReceived=true")

        let allText = EcoSyncLogger.recentEvents().map(\.formatted).joined(separator: "\n")
        for s in [validSecret, badSecret, badToken] {
            XCTAssertFalse(allText.contains(s), "Logs must never include secrets")
        }
    }

    func testSessionLifecycleTimeoutsAndWiFiPathAssociationEmitPublicLogs() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.enableSystemMonitors = false
        config.enableBonjour = false
        config.helloTimeout = 0.25
        config.idleTimeout = 0.35

        let server = EcoSyncServer(
            identity: certBundle.identity,
            fingerprint: certBundle.fingerprint,
            pairingStore: store,
            config: config
        )
        try server.start()
        defer { server.stop() }

        // 1) Simulate Wi-Fi path association & disassociation without SSID
        server.evaluatePathForTesting(pathSatisfied: true, previousAddresses: [], currentAddresses: ["10.78.254.141"])
        server.evaluatePathForTesting(pathSatisfied: false, previousAddresses: ["10.78.254.141"], currentAddresses: [])

        // 2) Open connection and let helloTimeout expire
        let noHelloClient = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await Task.sleep(nanoseconds: 450_000_000)
        noHelloClient.close()

        // 3) Pair and let heartbeat/idle timeout expire
        let (authClient, _) = try await pairClient(server: server, store: store)
        try await Task.sleep(nanoseconds: 550_000_000)
        authClient.close()

        let publicEvents = EcoSyncLogger.recentEvents().filter(\.isPublic)
        let serverMsgs = publicEvents.filter { $0.category == "Server" }.map(\.message)
        let wifiMsgs = publicEvents.filter { $0.category == "WiFi" }.map(\.message)

        XCTAssertTrue(serverMsgs.contains { $0.contains("NWListener state=ready") })
        XCTAssertTrue(serverMsgs.contains { $0.contains("session_open id=") })
        XCTAssertTrue(serverMsgs.contains { $0.contains("session_authenticated id=") && $0.contains("kind=initial") })
        XCTAssertTrue(serverMsgs.contains { $0.contains("timeout_hello id=") })
        XCTAssertTrue(serverMsgs.contains { $0.contains("session_close id=") && $0.contains("reason=hello_timeout") })
        XCTAssertTrue(serverMsgs.contains { $0.contains("timeout_heartbeat_idle id=") })
        XCTAssertTrue(serverMsgs.contains { $0.contains("session_close id=") && $0.contains("reason=heartbeat_idle_timeout") })
        XCTAssertTrue(wifiMsgs.contains { $0.contains("wifi_path_association") && $0.contains("state=associated") })
        XCTAssertTrue(wifiMsgs.contains { $0.contains("wifi_path_association") && $0.contains("state=disassociated") })
    }

    @MainActor
    func testCallHudTransitionsFallbacksAndPanelAppearance() throws {
        let fixedNow = Date(timeIntervalSince1970: 1_700_000_065)
        let connectedAtMs = Int64(1_700_000_000) * 1000

        // 1. FloatingPopupController panel enforces dark appearance & survives state transitions
        let popup = FloatingPopupController()
        defer { popup.hide() }

        let states: [(state: String, connected: Int64?, elapsed: Int64?, title: String, text: String, expectedCaller: String, expectedHeader: String)] = [
            ("ringing", nil, nil, "", "Incoming call", "Unknown Caller", "Incoming Call · Phone"),
            ("connecting", nil, nil, "Alex Morgan", "Answering on phone…", "Caller hidden", "Connecting · Phone"),
            ("active", nil, nil, "Alex Morgan", "", "Alex Morgan", "Active Call · Phone"),
            ("ending", connectedAtMs, 65_000, "Alex Morgan", "Ending call on phone…", "Alex Morgan", "Ending · Phone"),
        ]

        for (idx, item) in states.enumerated() {
            let showCaller = idx != 1
            let call = NotifPostPayload(
                notifId: "call-seq-\(idx)",
                packageName: "com.samsung.android.incallui",
                appName: "Phone",
                title: item.title,
                text: item.text,
                timestampMs: connectedAtMs,
                canReply: false,
                replyLabel: nil,
                isCall: true,
                callState: item.state,
                callConnectedAtMs: item.connected,
                callElapsedMs: item.elapsed
            )
            popup.showCall(call, statusMessage: nil, showCallerIdentity: showCaller) { _ in }
            let panel = try XCTUnwrap(popup.panel)
            XCTAssertEqual(panel.appearance?.name, .darkAqua)
            XCTAssertGreaterThanOrEqual(panel.frame.width, 356)

            let model = FloatingCallBannerModel(
                call: call,
                statusMessage: nil,
                showCallerIdentity: showCaller,
                fixedNowForTesting: fixedNow,
                onAction: { _ in }
            )
            let view = FloatingCallBannerView(model: model)
            XCTAssertEqual(view.displayCallerName, item.expectedCaller)
            XCTAssertEqual(view.displayHeader, item.expectedHeader)
            if item.state == "active" && item.connected == nil {
                XCTAssertEqual(view.displayDurationText(at: fixedNow), "Connected")
            }

            // Render under both dark and light schemes to verify middle text contrast never blanks out
            for useDark in [true, false] {
                let bgColor: Color = useDark ? .black : .white
                let styledView = view
                    .environment(\.colorScheme, useDark ? .dark : .light)
                    .background(bgColor)
                let renderer = ImageRenderer(content: styledView)
                renderer.scale = 1.0
                let cgImage = try XCTUnwrap(renderer.cgImage)
                let data = try XCTUnwrap(cgImage.dataProvider?.data)
                let ptr = CFDataGetBytePtr(data)!
                let bytesPerRow = cgImage.bytesPerRow
                let bpp = cgImage.bitsPerPixel / 8
                var contrastPixels = 0
                for y in 16..<(cgImage.height - 16) {
                    for x in 80..<240 {
                        let offset = y * bytesPerRow + x * bpp
                        let r = Int(ptr[offset])
                        let g = Int(ptr[offset + 1])
                        let b = Int(ptr[offset + 2])
                        if useDark {
                            if r > 20 || g > 20 || b > 20 { contrastPixels += 1 }
                        } else {
                            if r < 235 || g < 235 || b < 235 { contrastPixels += 1 }
                        }
                    }
                }
                XCTAssertGreaterThan(contrastPixels, 100, "Middle HUD blank for state=\(item.state) dark=\(useDark)")
            }
        }
    }

    @MainActor
    func testNotificationTitleScrubRedactsSensitiveTitlesAndLeakedBodies() {
        let presenter = MockNotificationPresenter()
        let bridge = NotificationBridge(presenter: presenter)
        bridge.isEnabled = true

        func makeNotif(title: String, text: String = "Body text", isCall: Bool = false) -> NotifPostPayload {
            NotifPostPayload(
                notifId: UUID().uuidString,
                packageName: isCall ? "com.samsung.android.incallui" : "com.google.android.apps.messaging",
                appName: isCall ? "Phone" : "Messages",
                title: title,
                text: text,
                timestampMs: 1_700_000_000_000,
                canReply: !isCall,
                replyLabel: nil,
                isCall: isCall,
                callState: isCall ? "ringing" : nil,
                callConnectedAtMs: nil,
                callElapsedMs: nil
            )
        }

        // Sensitive/OTP phrases in title must scrub even when hideMessageContent = false
        bridge.hideMessageContent = false
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "Your code is 482913")).title, "Sensitive notification")
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "482910 is your verification code")).title, "Sensitive notification")
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "G-482910 is your Google verification code")).title, "Sensitive notification")
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "OTP: 739102")).title, "Sensitive notification")
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "Alex Morgan")).title, "Alex Morgan")

        // When hideMessageContent = true, scrub multi-line / colon body previews while preserving normal senders
        bridge.hideMessageContent = true
        let multiline = bridge.displayPayload(for: makeNotif(title: "Alex\nMeet me at 5pm", text: "Secret body"))
        XCTAssertEqual(multiline.title, "Alex")
        XCTAssertEqual(multiline.text, "")

        let colonPreview = bridge.displayPayload(for: makeNotif(title: "Alex Morgan: Where is the key?", text: "Body"))
        XCTAssertEqual(colonPreview.title, "Alex Morgan")
        XCTAssertEqual(colonPreview.text, "")

        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "+1 415-555-0192")).title, "+1 415-555-0192")
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "JZ-JioBal-S")).title, "JZ-JioBal-S")

        // Calls must not be scrubbed by hideMessageContent (governed by showCallerIdentity)
        bridge.showCallerIdentity = true
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "Alex Morgan", isCall: true)).title, "Alex Morgan")
        bridge.showCallerIdentity = false
        XCTAssertEqual(bridge.displayPayload(for: makeNotif(title: "Alex Morgan", isCall: true)).title, "Caller hidden")
    }

    @MainActor
    func testSoundAlertControllerCallRingLoopsStopsOnStateChangeDisconnectAndTimeout() async throws {
        @MainActor
        final class FakeSoundInstance: SoundInstanceControlling {
            var loops: Bool = false
            var isPlaying: Bool = false
            var playCount = 0
            var stopCount = 0

            func play() -> Bool {
                playCount += 1
                isPlaying = true
                return true
            }

            func stop() {
                if isPlaying {
                    stopCount += 1
                }
                isPlaying = false
            }
        }

        @MainActor
        final class FakeSoundLoader: SystemSoundLoading {
            var loadedPaths: [String] = []
            var instances: [FakeSoundInstance] = []

            func loadSound(atPath path: String) -> SoundInstanceControlling? {
                loadedPaths.append(path)
                let inst = FakeSoundInstance()
                instances.append(inst)
                return inst
            }
        }

        let loader = FakeSoundLoader()
        let controller = SoundAlertController(
            loader: loader,
            ringTimeoutSeconds: 0.15,
            notificationCooldownSeconds: 3.0
        )

        // Start ringing -> loads system ring sound with loops=true and plays
        controller.syncCallRingState(callState: "ringing", ringEnabled: true, callAlertMode: "popup")
        XCTAssertTrue(controller.isRinging)
        XCTAssertEqual(loader.loadedPaths.first, "/System/Library/Sounds/Ping.aiff")
        let ring1 = try XCTUnwrap(loader.instances.first)
        XCTAssertTrue(ring1.loops)
        XCTAssertTrue(ring1.isPlaying)
        XCTAssertEqual(ring1.playCount, 1)

        // Transitioning to "active" stops the ring immediately
        controller.syncCallRingState(callState: "active", ringEnabled: true, callAlertMode: "popup")
        XCTAssertFalse(controller.isRinging)
        XCTAssertFalse(ring1.isPlaying)
        XCTAssertEqual(ring1.stopCount, 1)

        // "unknown" must NOT ring
        controller.syncCallRingState(callState: "unknown", ringEnabled: true, callAlertMode: "popup")
        XCTAssertFalse(controller.isRinging)
        XCTAssertEqual(loader.instances.count, 1)

        // Re-enter ringing, then stop on disconnect (stopRing)
        controller.syncCallRingState(callState: "ringing", ringEnabled: true, callAlertMode: "popup")
        let ring2 = try XCTUnwrap(loader.instances.dropFirst().first)
        XCTAssertTrue(ring2.isPlaying)
        controller.stopRing()
        XCTAssertFalse(controller.isRinging)
        XCTAssertFalse(ring2.isPlaying)
        XCTAssertEqual(ring2.stopCount, 1)

        // Timeout (0.15s in test, representing 30s default) automatically stops loop
        controller.syncCallRingState(callState: "ringing", ringEnabled: true, callAlertMode: "popup")
        let ring3 = try XCTUnwrap(loader.instances.dropFirst(2).first)
        XCTAssertTrue(ring3.isPlaying)
        try await Task.sleep(nanoseconds: 280_000_000)
        XCTAssertFalse(controller.isRinging)
        XCTAssertFalse(ring3.isPlaying)
        XCTAssertEqual(ring3.stopCount, 1)
    }

    @MainActor
    func testSoundAlertControllerNotificationSoundRespectsToggleMuteHudAndCooldown() throws {
        @MainActor
        final class FakeSoundInstance: SoundInstanceControlling {
            var loops: Bool = true
            var isPlaying: Bool = false
            var playCount = 0
            func play() -> Bool {
                playCount += 1
                isPlaying = true
                return true
            }
            func stop() { isPlaying = false }
        }

        @MainActor
        final class FakeSoundLoader: SystemSoundLoading {
            var loadedPaths: [String] = []
            var instances: [FakeSoundInstance] = []
            func loadSound(atPath path: String) -> SoundInstanceControlling? {
                loadedPaths.append(path)
                let inst = FakeSoundInstance()
                instances.append(inst)
                return inst
            }
        }

        var fakeNow = Date(timeIntervalSince1970: 1_700_000_000)
        let loader = FakeSoundLoader()
        let controller = SoundAlertController(
            loader: loader,
            nowProvider: { fakeNow },
            ringTimeoutSeconds: 30.0,
            notificationCooldownSeconds: 3.0
        )

        XCTAssertFalse(controller.playNotificationSound(enabled: false, isMutedPackage: false, showFloatingHud: true))
        XCTAssertFalse(controller.playNotificationSound(enabled: true, isMutedPackage: true, showFloatingHud: true))
        XCTAssertFalse(controller.playNotificationSound(enabled: true, isMutedPackage: false, showFloatingHud: false))
        XCTAssertTrue(loader.instances.isEmpty)

        // First eligible popup notification plays short non-looping sound
        XCTAssertTrue(controller.playNotificationSound(enabled: true, isMutedPackage: false, showFloatingHud: true))
        XCTAssertEqual(loader.loadedPaths.first, "/System/Library/Sounds/Tink.aiff")
        let sound1 = try XCTUnwrap(loader.instances.first)
        XCTAssertFalse(sound1.loops)
        XCTAssertEqual(sound1.playCount, 1)

        // Within 3s rate limit -> suppressed
        fakeNow = fakeNow.addingTimeInterval(1.5)
        XCTAssertFalse(controller.playNotificationSound(enabled: true, isMutedPackage: false, showFloatingHud: true))
        XCTAssertEqual(loader.instances.count, 1)

        // After 3s -> allowed again
        fakeNow = fakeNow.addingTimeInterval(1.6)
        XCTAssertTrue(controller.playNotificationSound(enabled: true, isMutedPackage: false, showFloatingHud: true))
        XCTAssertEqual(loader.instances.count, 2)

        // Manual test button bypasses cooldown
        XCTAssertTrue(controller.playTestNotificationSound())
        XCTAssertEqual(loader.instances.count, 3)
        XCTAssertFalse(loader.instances[2].loops)
    }

    @MainActor
    func testUnknownCallStateRendersCallWithoutTimerAndSystemSoundsLoad() throws {
        let fixedNow = Date(timeIntervalSince1970: 1_700_000_065)
        let bridge = NotificationBridge(presenter: MockNotificationPresenter(), nowProvider: { fixedNow })
        bridge.isEnabled = true

        let unknownCall = NotifPostPayload(
            notifId: "call-unknown-1",
            packageName: "com.samsung.android.incallui",
            appName: "Phone",
            title: "Alex Morgan",
            text: "Incoming call",
            timestampMs: 1_700_000_000_000,
            canReply: false,
            replyLabel: nil,
            isCall: true,
            callState: "unknown",
            callConnectedAtMs: nil,
            callElapsedMs: nil
        )
        bridge.handleInboundPost(unknownCall)
        XCTAssertEqual(bridge.activeCall?.callState, "unknown")
        XCTAssertNil(bridge.activeCall?.callConnectedAtMs)
        XCTAssertEqual(bridge.history.first?.outcomeBadge, "Call")

        let model = FloatingCallBannerModel(
            call: try XCTUnwrap(bridge.activeCall),
            statusMessage: nil,
            showCallerIdentity: true,
            fixedNowForTesting: fixedNow,
            onAction: { _ in }
        )
        let view = FloatingCallBannerView(model: model)
        XCTAssertEqual(view.displayHeader, "Call · Phone")
        XCTAssertEqual(view.displayCallerName, "Alex Morgan")
        XCTAssertNil(view.displayDurationText(at: fixedNow))

        let renderer = ImageRenderer(content: view.background(Color.black))
        XCTAssertNotNil(renderer.cgImage)

        // Audio mute / zero-volume hint helper
        XCTAssertNotNil(AppState.audioWarningMessage(muted: true, volume: 0.5))
        XCTAssertNotNil(AppState.audioWarningMessage(muted: false, volume: 0.0))
        XCTAssertNil(AppState.audioWarningMessage(muted: false, volume: 0.35))

        // Real system sound files load from /System/Library/Sounds/ inside test process
        let systemLoader = NSSystemSoundLoader()
        XCTAssertNotNil(systemLoader.loadSound(atPath: "/System/Library/Sounds/Ping.aiff"))
        XCTAssertNotNil(systemLoader.loadSound(atPath: "/System/Library/Sounds/Tink.aiff"))

        let discoveredRingtones = SoundCatalog.discoverRingtones()
        XCTAssertFalse(discoveredRingtones.systemSounds.isEmpty)
        if let firstRingtone = discoveredRingtones.ringtones.first {
            XCTAssertNotNil(systemLoader.loadSound(atPath: firstRingtone.path), "Expected sandboxed host to load system ringtone \(firstRingtone.path)")
        }
    }

    @MainActor
    func testSoundCatalogAndCustomSelectionPlayback() throws {
        XCTAssertEqual(SoundCatalog.formatDisplayName(forFilename: "Reflection.m4r"), "Reflection")
        XCTAssertEqual(SoundCatalog.formatDisplayName(forFilename: "Arpeggio-EncoreInfinitum.m4r"), "Arpeggio (Encore)")

        let discovered = SoundCatalog.discoverRingtones()
        XCTAssertFalse(discovered.systemSounds.isEmpty)
        XCTAssertTrue(discovered.systemSounds.contains(where: { $0.title == "Ping" }))
        XCTAssertTrue(discovered.systemSounds.contains(where: { $0.title == "Tink" }))

        @MainActor
        final class FakeSoundInstance: SoundInstanceControlling {
            var loops: Bool = false
            var isPlaying: Bool = false
            func play() -> Bool {
                isPlaying = true
                return true
            }
            func stop() { isPlaying = false }
        }

        @MainActor
        final class FakeSoundLoader: SystemSoundLoading {
            var loadedPaths: [String] = []
            func loadSound(atPath path: String) -> SoundInstanceControlling? {
                loadedPaths.append(path)
                return FakeSoundInstance()
            }
        }

        let loader = FakeSoundLoader()
        let controller = SoundAlertController(loader: loader)
        controller.selectedRingtonePath = "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/Ringtones/Reflection.m4r"
        controller.selectedNotificationSoundPath = "/System/Library/Sounds/Bottle.aiff"

        XCTAssertTrue(controller.playNotificationSound(enabled: true, isMutedPackage: false, showFloatingHud: true))
        XCTAssertEqual(loader.loadedPaths.last, "/System/Library/Sounds/Bottle.aiff")

        controller.syncCallRingState(callState: "ringing", ringEnabled: true, callAlertMode: "popup")
        XCTAssertEqual(loader.loadedPaths.last, "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/Ringtones/Reflection.m4r")

        // Changing ringtone while actively ringing switches smoothly to the newly selected tone
        controller.selectedRingtonePath = "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/Ringtones/Opening.m4r"
        XCTAssertTrue(controller.isRinging)
        XCTAssertEqual(loader.loadedPaths.last, "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/Ringtones/Opening.m4r")
        controller.stopRing()
    }

    @MainActor
    func testFloatingFileTransferBannersRender() throws {
        let receivedView = FloatingFileTransferView(
            fileName: "vacation_photo.jpg",
            isOutbound: false,
            onRevealInFinder: {},
            onDismiss: {}
        )
        let receivedRenderer = ImageRenderer(content: receivedView.background(Color.black))
        XCTAssertNotNil(receivedRenderer.cgImage)

        let sentView = FloatingFileTransferView(
            fileName: "report.pdf",
            isOutbound: true,
            onRevealInFinder: nil,
            onDismiss: {}
        )
        let sentRenderer = ImageRenderer(content: sentView.background(Color.black))
        XCTAssertNotNil(sentRenderer.cgImage)

        let badgeSent = ImageRenderer(content: AirSyncTransferCheckBadge(isOutbound: true, size: 32).background(Color.black))
        XCTAssertNotNil(badgeSent.cgImage)
        let badgeRecv = ImageRenderer(content: AirSyncTransferCheckBadge(isOutbound: false, size: 32).background(Color.black))
        XCTAssertNotNil(badgeRecv.cgImage)
    }

    func testFileTransferManagerOutboundFiresOnFileSentAndClearsProgress() async throws {
        let baseDir = FileManager.default.temporaryDirectory.appendingPathComponent("ecosync_mac_ft_\(UUID().uuidString)", isDirectory: true)
        let destDir = baseDir.appendingPathComponent("dest", isDirectory: true)
        let tempDir = baseDir.appendingPathComponent("tmp", isDirectory: true)
        try FileManager.default.createDirectory(at: destDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: baseDir) }

        let payloadBytes = Data((0..<9_876).map { UInt8($0 % 251) })
        let sourceURL = baseDir.appendingPathComponent("Screenshot_20261213_100258.jpg")
        try payloadBytes.write(to: sourceURL)

        let sender = FileTransferManager(
            destinationDir: destDir,
            tempDir: tempDir,
            freeSpaceProvider: { 100_000_000 }
        )
        var progressEvents: [FileTransferProgress?] = []
        var sentNames: [String] = []
        sender.onProgress = { progressEvents.append($0) }
        sender.onFileSent = { sentNames.append($0) }

        let receiver = FileTransferManager(
            destinationDir: destDir,
            tempDir: tempDir,
            freeSpaceProvider: { 100_000_000 }
        )
        var receivedURLs: [URL] = []
        receiver.onFileReceived = { receivedURLs.append($0) }

        let offer = try sender.prepareOutbound(fileURL: sourceURL)
        XCTAssertEqual(offer.fileName, "Screenshot_20261213_100258.jpg")
        XCTAssertEqual(offer.sizeBytes, Int64(payloadBytes.count))
        let offerResult = receiver.handleOffer(offer)
        XCTAssertNotNil(try? offerResult.get())

        var completePayload: FileCompletePayload?
        await sender.streamOutbound(
            transferId: offer.transferId,
            sendBinary: { frame in
                XCTAssertTrue(receiver.handleBinaryChunk(frame))
            },
            sendComplete: { payload in
                completePayload = payload
            }
        )

        XCTAssertEqual(completePayload?.ok, true)
        XCTAssertEqual(completePayload?.sha256, offer.sha256)
        XCTAssertEqual(sentNames, ["Screenshot_20261213_100258.jpg"])
        XCTAssertTrue(progressEvents.contains { $0?.isOutbound == true && $0?.bytesTransferred == Int64(payloadBytes.count) })
        XCTAssertTrue(progressEvents.last as? FileTransferProgress == nil)

        let finalized = receiver.handleComplete(try XCTUnwrap(completePayload))
        XCTAssertTrue(finalized)
        XCTAssertEqual(receivedURLs.count, 1)
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(receivedURLs.first)), payloadBytes)
    }
}

// MARK: - Test Loopback Client

private final class LoopbackClient {
    private let conn: NWConnection

    private init(conn: NWConnection) {
        self.conn = conn
    }

    static func connect(port: UInt16, expectedFingerprint: String) async throws -> LoopbackClient {
        let tlsOptions = NWProtocolTLS.Options()
        sec_protocol_options_set_verify_block(tlsOptions.securityProtocolOptions, { _, trust, completion in
            let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let chain = SecTrustCopyCertificateChain(secTrust) as? [SecCertificate],
                  let leaf = chain.first else {
                completion(false)
                return
            }
            let der = SecCertificateCopyData(leaf) as Data
            completion(CertManager.sha256Hex(der) == expectedFingerprint)
        }, DispatchQueue.global())

        let wsOptions = NWProtocolWebSocket.Options()
        wsOptions.maximumMessageSize = 262_144
        let params = NWParameters(tls: tlsOptions)
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        let url = URL(string: "wss://127.0.0.1:\(port)")!
        let conn = NWConnection(to: .url(url), using: params)

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let resumeGate = ContinuationResumeGate()
            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    guard resumeGate.shouldResume() else { return }
                    cont.resume()
                case .failed(let err):
                    guard resumeGate.shouldResume() else { return }
                    cont.resume(throwing: err)
                case .waiting(let err):
                    guard resumeGate.shouldResume() else { return }
                    conn.cancel()
                    cont.resume(throwing: err)
                default:
                    break
                }
            }
            conn.start(queue: .global())
        }
        return LoopbackClient(conn: conn)
    }

    func send<P: Codable>(_ envelope: Envelope<P>) async throws {
        let data = try JSONEncoder().encode(envelope)
        try await sendRaw(data)
    }

    func sendRaw(_ data: Data) async throws {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let ctx = NWConnection.ContentContext(identifier: "ws-text", metadata: [metadata])
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            conn.send(content: data, contentContext: ctx, isComplete: true, completion: .contentProcessed { err in
                if let err { cont.resume(throwing: err) } else { cont.resume() }
            })
        }
    }

    func sendBinary(_ data: Data) async throws {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .binary)
        let ctx = NWConnection.ContentContext(identifier: "ws-binary", metadata: [metadata])
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            conn.send(content: data, contentContext: ctx, isComplete: true, completion: .contentProcessed { err in
                if let err { cont.resume(throwing: err) } else { cont.resume() }
            })
        }
    }

    func receive<T: Decodable>(_ type: T.Type) async throws -> T {
        let data: Data = try await withCheckedThrowingContinuation { cont in
            conn.receiveMessage { data, _, _, err in
                if let err {
                    cont.resume(throwing: err)
                    return
                }
                guard let data, !data.isEmpty else {
                    cont.resume(throwing: NSError(domain: "LoopbackClient", code: -1))
                    return
                }
                cont.resume(returning: data)
            }
        }
        return try JSONDecoder().decode(T.self, from: data)
    }

    func close() {
        conn.cancel()
    }
}

@MainActor
private final class MockNotificationPresenter: NotificationPresenting {
    var posted: [NotifPostPayload] = []
    var removedIds: [String] = []
    var authRequested = false

    func requestAuthorizationIfNeeded() {
        authRequested = true
    }

    func postNotification(_ notif: NotifPostPayload) {
        posted.append(notif)
    }

    func removeNotification(notifId: String) {
        removedIds.append(notifId)
    }

    func removeAllMirrored() {
        posted.removeAll()
    }
}

private final class MockSystemDeviceController: SystemDeviceControlling {
    var volume: Double = 0.5
    var muted: Bool = false
    var brightness: Double = 0.5

    func currentState() -> DeviceStatePayload {
        DeviceStatePayload(volume: volume, muted: muted, brightness: brightness, ringerMode: nil)
    }

    func setVolume(_ value: Double) -> Bool {
        volume = value
        return true
    }

    func setMuted(_ muted: Bool) -> Bool {
        self.muted = muted
        return true
    }

    func setBrightness(_ value: Double) -> Bool {
        brightness = value
        return true
    }
}
