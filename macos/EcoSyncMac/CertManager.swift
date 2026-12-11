import Foundation
import Security
import CryptoKit
import X509
import SwiftASN1

enum CertManager {
    static let keyLabel = "com.ecosync.mac.tls.key"
    static let keyTag = "com.ecosync.mac.tls.tag".data(using: .utf8)!
    static let certCommonName = "EcoSync Mac TLS"

    struct IdentityBundle {
        let identity: SecIdentity
        let fingerprint: String
        let loadedExisting: Bool
    }

    enum CertError: Error, CustomStringConvertible {
        case osStatus(String, OSStatus)
        case message(String)

        var description: String {
            switch self {
            case .osStatus(let op, let status):
                return "\(op) failed with OSStatus \(status)"
            case .message(let msg):
                return msg
            }
        }
    }

    /// Loads the TLS identity from the standard macOS login keychain, or creates a new
    /// non-extractable P-256 key + 10-year self-signed X.509 certificate if none exists.
    /// Existing Keychain items are only deleted when `reset == true` (explicit `--reset`).
    static func loadOrCreateIdentity(reset: Bool = false) throws -> IdentityBundle {
        if reset {
            let delKeyStatus = SecItemDelete([
                kSecClass as String: kSecClassKey,
                kSecAttrApplicationTag as String: keyTag,
            ] as CFDictionary)
            let delCertStatus = SecItemDelete([
                kSecClass as String: kSecClassCertificate,
                kSecAttrLabel as String: certCommonName,
            ] as CFDictionary)
            EcoSyncLogger.log("Cert", "--reset SecItemDelete(key)=\(delKeyStatus) SecItemDelete(cert)=\(delCertStatus)")
        }

        let certQuery: [String: Any] = [
            kSecClass as String: kSecClassCertificate,
            kSecAttrLabel as String: certCommonName,
            kSecReturnRef as String: true,
        ]
        var certRef: CFTypeRef?
        let certStatus = SecItemCopyMatching(certQuery as CFDictionary, &certRef)
        EcoSyncLogger.log("Cert", "SecItemCopyMatching(cert) OSStatus=\(certStatus)")

        if certStatus == errSecSuccess, let cert = certRef {
            let secCert = cert as! SecCertificate
            var identity: SecIdentity?
            let idStatus = SecIdentityCreateWithCertificate(nil, secCert, &identity)
            EcoSyncLogger.log("Cert", "SecIdentityCreateWithCertificate(existing) OSStatus=\(idStatus)")
            if idStatus == errSecSuccess, let identity {
                let der = SecCertificateCopyData(secCert) as Data
                return IdentityBundle(identity: identity, fingerprint: sha256Hex(der), loadedExisting: true)
            }
            throw CertError.osStatus("SecIdentityCreateWithCertificate(existing)", idStatus)
        } else if certStatus != errSecItemNotFound {
            throw CertError.osStatus("SecItemCopyMatching(cert)", certStatus)
        }

        // Generate non-extractable P-256 private key directly in login keychain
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
            throw CertError.message("SecKeyCreateRandomKey failed: \(errDesc)")
        }
        EcoSyncLogger.log("Cert", "Generated non-extractable P-256 key in login keychain")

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
            throw CertError.message("SecCertificateCreateWithData returned nil")
        }

        let addCertQuery: [String: Any] = [
            kSecClass as String: kSecClassCertificate,
            kSecValueRef as String: secCert,
            kSecAttrLabel as String: certCommonName,
        ]
        let addCertStatus = SecItemAdd(addCertQuery as CFDictionary, nil)
        EcoSyncLogger.log("Cert", "SecItemAdd(certificate) OSStatus=\(addCertStatus)")
        guard addCertStatus == errSecSuccess else {
            throw CertError.osStatus("SecItemAdd(certificate)", addCertStatus)
        }

        var identity: SecIdentity?
        let idStatus = SecIdentityCreateWithCertificate(nil, secCert, &identity)
        EcoSyncLogger.log("Cert", "SecIdentityCreateWithCertificate(new) OSStatus=\(idStatus)")
        guard idStatus == errSecSuccess, let identity else {
            throw CertError.osStatus("SecIdentityCreateWithCertificate(new)", idStatus)
        }

        return IdentityBundle(identity: identity, fingerprint: sha256Hex(certDER), loadedExisting: false)
    }

    static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02X", $0) }.joined(separator: ":")
    }
}
