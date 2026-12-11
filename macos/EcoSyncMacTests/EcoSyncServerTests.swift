import XCTest
import Network
import Security
import CryptoKit
@testable import EcoSyncMac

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

    // MARK: - Unit Tests (PairingStore)

    func testPairTokenExpiryAndSingleUse() {
        var fakeNow = Date(timeIntervalSince1970: 1_700_000_000)
        let store = makeStore(pairTokenTTL: 300, nowProvider: { fakeNow })

        let token = store.openPairingWindow()
        XCTAssertTrue(store.isPairingWindowOpen)

        // Advance past 5 minutes -> TOKEN_EXPIRED
        fakeNow = fakeNow.addingTimeInterval(301)
        let expiredRes = store.handleHello(HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        ))
        guard case .rejected(let expCode, _) = expiredRes else {
            return XCTFail("Expected TOKEN_EXPIRED")
        }
        XCTAssertEqual(expCode, "TOKEN_EXPIRED")
        XCTAssertFalse(store.isPairingWindowOpen)

        // Reopen, pair once, then reuse token -> rejected
        let freshToken = store.openPairingWindow()
        let okRes = store.handleHello(HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy", platform: "android", appVersion: "0.1.0",
            pairToken: freshToken, deviceSecret: nil
        ))
        guard case .paired(let record, let issuedSecret) = okRes else {
            return XCTFail("Expected .paired")
        }
        XCTAssertEqual(issuedSecret.count, 64)
        XCTAssertEqual(record.deviceSecretHash, PairingStore.sha256Hex(issuedSecret))
        XCTAssertNotEqual(record.deviceSecretHash, issuedSecret)

        // Reusing same token must fail
        let reuseRes = store.handleHello(HelloPayload(
            deviceId: "android-2", deviceName: "Other", platform: "android", appVersion: "0.1.0",
            pairToken: freshToken, deviceSecret: nil
        ))
        guard case .rejected(let reuseCode, _) = reuseRes else {
            return XCTFail("Expected rejection on reused token")
        }
        XCTAssertEqual(reuseCode, "INVALID_TOKEN")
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

    // MARK: - Loopback TLS WebSocket Integration Tests

    func testFullLoopbackLifecycle() async throws {
        let store = makeStore(failureCooldown: 0)
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0 // ephemeral port for isolated test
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

        let token = store.openPairingWindow()

        // 1. Valid pair
        let client1 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client1.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let pairOk: Envelope<PairOkPayload> = try await client1.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(pairOk.type, .pairOk)
        let deviceSecret = try XCTUnwrap(pairOk.payload.deviceSecret)
        XCTAssertEqual(deviceSecret.count, 64)

        // 2. Ping -> Pong
        try await client1.send(Envelope(type: .ping, payload: PingPayload(seq: 7)))
        let pong: Envelope<PongPayload> = try await client1.receive(Envelope<PongPayload>.self)
        XCTAssertEqual(pong.type, .pong)
        XCTAssertEqual(pong.payload.seq, 7)
        client1.close()

        // 3. Reused token rejected
        let clientReuse = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await clientReuse.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let reuseErr: Envelope<ErrorPayload> = try await clientReuse.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(reuseErr.type, .error)
        XCTAssertEqual(reuseErr.payload.code, "INVALID_TOKEN")
        clientReuse.close()

        // 4. Wrong deviceSecret rejected
        let clientWrongSecret = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await clientWrongSecret.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: nil, deviceSecret: String(repeating: "a", count: 64)
        )))
        let secretErr: Envelope<ErrorPayload> = try await clientWrongSecret.receive(Envelope<ErrorPayload>.self)
        XCTAssertEqual(secretErr.type, .error)
        XCTAssertEqual(secretErr.payload.code, "UNAUTHORIZED")
        clientWrongSecret.close()

        // 5. Reconnect with valid deviceSecret
        let client2 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client2.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: nil, deviceSecret: deviceSecret
        )))
        let reconOk: Envelope<PairOkPayload> = try await client2.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(reconOk.type, .pairOk)
        XCTAssertNil(reconOk.payload.deviceSecret)

        // 6. Simulated NWPathMonitor path change restarts listener & accepts new connection
        let prevRestarts = server.restartCount
        server.simulatePathChangeForTesting()
        try await Task.sleep(nanoseconds: 500_000_000)
        XCTAssertGreaterThan(server.restartCount, prevRestarts)
        XCTAssertGreaterThan(server.boundPort, 0)

        let client3 = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client3.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-1", deviceName: "Galaxy S24", platform: "android", appVersion: "0.1.0",
            pairToken: nil, deviceSecret: deviceSecret
        )))
        let afterRestartOk: Envelope<PairOkPayload> = try await client3.receive(Envelope<PairOkPayload>.self)
        XCTAssertEqual(afterRestartOk.type, .pairOk)

        // 7. Mac-initiated unpair notifies client and clears credentials
        server.unpairConnectedClient()
        let unpairMsg: Envelope<UnpairPayload> = try await client3.receive(Envelope<UnpairPayload>.self)
        XCTAssertEqual(unpairMsg.type, .unpair)
        try await Task.sleep(nanoseconds: 200_000_000)
        XCTAssertNil(store.pairedDevice)
        client3.close()
    }

    func testIdleConnectionClosesAfterShortTimeout() async throws {
        let store = makeStore()
        var config = EcoSyncServer.Configuration()
        config.preferredPort = 0
        config.idleTimeout = 0.5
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

        let token = store.openPairingWindow()
        let client = try await LoopbackClient.connect(port: server.boundPort, expectedFingerprint: certBundle.fingerprint)
        try await client.send(Envelope(type: .hello, payload: HelloPayload(
            deviceId: "android-idle", deviceName: "Idle Phone", platform: "android", appVersion: "0.1.0",
            pairToken: token, deviceSecret: nil
        )))
        let _: Envelope<PairOkPayload> = try await client.receive(Envelope<PairOkPayload>.self)

        // Wait past 0.5s idle timeout and verify server closed the connection
        try await Task.sleep(nanoseconds: 900_000_000)
        do {
            let _: Envelope<PongPayload> = try await client.receive(Envelope<PongPayload>.self)
            XCTFail("Expected connection to be closed due to idle timeout")
        } catch {
            // Expected closure/error
        }
        client.close()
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
        let params = NWParameters(tls: tlsOptions)
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        let url = URL(string: "wss://127.0.0.1:\(port)")!
        let conn = NWConnection(to: .url(url), using: params)

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            var resumed = false
            conn.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    guard !resumed else { return }
                    resumed = true
                    cont.resume()
                case .failed(let err):
                    guard !resumed else { return }
                    resumed = true
                    cont.resume(throwing: err)
                case .waiting(let err):
                    guard !resumed else { return }
                    resumed = true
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
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let ctx = NWConnection.ContentContext(identifier: "ws-text", metadata: [metadata])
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
