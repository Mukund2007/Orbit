package com.ecosync.app.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

class PinnedFingerprintTrustManager(
    expectedFingerprint: String,
    private val onVerified: () -> Unit = {},
) : X509TrustManager {

    private val expectedNormalized: String = normalizeFingerprint(expectedFingerprint)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificates are not supported")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Empty server certificate chain")
        }
        val actual = sha256Fingerprint(chain[0].encoded)
        if (!constantTimeEquals(actual, expectedNormalized)) {
            throw CertificateException("Certificate fingerprint mismatch")
        }
        onVerified()
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        fun sha256Fingerprint(derBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(derBytes)
            return digest.joinToString(":") { "%02X".format(it) }
        }

        fun normalizeFingerprint(input: String): String {
            return input.trim()
                .removePrefix("SHA256:")
                .uppercase()
        }

        fun constantTimeEquals(a: String, b: String): Boolean {
            val aBytes = a.toByteArray(Charsets.UTF_8)
            val bBytes = b.toByteArray(Charsets.UTF_8)
            if (aBytes.size != bBytes.size) return false
            var diff = 0
            for (i in aBytes.indices) {
                diff = diff or (aBytes[i].toInt() xor bBytes[i].toInt())
            }
            return diff == 0
        }

        fun createPinnedSslSocketFactory(
            trustManager: PinnedFingerprintTrustManager,
        ): SSLSocketFactory {
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), SecureRandom())
            return sslContext.socketFactory
        }

        /**
         * Hostname checks are skipped ONLY because the leaf certificate's SHA-256
         * fingerprint is strictly pinned by [PinnedFingerprintTrustManager].
         */
        val pinnedHostnameVerifier = HostnameVerifier { _, _ -> true }
    }
}
