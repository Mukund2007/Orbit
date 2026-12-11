package com.ecosync.app

import com.ecosync.app.diagnostics.DiagnosticsRingBuffer
import com.ecosync.app.network.BackoffSchedule
import com.ecosync.app.network.HeartbeatTracker
import com.ecosync.app.network.NsdMatcher
import com.ecosync.app.protocol.EnvelopeBuilder
import com.ecosync.app.protocol.EnvelopeHeader
import com.ecosync.app.protocol.PairOkPayload
import com.ecosync.app.protocol.PairingQrPayload
import com.ecosync.app.security.EcoSyncLogger
import com.ecosync.app.security.PinnedFingerprintTrustManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest
import java.security.Principal
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

class EcoSyncSpikeTest {

    private val validFingerprint = (0 until 32).joinToString(":") { "%02X".format(it) }

    @Test
    fun qrAndEnvelopeParsing() {
        val qrJson = """
            {
              "v": 1,
              "deviceId": "mac-123",
              "deviceName": "Test MacBook",
              "host": "10.0.0.5",
              "port": 8765,
              "certFingerprint": "$validFingerprint",
              "pairToken": "tok-abc"
            }
        """.trimIndent()
        val qr = PairingQrPayload.parse(qrJson)
        assertEquals(1, qr.v)
        assertEquals("mac-123", qr.deviceId)
        assertEquals("10.0.0.5", qr.host)
        assertEquals(8765, qr.port)
        assertEquals("tok-abc", qr.pairToken)

        val hello = EnvelopeBuilder.buildHello(
            deviceId = "android-1",
            deviceName = "Galaxy S23",
            appVersion = "0.1.0",
            pairToken = "tok-abc",
            id = "id-1",
            ts = 12345L,
        )
        val header = EnvelopeHeader.parse(hello)
        assertEquals(1, header.v)
        assertEquals("hello", header.type)
        assertEquals("id-1", header.id)
        assertEquals("android-1", header.payload.getString("deviceId"))
        assertEquals("tok-abc", header.payload.getString("pairToken"))
    }

    @Test
    fun fingerprintCalculationMatchesStandardSha256() {
        val sampleDer = byteArrayOf(0x30, 0x82.toByte(), 0x01, 0x0A, 0x05, 0x00)
        val expected = MessageDigest.getInstance("SHA-256")
            .digest(sampleDer)
            .joinToString(":") { "%02X".format(it) }

        val actual = PinnedFingerprintTrustManager.sha256Fingerprint(sampleDer)
        assertEquals(expected, actual)
        assertEquals(expected, PinnedFingerprintTrustManager.normalizeFingerprint("SHA256:${expected.lowercase()}"))
    }

    @Test
    fun trustManagerAcceptsMatchingCertAndRejectsWrongCert() {
        val rightDer = "valid-leaf-cert-der".toByteArray()
        val wrongDer = "evil-leaf-cert-der".toByteArray()
        val expectedPin = PinnedFingerprintTrustManager.sha256Fingerprint(rightDer)

        var verifiedCallbackCalled = false
        val tm = PinnedFingerprintTrustManager(expectedPin) {
            verifiedCallbackCalled = true
        }

        // Right cert -> accepted
        tm.checkServerTrusted(arrayOf(FakeX509Certificate(rightDer)), "ECDHE_ECDSA")
        assertTrue(verifiedCallbackCalled)

        // Wrong cert -> rejected
        try {
            tm.checkServerTrusted(arrayOf(FakeX509Certificate(wrongDer)), "ECDHE_ECDSA")
            fail("Expected CertificateException for wrong certificate")
        } catch (_: CertificateException) {
            // Expected
        }
    }

    @Test
    fun backoffScheduleCapsAt30Seconds() {
        assertEquals(1_000L, BackoffSchedule.delayMsForAttempt(1))
        assertEquals(2_000L, BackoffSchedule.delayMsForAttempt(2))
        assertEquals(4_000L, BackoffSchedule.delayMsForAttempt(3))
        assertEquals(8_000L, BackoffSchedule.delayMsForAttempt(4))
        assertEquals(16_000L, BackoffSchedule.delayMsForAttempt(5))
        assertEquals(30_000L, BackoffSchedule.delayMsForAttempt(6))
        assertEquals(30_000L, BackoffSchedule.delayMsForAttempt(12))
    }

    @Test
    fun fullPairingLogsNeverContainPairTokenOrDeviceSecret() {
        val capturedLogs = mutableListOf<String>()
        val originalSink = EcoSyncLogger.sink
        EcoSyncLogger.sink = { tag, msg -> capturedLogs.add("[$tag] $msg") }

        try {
            val secretToken = "SUPER_SECRET_PAIR_TOKEN_9f8e7d6c5b4a"
            val secretDevice = "SUPER_SECRET_DEVICE_SECRET_1a2b3c4d5e6f"

            val qr = PairingQrPayload.parse(
                """
                {"v":1,"deviceId":"mac-1","deviceName":"Mac","host":"10.0.0.2","port":8765,"certFingerprint":"$validFingerprint","pairToken":"$secretToken"}
                """.trimIndent(),
            )
            EcoSyncLogger.log("Pair", "Parsed QR for ${qr.deviceName}")

            val initialHello = EnvelopeBuilder.buildHello("and-1", "S23", "0.1.0", pairToken = qr.pairToken, id = "h-1")
            val initialHeader = EnvelopeHeader.parse(initialHello)
            EcoSyncLogger.logEnvelope("SEND", initialHeader.type, initialHeader.id)

            val pairOkJson = """
                {"v":1,"type":"pair_ok","id":"p-1","ts":1000,"payload":{"deviceId":"mac-1","deviceName":"Mac","sessionId":"s-1","heartbeatIntervalMs":15000,"deviceSecret":"$secretDevice"}}
            """.trimIndent()
            val pairOkHeader = EnvelopeHeader.parse(pairOkJson)
            EcoSyncLogger.logEnvelope("RECV", pairOkHeader.type, pairOkHeader.id)
            val pairOk = PairOkPayload.fromJson(pairOkHeader.payload)

            val reconnectHello = EnvelopeBuilder.buildHello("and-1", "S23", "0.1.0", deviceSecret = pairOk.deviceSecret, id = "h-2")
            val reconnectHeader = EnvelopeHeader.parse(reconnectHello)
            EcoSyncLogger.logEnvelope("SEND", reconnectHeader.type, reconnectHeader.id)

            val allLogs = capturedLogs.joinToString("\n")
            assertTrue(capturedLogs.isNotEmpty())
            assertFalse("pairToken leaked into logs!", allLogs.contains(secretToken))
            assertFalse("deviceSecret leaked into logs!", allLogs.contains(secretDevice))
        } finally {
            EcoSyncLogger.sink = originalSink
        }
    }

    @Test
    fun qrParserRejectsPortZeroAndOutOfRangeAndNonInt() {
        val badPorts = listOf("0", "-1", "65536", "\"8765\"", "8765.5", "null")
        for (badPort in badPorts) {
            val json = """
                {"v":1,"deviceId":"mac-1","deviceName":"Mac","host":"10.0.0.2","port":$badPort,"certFingerprint":"$validFingerprint","pairToken":"tok-1"}
            """.trimIndent()
            try {
                PairingQrPayload.parse(json)
                fail("Expected rejection for port=$badPort")
            } catch (_: Exception) {
                // Expected
            }
        }
    }

    @Test
    fun qrParserRejectsMalformedFingerprint() {
        val badFps = listOf("not-a-fp", "AA:BB:CC", validFingerprint.replace("00:", "ZZ:"))
        for (badFp in badFps) {
            val json = """
                {"v":1,"deviceId":"mac-1","deviceName":"Mac","host":"10.0.0.2","port":8765,"certFingerprint":"$badFp","pairToken":"tok-1"}
            """.trimIndent()
            try {
                PairingQrPayload.parse(json)
                fail("Expected rejection for fingerprint=$badFp")
            } catch (_: Exception) {
                // Expected
            }
        }
    }

    @Test
    fun heartbeatTimeoutAndLatencyCalculation() {
        val hb = HeartbeatTracker(pingIntervalMs = 15_000L, pongTimeoutMs = 10_000L)
        val seq1 = hb.startPing(nowMs = 1_000L)
        assertEquals(1, seq1)
        assertFalse(hb.isPongTimedOut(nowMs = 10_999L))

        // Wrong seq does not clear timeout
        assertEquals(null, hb.onPongReceived(seq = 999, nowMs = 1_050L))
        assertTrue(hb.isPongTimedOut(nowMs = 11_000L))

        // Matching pong returns latency and clears timeout
        val seq2 = hb.startPing(nowMs = 20_000L)
        assertEquals(2, seq2)
        val latency = hb.onPongReceived(seq = 2, nowMs = 20_042L)
        assertEquals(42L, latency)
        assertFalse(hb.isPongTimedOut(nowMs = 35_000L))
    }

    @Test
    fun nsdMatchesMacByDeviceIdInTxtRecord() {
        val txt = mapOf(
            "deviceId" to "mac-uuid-123".toByteArray(Charsets.UTF_8),
            "v" to "1".toByteArray(Charsets.UTF_8),
        )
        assertTrue(NsdMatcher.matchesDeviceId(txt, "mac-uuid-123"))
        assertFalse(NsdMatcher.matchesDeviceId(txt, "other-mac"))
        assertFalse(NsdMatcher.matchesDeviceId(emptyMap(), "mac-uuid-123"))
    }

    @Test
    fun diagnosticsRingBufferCapsAt200Events() {
        val buf = DiagnosticsRingBuffer(maxEvents = 200)
        for (i in 1..250) {
            buf.add("Test", "event-$i", nowMs = i.toLong())
        }
        val snap = buf.snapshot()
        assertEquals(200, snap.size)
        assertEquals("event-51", snap.first().message)
        assertEquals("event-250", snap.last().message)
    }
}

private class FakeX509Certificate(private val derBytes: ByteArray) : X509Certificate() {
    override fun getEncoded(): ByteArray = derBytes
    override fun verify(key: PublicKey?) {}
    override fun verify(key: PublicKey?, sigProvider: String?) {}
    override fun toString(): String = "FakeX509Certificate"
    override fun getPublicKey(): PublicKey = throw UnsupportedOperationException()
    override fun checkValidity() {}
    override fun checkValidity(date: Date?) {}
    override fun getVersion(): Int = 3
    override fun getSerialNumber(): BigInteger = BigInteger.ONE
    override fun getIssuerDN(): Principal = X500Principal("CN=Test")
    override fun getSubjectDN(): Principal = X500Principal("CN=Test")
    override fun getNotBefore(): Date = Date(0)
    override fun getNotAfter(): Date = Date(Long.MAX_VALUE)
    override fun getTBSCertificate(): ByteArray = derBytes
    override fun getSignature(): ByteArray = ByteArray(0)
    override fun getSigAlgName(): String = "SHA256withECDSA"
    override fun getSigAlgOID(): String = "1.2.840.10045.4.3.2"
    override fun getSigAlgParams(): ByteArray? = null
    override fun getIssuerUniqueID(): BooleanArray? = null
    override fun getSubjectUniqueID(): BooleanArray? = null
    override fun getKeyUsage(): BooleanArray? = null
    override fun getBasicConstraints(): Int = -1
    override fun hasUnsupportedCriticalExtension(): Boolean = false
    override fun getCriticalExtensionOIDs(): MutableSet<String>? = null
    override fun getNonCriticalExtensionOIDs(): MutableSet<String>? = null
    override fun getExtensionValue(oid: String?): ByteArray? = null
}
