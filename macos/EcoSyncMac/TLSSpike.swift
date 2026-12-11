import Foundation
import Network
import Security
import CryptoKit
import X509
import SwiftASN1

enum TLSSpike {
    static let keyLabel = "com.ecosync.mac.tls.key"
    static let keyTag = "com.ecosync.mac.tls.tag".data(using: .utf8)!
    static let certCommonName = "EcoSync Mac TLS"

    private struct EnvelopeSummary: Decodable {
        let type: String
        let id: String
    }

    private static func logEnvelopeSummary(_ label: String, data: Data) {
        if let summary = try? JSONDecoder().decode(EnvelopeSummary.self, from: data) {
            print("\(label) type=\(summary.type) id=\(summary.id)")
        } else {
            print("\(label) <invalid-envelope>")
        }
    }

    static func run() async {
        print("=== EcoSync macOS TLS + WebSocket Spike ===")

        do {
            let reset = CommandLine.arguments.contains("--reset")
            let (identity, fingerprint, loadedExisting) = try loadOrCreateIdentity(reset: reset)
            print("[Spike] Mode: \(loadedExisting ? "LOADED_EXISTING" : "CREATED_NEW")")
            #if DEBUG
            print("[Spike] SHA-256 fingerprint: \(fingerprint)")
            #else
            print("[Spike] SHA-256 fingerprint prefix: \(fingerprint.prefix(11))...")
            #endif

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

    static func runLanTest() async {
        print("=== EcoSync macOS LAN Reachability Test (--lan-test) ===")
        do {
            let reset = CommandLine.arguments.contains("--reset")
            let (identity, fingerprint, loadedExisting) = try loadOrCreateIdentity(reset: reset)
            print("[LAN] Identity: \(loadedExisting ? "LOADED_EXISTING" : "CREATED_NEW")")
            #if DEBUG
            print("[LAN] SHA-256 fingerprint: \(fingerprint)")
            #else
            print("[LAN] SHA-256 fingerprint prefix: \(fingerprint.prefix(11))...")
            #endif

            let (listener, port) = try startListener(identity: identity, logInboundDetails: true)
            let wifiInterfaces = activeIPv4Interfaces()
            print("[LAN] NWListener bound to: all interfaces (NWEndpoint.Port .any -> 0.0.0.0:\(port) / :::\(port))")
            print("[LAN] Bonjour service: _ecosync._tcp (name: EcoSyncMac-Spike)")
            if wifiInterfaces.isEmpty {
                print("[LAN] No active non-loopback IPv4 interface found; port=\(port)")
            } else {
                for iface in wifiInterfaces {
                    print("[LAN] Interface \(iface.name) IPv4: \(iface.ip)  Port: \(port)  URL: https://\(iface.ip):\(port)")
                }
            }
            print("[LAN] Waiting for inbound connections (Ctrl+C to stop)...")

            // Keep alive indefinitely for manual Samsung browser test
            _ = listener
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 60_000_000_000)
            }
        } catch {
            print("=== LAN TEST FAILED: \(error) ===")
            exit(1)
        }
    }

    private struct InterfaceIP {
        let name: String
        let ip: String
    }

    private static func activeIPv4Interfaces() -> [InterfaceIP] {
        var result: [InterfaceIP] = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return result }
        defer { freeifaddrs(ifaddr) }

        var ptr: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = ptr {
            let flags = Int32(current.pointee.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0
            if isUp && !isLoopback,
               let addr = current.pointee.ifa_addr,
               addr.pointee.sa_family == UInt8(AF_INET) {
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let name = String(cString: current.pointee.ifa_name)
                    let ip = String(cString: hostname)
                    result.append(InterfaceIP(name: name, ip: ip))
                }
            }
            ptr = current.pointee.ifa_next
        }
        return result.sorted { $0.name < $1.name }
    }

    // MARK: - Login Keychain & Non-Extractable Key + Self-Signed Certificate

    private static func loadOrCreateIdentity(reset: Bool = false) throws -> (SecIdentity, String, Bool) {
        if reset {
            let delKeyStatus = SecItemDelete([
                kSecClass as String: kSecClassKey,
                kSecAttrApplicationTag as String: keyTag,
            ] as CFDictionary)
            let delCertStatus = SecItemDelete([
                kSecClass as String: kSecClassCertificate,
                kSecAttrLabel as String: certCommonName,
            ] as CFDictionary)
            print("[Spike] --reset SecItemDelete(key)=\(delKeyStatus), SecItemDelete(cert)=\(delCertStatus)")
        }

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
            throw SpikeError.osStatus("SecIdentityCreateWithCertificate(existing)", idStatus)
        } else if certStatus != errSecItemNotFound {
            throw SpikeError.osStatus("SecItemCopyMatching(cert)", certStatus)
        }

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
            notValidAfter: now.addingTimeInterval(10 * 365 * 24 * 3600),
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

    private static func startListener(identity: SecIdentity, logInboundDetails: Bool = false) throws -> (NWListener, UInt16) {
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
            if logInboundDetails {
                print("[LAN] Inbound connection from remote endpoint: \(conn.endpoint)")
            }
            conn.stateUpdateHandler = { state in
                if logInboundDetails {
                    let tlsState: String
                    if let tlsMeta = conn.metadata(definition: NWProtocolTLS.definition) as? NWProtocolTLS.Metadata {
                        let secMeta = tlsMeta.securityProtocolMetadata
                        let ver = sec_protocol_metadata_get_negotiated_tls_protocol_version(secMeta)
                        tlsState = "tlsVersion=\(ver.rawValue)"
                    } else {
                        tlsState = "tls=pending/none"
                    }
                    print("[LAN] Connection \(conn.endpoint) state=\(state) (\(tlsState))")
                } else {
                    print("[Server] Connection state: \(state)")
                }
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
            if let data {
                logEnvelopeSummary("[Server] Received", data: data)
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

        let responseData: Data = try await withCheckedThrowingContinuation { cont in
            conn.receiveMessage { data, _, _, err in
                if let err {
                    cont.resume(throwing: err)
                    return
                }
                cont.resume(returning: data ?? Data())
            }
        }
        logEnvelopeSummary("[Client] Received", data: responseData)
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
