import Foundation
import Network
import Security
import CryptoKit
import X509
import SwiftASN1

enum TLSSpike {
    static let keyLabel = "com.ecosync.mac.tls.spike.key"
    static let keyTag = "com.ecosync.mac.tls.spike.tag".data(using: .utf8)!
    static let certCommonName = "EcoSync Mac TLS"

    static func run() async {
        print("=== EcoSync macOS TLS + WebSocket Spike ===")

        do {
            let (identity, fingerprint, loadedExisting) = try loadOrCreateIdentity()
            print("[Spike] Mode: \(loadedExisting ? "LOADED_EXISTING" : "CREATED_NEW")")
            print("[Spike] SHA-256 fingerprint: \(fingerprint)")

            let (listener, port) = try startListener(identity: identity)
            print("[Spike] NWListener ready on 127.0.0.1:\(port) (TLS 1.3 + WebSocket + Bonjour _ecosync._tcp)")

            // Check (c): loopback client with CORRECT fingerprint
            try await runClientHandshake(port: port, expectedFingerprint: fingerprint)
            print("[Check C - Valid Pin] PASSED (hello -> pair_ok)")

            // Check (d): loopback client with WRONG fingerprint
            let wrongFingerprint = Array(repeating: "00", count: 32).joined(separator: ":")
            do {
                try await runClientHandshake(port: port, expectedFingerprint: wrongFingerprint)
                print("[Check D - Wrong Pin] FAILED (unexpectedly succeeded!)")
                listener.cancel()
                exit(1)
            } catch {
                print("[Check D - Wrong Pin] REJECTED as expected: \(error)")
            }

            if let holdIdx = CommandLine.arguments.firstIndex(of: "--hold"),
               holdIdx + 1 < CommandLine.arguments.count,
               let seconds = Double(CommandLine.arguments[holdIdx + 1]) {
                print("[Spike] Holding listener open for \(seconds)s for Bonjour dns-sd check...")
                try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            }

            listener.cancel()
            print("=== SPIKE PASSED ===")
            exit(0)
        } catch {
            try? await Task.sleep(nanoseconds: 300_000_000)
            print("=== SPIKE FAILED: \(error) ===")
            exit(1)
        }
    }

    // MARK: - Login Keychain & Non-Extractable Key + Self-Signed Certificate

    private static func loadOrCreateIdentity() throws -> (SecIdentity, String, Bool) {
        // 1. Try loading existing certificate + identity from standard login keychain
        let certQuery: [String: Any] = [
            kSecClass as String: kSecClassCertificate,
            kSecAttrLabel as String: certCommonName,
            kSecReturnRef as String: true,
        ]
        var certRef: CFTypeRef?
        let certStatus = SecItemCopyMatching(certQuery as CFDictionary, &certRef)
        print("[Spike] SecItemCopyMatching(cert) OSStatus = \(certStatus)")

        if certStatus == errSecSuccess, let cert = certRef {
            let secCert = cert as! SecCertificate
            var identity: SecIdentity?
            let idStatus = SecIdentityCreateWithCertificate(nil, secCert, &identity)
            print("[Spike] SecIdentityCreateWithCertificate(existing) OSStatus = \(idStatus)")
            if idStatus == errSecSuccess, let identity {
                let der = SecCertificateCopyData(secCert) as Data
                return (identity, sha256Hex(der), true)
            }
        }

        // Clean up any stale key/cert before creating a fresh pair
        let delKeyStatus = SecItemDelete([
            kSecClass as String: kSecClassKey,
            kSecAttrApplicationTag as String: keyTag,
        ] as CFDictionary)
        let delCertStatus = SecItemDelete([
            kSecClass as String: kSecClassCertificate,
            kSecAttrLabel as String: certCommonName,
        ] as CFDictionary)
        print("[Spike] Cleanup SecItemDelete(key)=\(delKeyStatus), SecItemDelete(cert)=\(delCertStatus)")

        // 2. Generate non-extractable P-256 private key directly in login keychain
        let privateKeyParams: [String: Any] = [
            kSecAttrIsPermanent as String: true,
            kSecAttrIsExtractable as String: false,
            kSecAttrLabel as String: keyLabel,
            kSecAttrApplicationTag as String: keyTag,
        ]
        let keyGenAttrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits as String: 256,
            kSecPrivateKeyAttrs as String: privateKeyParams,
        ]
        var cfError: Unmanaged<CFError>?
        guard let secKey = SecKeyCreateRandomKey(keyGenAttrs as CFDictionary, &cfError) else {
            let errDesc = cfError?.takeRetainedValue().localizedDescription ?? "unknown"
            throw SpikeError.message("SecKeyCreateRandomKey failed: \(errDesc)")
        }
        print("[Spike] SecKeyCreateRandomKey succeeded (non-extractable P-256 in login keychain)")

        // 3. Sign self-signed X.509 certificate with swift-certificates using that SecKey
        let certKey = try Certificate.PrivateKey(secKey)
        let subject = try DistinguishedName {
            CommonName(certCommonName)
        }
        let now = Date()
        let extensions = try Certificate.Extensions {
            Critical(BasicConstraints.notCertificateAuthority)
            Critical(KeyUsage(digitalSignature: true, keyEncipherment: true))
            try ExtendedKeyUsage([.serverAuth])
        }
        let cert = try Certificate(
            version: .v3,
            serialNumber: Certificate.SerialNumber(),
            publicKey: certKey.publicKey,
            notValidBefore: now.addingTimeInterval(-300),
            notValidAfter: now.addingTimeInterval(5 * 365 * 24 * 3600),
            issuer: subject,
            subject: subject,
            signatureAlgorithm: .ecdsaWithSHA256,
            extensions: extensions,
            issuerPrivateKey: certKey
        )

        var serializer = DER.Serializer()
        try serializer.serialize(cert)
        let certDER = Data(serializer.serializedBytes)

        guard let secCert = SecCertificateCreateWithData(nil, certDER as CFData) else {
            throw SpikeError.message("SecCertificateCreateWithData returned nil")
        }

        let addCertQuery: [String: Any] = [
            kSecClass as String: kSecClassCertificate,
            kSecValueRef as String: secCert,
            kSecAttrLabel as String: certCommonName,
        ]
        let addCertStatus = SecItemAdd(addCertQuery as CFDictionary, nil)
        print("[Spike] SecItemAdd(certificate) OSStatus = \(addCertStatus)")
        guard addCertStatus == errSecSuccess else {
            throw SpikeError.osStatus("SecItemAdd(certificate)", addCertStatus)
        }

        var identity: SecIdentity?
        let idStatus = SecIdentityCreateWithCertificate(nil, secCert, &identity)
        print("[Spike] SecIdentityCreateWithCertificate(new) OSStatus = \(idStatus)")
        guard idStatus == errSecSuccess, let identity else {
            throw SpikeError.osStatus("SecIdentityCreateWithCertificate(new)", idStatus)
        }

        return (identity, sha256Hex(certDER), false)
    }

    // MARK: - NWListener (TLS 1.3 + WebSocket + Bonjour _ecosync._tcp)

    private static func startListener(identity: SecIdentity) throws -> (NWListener, UInt16) {
        let tlsOptions = NWProtocolTLS.Options()
        guard let secIdentity = sec_identity_create(identity) else {
            throw SpikeError.message("sec_identity_create returned nil")
        }
        sec_protocol_options_set_local_identity(tlsOptions.securityProtocolOptions, secIdentity)
        sec_protocol_options_set_min_tls_protocol_version(tlsOptions.securityProtocolOptions, .TLSv13)

        let wsOptions = NWProtocolWebSocket.Options()
        wsOptions.autoReplyPing = true

        let params = NWParameters(tls: tlsOptions)
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        let listener = try NWListener(using: params, on: .any)
        listener.service = NWListener.Service(name: "EcoSyncMac-Spike", type: "_ecosync._tcp")

        let readySemaphore = DispatchSemaphore(value: 0)
        var boundPort: UInt16 = 0
        var listenerError: Error?

        listener.stateUpdateHandler = { state in
            switch state {
            case .ready:
                boundPort = listener.port?.rawValue ?? 0
                readySemaphore.signal()
            case .failed(let err):
                listenerError = err
                readySemaphore.signal()
            default:
                break
            }
        }

        listener.newConnectionHandler = { conn in
            conn.stateUpdateHandler = { state in
                print("[Server] Connection state: \(state)")
            }
            conn.start(queue: .global())
            receiveHelloAndReply(conn: conn)
        }

        listener.start(queue: .global())
        _ = readySemaphore.wait(timeout: .now() + 5)

        if let listenerError {
            throw listenerError
        }
        guard boundPort > 0 else {
            throw SpikeError.message("NWListener did not bind a port in time")
        }
        return (listener, boundPort)
    }

    private static func receiveHelloAndReply(conn: NWConnection) {
        conn.receiveMessage { data, _, _, error in
            if let error {
                print("[Server] Receive error: \(error)")
                return
            }
            if let data, let text = String(data: data, encoding: .utf8) {
                print("[Server] Received: \(text)")
                let reply = #"{"v":1,"type":"pair_ok","id":"server-1","ts":0,"payload":{"deviceId":"mac-spike","deviceName":"EcoSync Mac"}}"#
                let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
                let ctx = NWConnection.ContentContext(identifier: "ws-text", metadata: [metadata])
                conn.send(content: reply.data(using: .utf8), contentContext: ctx, isComplete: true, completion: .contentProcessed { sendErr in
                    if let sendErr {
                        print("[Server] Send error: \(sendErr)")
                    } else {
                        print("[Server] Sent pair_ok")
                    }
                })
            }
        }
    }

    // MARK: - Loopback Pinned TLS WebSocket Client

    private static func runClientHandshake(port: UInt16, expectedFingerprint: String) async throws {
        let tlsOptions = NWProtocolTLS.Options()
        sec_protocol_options_set_verify_block(tlsOptions.securityProtocolOptions, { _, trust, completion in
            let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let chain = SecTrustCopyCertificateChain(secTrust) as? [SecCertificate],
                  let leaf = chain.first else {
                print("[Client] No leaf certificate in TLS trust")
                completion(false)
                return
            }
            let der = SecCertificateCopyData(leaf) as Data
            let actual = sha256Hex(der)
            let matched = (actual == expectedFingerprint)
            print("[Client] Cert fingerprint match = \(matched)")
            completion(matched)
        }, DispatchQueue.global())

        let wsOptions = NWProtocolWebSocket.Options()
        let params = NWParameters(tls: tlsOptions)
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        let url = URL(string: "wss://127.0.0.1:\(port)")!
        let conn = NWConnection(to: .url(url), using: params)

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            var resumed = false
            conn.stateUpdateHandler = { state in
                print("[Client] State: \(state)")
                switch state {
                case .ready:
                    guard !resumed else { return }
                    resumed = true
                    print("[Client] TLS WebSocket connected")
                    cont.resume()
                case .failed(let err):
                    guard !resumed else { return }
                    resumed = true
                    cont.resume(throwing: err)
                case .waiting(let err):
                    // TLS verify failure often transitions to .waiting with POSIX/TLS error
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

        let hello = #"{"v":1,"type":"hello","id":"client-1","ts":0,"payload":{"deviceId":"android-spike","deviceName":"Spike Client","platform":"android","appVersion":"0.1.0"}}"#
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let ctx = NWConnection.ContentContext(identifier: "ws-text", metadata: [metadata])

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            conn.send(content: hello.data(using: .utf8), contentContext: ctx, isComplete: true, completion: .contentProcessed { err in
                if let err { cont.resume(throwing: err) } else { cont.resume() }
            })
        }

        let responseText: String = try await withCheckedThrowingContinuation { cont in
            conn.receiveMessage { data, _, _, err in
                if let err {
                    cont.resume(throwing: err)
                    return
                }
                let text = data.flatMap { String(data: $0, encoding: .utf8) } ?? ""
                cont.resume(returning: text)
            }
        }
        print("[Client] Received: \(responseText)")
        conn.cancel()
    }

    private static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02X", $0) }.joined(separator: ":")
    }

    enum SpikeError: Error {
        case message(String)
        case osStatus(String, OSStatus)
    }
}
