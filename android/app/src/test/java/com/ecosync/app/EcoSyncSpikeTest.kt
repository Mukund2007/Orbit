package com.ecosync.app

import com.ecosync.app.data.ClipboardSyncHelper
import com.ecosync.app.data.DeviceControlMapper
import com.ecosync.app.diagnostics.DiagnosticsLog
import com.ecosync.app.diagnostics.DiagnosticsRingBuffer
import com.ecosync.app.diagnostics.HeartbeatSummaryTracker
import com.ecosync.app.diagnostics.HotspotDetector
import com.ecosync.app.diagnostics.ProcessExitFormatter
import com.ecosync.app.network.AndroidFileTransferManager
import com.ecosync.app.network.BackoffSchedule
import com.ecosync.app.network.ConnectSingleFlightGuard
import com.ecosync.app.network.HeartbeatTracker
import com.ecosync.app.network.NsdMatcher
import com.ecosync.app.protocol.BinaryChunkCodec
import com.ecosync.app.protocol.AppsListPayload
import com.ecosync.app.protocol.CallActionPayload
import com.ecosync.app.protocol.ClipSetPayload
import com.ecosync.app.protocol.DeviceControlPayload
import com.ecosync.app.protocol.DeviceControlResultPayload
import com.ecosync.app.protocol.DeviceStatePayload
import com.ecosync.app.protocol.EnvelopeBuilder
import com.ecosync.app.protocol.EnvelopeHeader
import com.ecosync.app.protocol.LaunchAppPayload
import com.ecosync.app.protocol.PhoneAppInfoPayload
import com.ecosync.app.protocol.WallpaperSyncPayload
import com.ecosync.app.protocol.FileCompletePayload
import com.ecosync.app.protocol.FileOfferPayload
import com.ecosync.app.protocol.NotifDismissPayload
import com.ecosync.app.protocol.NotifPostPayload
import com.ecosync.app.protocol.NotifReplyPayload
import com.ecosync.app.protocol.NotificationSanitizer
import com.ecosync.app.protocol.PairOkPayload
import com.ecosync.app.protocol.PairingQrPayload
import com.ecosync.app.security.EcoSyncLogger
import com.ecosync.app.security.PinnedFingerprintTrustManager
import com.ecosync.app.service.CallActionRouter
import com.ecosync.app.service.CallActionStep
import com.ecosync.app.service.CallMetadataExtractor
import com.ecosync.app.service.CallTimingInput
import com.ecosync.app.service.NotificationBridgeBus
import com.ecosync.app.service.NotificationFilterPolicy
import com.ecosync.app.service.TelephonyCallState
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.security.auth.x500.X500Principal

class EcoSyncSpikeTest {
    @Test
    fun wallpaperImageFitsWebSocketEnvelopeAndPreservesSource() {
        val bytes = ByteArray(45_000) { -1 }
        val payload = WallpaperSyncPayload(
            java.util.Base64.getEncoder().encodeToString(bytes), BinaryChunkCodec.sha256Hex(bytes), "system",
        )
        val text = EnvelopeBuilder.buildWallpaperSync(payload)
        assertTrue(text.toByteArray().size <= 65_536)
        assertEquals(payload, WallpaperSyncPayload.fromJson(EnvelopeHeader.parse(text).payload))
    }

    @Test
    fun nearbyRetryOnlyTargetsSavedMac() {
        assertFalse(NsdMatcher.matchesDeviceId(mapOf(
            "deviceId" to "mac-1".toByteArray(), "role" to "phone".toByteArray()
        ), "mac-1"))
        val protocol = com.ecosync.app.network.NearbyProtocol
        val hint = "EcoSync/1 reconnect mac-1"
        assertTrue(protocol.accepts(hint, "mac-1"))
        assertFalse(protocol.accepts(hint, null))
        assertFalse(protocol.accepts(hint, "mac-2"))
        assertFalse(protocol.accepts("$hint extra", "mac-1"))
        assertTrue(protocol.phoneName("M".repeat(100), "123abc").length <= 63)
        assertEquals("Android - 123abc", protocol.phoneName("", "123abc"))
    }

    @Test
    fun visibilityNameIsOptionalInDeviceState() {
        val state = DeviceStatePayload(0.5, false)
        val hidden = EnvelopeHeader.parse(EnvelopeBuilder.buildDeviceState(state))
        assertFalse(hidden.payload.has("nearbyName"))
        val visible = EnvelopeHeader.parse(EnvelopeBuilder.buildDeviceState(state, "Android - abc123"))
        assertEquals("Android - abc123", visible.payload.getString("nearbyName"))
    }

    @Test
    fun cancelledScanCannotStopItsReplacement() {
        val failures = mutableListOf<(Int) -> Unit>()
        val transport = object : com.ecosync.app.network.NsdDiscoveryTransport {
            override fun startDiscovery(
                onStarted: () -> Unit,
                onServiceFound: (String, String, ((com.ecosync.app.network.DiscoveredHost?) -> Unit) -> Unit) -> Unit,
                onStartFailed: (Int) -> Unit,
            ) {
                failures.add(onStartFailed)
            }

            override fun stopDiscovery() = Unit
        }
        val coordinator = com.ecosync.app.network.NsdDiscoveryCoordinator(transport)
        val results = mutableListOf<String>()
        coordinator.discover(10_000L) { results.add("old") }
        coordinator.discover(10_000L) { results.add("new") }
        failures.first()(1)
        assertTrue(results.isEmpty())
        failures.last()(1)
        assertEquals(listOf("new"), results)
    }

    @Test
    fun supersededDiscoveryCannotOpenAnotherSocket() {
        val guard = ConnectSingleFlightGuard()
        val old = guard.tryBegin(false)!!
        val current = guard.tryBegin(false, preempt = true)!!
        assertFalse(guard.owns(old))
        assertTrue(guard.owns(current))
        guard.release(current)
        assertFalse(guard.owns(current))
    }

    @Test
    fun preHelloRejectionPreservesPairingButInvalidSecretsStillRequirePairing() {
        val policy = com.ecosync.app.network.ErrorActionPolicy
        for (message in listOf("Authenticate with hello first", "Not authenticated")) {
            assertTrue(policy.decide("UNAUTHORIZED", true, true, message) is com.ecosync.app.network.ErrorRecoveryAction.Reconnect)
            assertTrue(policy.decide("UNAUTHORIZED", true, false, message) is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage)
        }
        for (message in listOf("Invalid deviceSecret", "Unknown deviceId", "No paired device")) {
            assertEquals(com.ecosync.app.network.ErrorRecoveryAction.ClearCredentialsAndStop,
                policy.decide("UNAUTHORIZED", true, true, message))
        }
    }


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

    @Test
    fun binaryChunkCodecRoundTripAndFileNameSanitization() {
        val id = java.util.UUID.randomUUID()
        val payload = "android-chunk-bytes".toByteArray()
        val encoded = BinaryChunkCodec.encode(id, 49_152L, payload)
        val decoded = BinaryChunkCodec.decode(encoded)!!
        assertEquals(id, decoded.transferId)
        assertEquals(49_152L, decoded.offset)
        assertEquals("android-chunk-bytes", String(decoded.chunk))
        assertEquals("photo.jpg", BinaryChunkCodec.sanitizeFileName("../../path/photo.jpg"))
        assertEquals("secretfile.txt", BinaryChunkCodec.sanitizeFileName("...secret\u0007\nfile.txt"))
        val longName = "a".repeat(200) + ".pdf"
        val sanitized = BinaryChunkCodec.sanitizeFileName(longName)
        assertTrue(sanitized.length <= 128)
        assertTrue(sanitized.endsWith(".pdf"))
    }

    @Test
    fun sensitiveClipboardFlagIsSkipped() {
        val helper = ClipboardSyncHelper("android-self")
        assertEquals(null, helper.prepareLocalClip("otp-123456", isSensitive = true))
        val normal = helper.prepareLocalClip("normal text", isSensitive = false)
        assertTrue(normal != null)
    }

    @Test
    fun androidFileTransferHardeningChecks() {
        val tempDir = java.nio.file.Files.createTempDirectory("ecosync_and_ft_").toFile()
        try {
            val stale = java.io.File(tempDir, "ecosync_stale.part").apply { writeBytes(byteArrayOf(1, 2)) }
            assertTrue(stale.exists())

            val ftm = AndroidFileTransferManager(
                tempDir = tempDir,
                maxInFlightBytes = 100L,
                freeSpaceProvider = { 100_000_000L },
            )
            assertFalse("Stale .part file must be removed on init", stale.exists())

            // Out-of-bounds chunk -> rejected & temp deleted
            val tx1 = java.util.UUID.randomUUID()
            assertTrue(ftm.handleOffer(FileOfferPayload(tx1.toString(), "a.bin", 10L, "application/octet-stream", "0".repeat(64))).first)
            val part1 = java.io.File(tempDir, "ecosync_${tx1}.part")
            assertTrue(part1.exists())
            assertFalse(ftm.handleBinaryChunk(BinaryChunkCodec.encode(tx1, 0L, ByteArray(11))))
            assertFalse("Temp file must be deleted on invalid chunk", part1.exists())

            // Overlapping chunk -> rejected & temp deleted
            val tx2 = java.util.UUID.randomUUID()
            assertTrue(ftm.handleOffer(FileOfferPayload(tx2.toString(), "b.bin", 10L, "application/octet-stream", "0".repeat(64))).first)
            assertTrue(ftm.handleBinaryChunk(BinaryChunkCodec.encode(tx2, 0L, ByteArray(5))))
            assertFalse(ftm.handleBinaryChunk(BinaryChunkCodec.encode(tx2, 2L, ByteArray(3))))
            assertFalse(java.io.File(tempDir, "ecosync_${tx2}.part").exists())

            // In-flight cap exceeded -> rejected with busy
            val tx3 = java.util.UUID.randomUUID()
            assertTrue(ftm.handleOffer(FileOfferPayload(tx3.toString(), "c.bin", 80L, "application/octet-stream", "0".repeat(64))).first)
            val tx4 = java.util.UUID.randomUUID()
            val capRes = ftm.handleOffer(FileOfferPayload(tx4.toString(), "d.bin", 30L, "application/octet-stream", "0".repeat(64)))
            assertFalse(capRes.first)
            assertEquals("busy", capRes.second)

            // Cancel deletes temp file
            ftm.cancelAll()
            assertFalse(java.io.File(tempDir, "ecosync_${tx3}.part").exists())

            // Free space check
            val lowSpaceFtm = AndroidFileTransferManager(
                tempDir = tempDir,
                maxInFlightBytes = 1_000_000L,
                freeSpaceProvider = { 10_000_000L },
            )
            val lowRes = lowSpaceFtm.handleOffer(FileOfferPayload(java.util.UUID.randomUUID().toString(), "e.bin", 100L, "application/octet-stream", "0".repeat(64)))
            assertFalse(lowRes.first)
            assertEquals("insufficient_space", lowRes.second)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun clipboardLoopPreventionIgnoresSelfAndDuplicateHash() {
        val helper = ClipboardSyncHelper("android-self")
        val first = helper.prepareLocalClip("Hello Mac")!!
        assertEquals("android-self", first.originDeviceId)
        // Duplicate local hash ignored
        assertEquals(null, helper.prepareLocalClip("Hello Mac"))

        // Self-originated remote clip ignored
        assertFalse(helper.shouldApplyRemote(first))

        // Valid remote clip applied once, duplicate ignored
        val remoteText = "From Mac"
        val remoteClip = ClipSetPayload(
            mimeType = "text/plain",
            text = remoteText,
            sha256 = BinaryChunkCodec.sha256Hex(remoteText.toByteArray()),
            originDeviceId = "mac-1",
        )
        assertTrue(helper.shouldApplyRemote(remoteClip))
        assertFalse(helper.shouldApplyRemote(remoteClip))
    }

    @Test
    fun phase2EnvelopeParsingAndBuilding() {
        val offer = FileOfferPayload("tx-1", "doc.pdf", 2048L, "application/pdf", "abcd")
        val offerJson = EnvelopeBuilder.buildFileOffer(offer)
        val header = EnvelopeHeader.parse(offerJson)
        assertEquals("file_offer", header.type)
        val parsedOffer = FileOfferPayload.fromJson(header.payload)
        assertEquals("doc.pdf", parsedOffer.fileName)
        assertEquals(2048L, parsedOffer.sizeBytes)

        val completeJson = EnvelopeBuilder.buildFileComplete("tx-1", "abcd", true)
        val cHeader = EnvelopeHeader.parse(completeJson)
        assertEquals("file_complete", cHeader.type)
        val parsedComplete = FileCompletePayload.fromJson(cHeader.payload)
        assertTrue(parsedComplete.ok)
    }

    @Test
    fun notificationSanitizerFiltersSelfOngoingGroupSensitiveAndTruncates() {
        assertFalse(NotificationSanitizer.shouldMirror("com.ecosync.app", false, false, false, "EcoSync", "Connected"))
        assertFalse(NotificationSanitizer.shouldMirror("com.whatsapp", true, false, false, "Backup", "Running"))
        assertTrue(NotificationSanitizer.shouldMirror("com.whatsapp", true, false, true, "Alex", "Incoming call"))
        assertFalse(NotificationSanitizer.shouldMirror("com.whatsapp", false, true, false, "3 messages", ""))
        assertFalse(
            NotificationSanitizer.shouldMirror(
                "com.android.mms",
                false,
                false,
                false,
                "Messages",
                "Sensitive notification content hidden",
                redactedPlaceholder = "Sensitive notification content hidden",
            ),
        )
        assertTrue(NotificationSanitizer.shouldMirror("com.whatsapp", false, false, false, "Alex", "Hello!"))

        val longText = "x".repeat(2_500)
        val truncated = NotificationSanitizer.truncate(longText, 2_048)
        assertEquals(2_048, truncated.length)
        assertTrue(truncated.endsWith("…"))
    }

    @Test
    fun notificationSanitizerSkipsVisibilitySecretAndNonEnglishRedactedContent() {
        val frenchPlaceholder = "Contenu de notification sensible masqué"
        assertFalse(NotificationSanitizer.shouldMirror("com.whatsapp", false, false, false, "Alex", "Secret message", isSecret = true))
        assertFalse(
            NotificationSanitizer.shouldMirror(
                "com.android.mms",
                false,
                false,
                false,
                "Messages",
                frenchPlaceholder,
                redactedPlaceholder = frenchPlaceholder,
            ),
        )
        assertTrue(
            NotificationSanitizer.shouldMirror(
                "com.whatsapp",
                false,
                false,
                false,
                "Alex",
                "Bonjour",
                isSecret = false,
                redactedPlaceholder = frenchPlaceholder,
            ),
        )
    }

    @Test
    fun phase3EnvelopeParsingAndBuilding() {
        val post = NotifPostPayload(
            notifId = "n-123",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            title = "Sam",
            text = "Hey!",
            timestampMs = 1_700_000_000L,
            canReply = true,
            replyLabel = "Reply",
            isCall = true,
            callState = "active",
            callConnectedAtMs = 1_700_000_005_000L,
            callElapsedMs = 3_500L,
        )
        val postHeader = EnvelopeHeader.parse(EnvelopeBuilder.buildNotifPost(post))
        assertEquals("notif_post", postHeader.type)
        assertEquals("com.whatsapp", postHeader.payload.getString("packageName"))
        assertTrue(postHeader.payload.getBoolean("canReply"))
        assertEquals("active", postHeader.payload.getString("callState"))
        assertEquals(1_700_000_005_000L, postHeader.payload.getLong("callConnectedAtMs"))
        assertEquals(3_500L, postHeader.payload.getLong("callElapsedMs"))

        val actionResHeader = EnvelopeHeader.parse(
            EnvelopeBuilder.buildCallActionResult("c-1", "end", ok = false, error = "endCall=false"),
        )
        assertEquals("call_action_result", actionResHeader.type)
        assertEquals("end", actionResHeader.payload.getString("action"))
        assertFalse(actionResHeader.payload.getBoolean("ok"))
        assertEquals("endCall=false", actionResHeader.payload.getString("error"))

        val replyPayload = NotifReplyPayload.fromJson(
            org.json.JSONObject().put("notifId", "n-123").put("replyText", "On my way"),
        )
        assertEquals("On my way", replyPayload.replyText)

        val callPayload = CallActionPayload.fromJson(
            org.json.JSONObject().put("notifId", "c-1").put("action", "answer"),
        )
        assertEquals("answer", callPayload.action)

        val dismissHeader = EnvelopeHeader.parse(EnvelopeBuilder.buildNotifDismiss("n-123"))
        assertEquals("notif_dismiss", dismissHeader.type)
        assertEquals("n-123", NotifDismissPayload.fromJson(dismissHeader.payload).notifId)
    }

    @Test
    fun samsungDialerCallActionPrefersTelecomOverActivityIntent() {
        val samsungEndSteps = CallActionRouter.planSteps(
            packageName = "com.samsung.android.incallui",
            hasPendingIntent = true,
            isActivityPendingIntent = true,
            hasAnswerPhoneCallsPermission = true,
        )
        assertEquals(listOf(CallActionStep.TELECOM_MANAGER), samsungEndSteps)

        val samsungNoPermSteps = CallActionRouter.planSteps(
            packageName = "com.samsung.android.incallui",
            hasPendingIntent = true,
            isActivityPendingIntent = true,
            hasAnswerPhoneCallsPermission = false,
        )
        assertTrue(samsungNoPermSteps.isEmpty())

        val voipSteps = CallActionRouter.planSteps(
            packageName = "com.whatsapp",
            hasPendingIntent = true,
            isActivityPendingIntent = false,
            hasAnswerPhoneCallsPermission = true,
        )
        assertEquals(listOf(CallActionStep.PENDING_INTENT, CallActionStep.TELECOM_MANAGER), voipSteps)
    }

    @Test
    fun callMetadataExtractorUsesNotifWhenWithoutChronometerAndTracksAnswerJump() {
        val ringing = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = true,
                hasDeclineIntent = true,
                hasHangUpIntent = false,
                callType = 1,
                showsChronometer = false,
                notifWhenMs = 1_700_000_000_000L,
                text = "Incoming call",
                subText = "",
                nowMs = 1_700_000_002_000L,
            ),
        )
        assertEquals("ringing", ringing.state)
        assertEquals(null, ringing.connectedAtMs)

        val dialing = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = true,
                callType = 2,
                showsChronometer = false,
                notifWhenMs = 1_700_000_005_000L,
                text = "Dialing…",
                subText = "",
                nowMs = 1_700_000_006_000L,
            ),
        )
        assertEquals("dialing", dialing.state)
        assertEquals(null, dialing.connectedAtMs)

        val samsungActive = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = true,
                callType = 2,
                showsChronometer = false,
                notifWhenMs = 1_700_000_050_000L,
                text = "",
                subText = "",
                nowMs = 1_700_000_062_000L,
            ),
        )
        assertEquals("active", samsungActive.state)
        assertEquals(1_700_000_050_000L, samsungActive.connectedAtMs)
        assertEquals(12_000L, samsungActive.elapsedMs)

        val answerJump = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = true,
                callType = 2,
                showsChronometer = false,
                notifWhenMs = 1_700_000_007_000L,
                text = "",
                subText = "",
                nowMs = 1_700_000_007_200L,
                previousState = "active",
                previousNotifWhenMs = 1_700_000_000_000L,
                previousConnectedAtMs = 1_700_000_000_000L,
            ),
        )
        assertEquals("active", answerJump.state)
        assertEquals(1_700_000_007_000L, answerJump.connectedAtMs)
        assertEquals(200L, answerJump.elapsedMs)

        val steadyUpdate = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = true,
                callType = 2,
                showsChronometer = false,
                notifWhenMs = 1_700_000_007_000L,
                text = "",
                subText = "",
                nowMs = 1_700_000_020_000L,
                previousState = "active",
                previousNotifWhenMs = 1_700_000_007_000L,
                previousConnectedAtMs = 1_700_000_007_000L,
            ),
        )
        assertEquals(1_700_000_007_000L, steadyUpdate.connectedAtMs)
        assertEquals(13_000L, steadyUpdate.elapsedMs)
    }

    @Test
    fun phase4DeviceControlMappingAndEnvelopeRoundTrip() {
        assertEquals(0.5, DeviceControlMapper.volumeIndexToNormalized(7, 14), 0.001)
        assertEquals(15, DeviceControlMapper.normalizedToVolumeIndex(1.0, 15))
        assertEquals(0, DeviceControlMapper.normalizedToVolumeIndex(-0.5, 15))
        assertEquals("vibrate", DeviceControlMapper.ringerModeToString(android.media.AudioManager.RINGER_MODE_VIBRATE))
        assertEquals(android.media.AudioManager.RINGER_MODE_SILENT, DeviceControlMapper.stringToRingerMode("silent"))

        val stateEnv = EnvelopeHeader.parse(
            EnvelopeBuilder.buildDeviceState(
                DeviceStatePayload(
                    volume = 0.7,
                    muted = false,
                    brightness = 0.45,
                    ringerMode = "normal",
                    batteryPercent = 82,
                    isCharging = true,
                ),
            ),
        )
        assertEquals("device_state", stateEnv.type)
        val parsedState = DeviceStatePayload.fromJson(stateEnv.payload)
        assertEquals(0.7, parsedState.volume, 0.001)
        assertEquals(0.45, parsedState.brightness!!, 0.001)
        assertEquals("normal", parsedState.ringerMode)
        assertEquals(82, parsedState.batteryPercent)
        assertEquals(true, parsedState.isCharging)

        val ctrlEnv = EnvelopeHeader.parse(
            EnvelopeBuilder.buildDeviceControl(
                DeviceControlPayload(target = "brightness", value = 0.8),
            ),
        )
        assertEquals("device_control", ctrlEnv.type)
        val parsedCtrl = DeviceControlPayload.fromJson(ctrlEnv.payload)
        assertEquals("brightness", parsedCtrl.target)
        assertEquals(0.8, parsedCtrl.value!!, 0.001)

        val resEnv = EnvelopeHeader.parse(
            EnvelopeBuilder.buildDeviceControlResult("ringer_mode", ok = false, error = "DND required"),
        )
        assertEquals("device_control_result", resEnv.type)
        val parsedRes = DeviceControlResultPayload.fromJson(resEnv.payload)
        assertFalse(parsedRes.ok)
        assertEquals("DND required", parsedRes.error)

        val wpEnv = EnvelopeHeader.parse(
            EnvelopeBuilder.buildWallpaperSync(WallpaperSyncPayload(imageBase64 = "/9j/4AAQ", sha256 = "abc123")),
        )
        assertEquals("wallpaper_sync", wpEnv.type)
        val parsedWp = WallpaperSyncPayload.fromJson(wpEnv.payload)
        assertEquals("/9j/4AAQ", parsedWp.imageBase64)
        assertEquals("abc123", parsedWp.sha256)

        val appsEnv = EnvelopeHeader.parse(
            EnvelopeBuilder.buildAppsList(
                AppsListPayload(
                    replace = true,
                    apps = listOf(PhoneAppInfoPayload("com.whatsapp", "WhatsApp", "AA==")),
                ),
            ),
        )
        assertEquals("apps_list", appsEnv.type)
        assertTrue(appsEnv.payload.getBoolean("replace"))
        assertEquals("com.whatsapp", appsEnv.payload.getJSONArray("apps").getJSONObject(0).getString("packageName"))
        assertEquals("com.whatsapp", LaunchAppPayload.fromJson(org.json.JSONObject().put("packageName", "com.whatsapp")).packageName)
    }

    @Test
    fun phase4LaunchAppResultEnvelopeBuildingAndParsing() {
        val okEnv = EnvelopeHeader.parse(EnvelopeBuilder.buildLaunchAppResult("com.whatsapp", ok = true))
        assertEquals("launch_app_result", okEnv.type)
        assertEquals("com.whatsapp", okEnv.payload.getString("packageName"))
        assertTrue(okEnv.payload.getBoolean("ok"))
        assertFalse(okEnv.payload.has("error"))

        val errEnv = EnvelopeHeader.parse(
            EnvelopeBuilder.buildLaunchAppResult("com.whatsapp", ok = false, error = "No launch intent for com.whatsapp"),
        )
        assertEquals("launch_app_result", errEnv.type)
        assertFalse(errEnv.payload.getBoolean("ok"))
        assertEquals("No launch intent for com.whatsapp", errEnv.payload.getString("error"))
    }

    @Test
    fun socketFailureClassifierDistinguishesRefusedNoRouteTimeoutTlsAndClosed() {
        assertEquals(
            "refused",
            com.ecosync.app.diagnostics.SocketFailureClassifier.classify(
                java.net.ConnectException("Connection refused (ECONNREFUSED)"),
            ),
        )
        // 3-second ConnectException wrapping NoRouteToHostException / ENETUNREACH must NOT be "refused"
        val noRoute = java.net.ConnectException("Failed to connect to /10.78.254.141:8765").apply {
            initCause(java.net.NoRouteToHostException("EHOSTUNREACH (No route to host)"))
        }
        assertEquals("network_not_ready", com.ecosync.app.diagnostics.SocketFailureClassifier.classify(noRoute))
        assertEquals(
            "network_not_ready",
            com.ecosync.app.diagnostics.SocketFailureClassifier.classify(
                java.net.ConnectException("Failed to connect to /10.78.254.141:8765"),
            ),
        )
        assertEquals(
            "timeout",
            com.ecosync.app.diagnostics.SocketFailureClassifier.classify(java.net.SocketTimeoutException("connect timed out")),
        )
        assertEquals(
            "TLS",
            com.ecosync.app.diagnostics.SocketFailureClassifier.classify(javax.net.ssl.SSLHandshakeException("Pin mismatch")),
        )
        assertEquals(
            "closed",
            com.ecosync.app.diagnostics.SocketFailureClassifier.classify(java.io.EOFException("EOF")),
        )
    }

    @Test
    fun parallelNsdPolicyAndCaseInsensitiveDeviceIdMatch() {
        // Battery-safe NSD policy: continuous during first 60s of outage, then 7s every 60s
        assertTrue(com.ecosync.app.network.NsdPolicy.shouldStartNsdWindow(outageDurationMs = 0L, msSinceLastNsdWindow = Long.MAX_VALUE, isNsdCurrentlyRunning = false))
        assertFalse(com.ecosync.app.network.NsdPolicy.shouldStartNsdWindow(outageDurationMs = 10_000L, msSinceLastNsdWindow = 5_000L, isNsdCurrentlyRunning = true))
        assertFalse(com.ecosync.app.network.NsdPolicy.shouldStartNsdWindow(outageDurationMs = 70_000L, msSinceLastNsdWindow = 20_000L, isNsdCurrentlyRunning = false))
        assertTrue(com.ecosync.app.network.NsdPolicy.shouldStartNsdWindow(outageDurationMs = 70_000L, msSinceLastNsdWindow = 60_000L, isNsdCurrentlyRunning = false))
        assertEquals(7_000L, com.ecosync.app.network.NsdPolicy.windowDurationMs(outageDurationMs = 70_000L))

        // Case-insensitive UUID match in NsdMatcher
        val txt = mapOf("deviceId" to "7B2F78B9-B544-4A0F-ABAF-F5CB420D0528".toByteArray())
        assertTrue(com.ecosync.app.network.NsdMatcher.matchesDeviceId(txt, "7b2f78b9-b544-4a0f-abaf-f5cb420d0528"))
    }

    @Test
    fun simulatedStalePortNsdTimeoutAndNetworkLossSequence() {
        // 1. Saved credentials point to stale port 8765 after Mac restarted on 54321
        var savedHost = "192.168.1.10"
        var savedPort = 8765
        var activeNetId: Long? = 100L
        var backoffAttempt = 0
        val events = mutableListOf<String>()

        fun simulateConnectAttempt(discovered: com.ecosync.app.network.DiscoveredHost?, serverListeningPort: Int): String {
            val targetHost = discovered?.host ?: savedHost
            val targetPort = discovered?.port ?: savedPort
            if (discovered != null) {
                savedHost = targetHost
                savedPort = targetPort
            }
            if (activeNetId == null) {
                events.add("fail:no_network")
                return "no_network"
            }
            return if (targetPort == serverListeningPort) {
                backoffAttempt = 0
                events.add("connected:$targetHost:$targetPort:net=$activeNetId")
                "connected"
            } else {
                backoffAttempt += 1
                val cls = com.ecosync.app.diagnostics.SocketFailureClassifier.classify(
                    java.net.ConnectException("Connection refused (ECONNREFUSED) $targetHost:$targetPort"),
                )
                events.add("fail:$cls:$targetHost:$targetPort:net=$activeNetId")
                cls
            }
        }

        // Step A: Wi-Fi lost -> activeNetId cleared
        activeNetId = null
        assertEquals("no_network", simulateConnectAttempt(discovered = null, serverListeningPort = 54321))

        // Step B: Wi-Fi restored on new Network handle (200L), but NSD times out (null) -> falls back to stale 8765 -> refused
        activeNetId = 200L
        backoffAttempt = 0
        assertEquals("refused", simulateConnectAttempt(discovered = null, serverListeningPort = 54321))
        assertEquals(1, backoffAttempt)

        // Step C: NSD succeeds on retry -> updates savedPort to 54321 -> connected
        assertEquals(
            "connected",
            simulateConnectAttempt(
                discovered = com.ecosync.app.network.DiscoveredHost("192.168.1.10", 54321),
                serverListeningPort = 54321,
            ),
        )
        assertEquals(0, backoffAttempt)
        assertEquals(54321, savedPort)
        assertEquals(
            listOf(
                "fail:no_network",
                "fail:refused:192.168.1.10:8765:net=200",
                "connected:192.168.1.10:54321:net=200",
            ),
            events,
        )
    }

    @Test
    fun fastNetworkNotReadyScheduleWithinFirst20SecondsThenNormalBackoff() {
        assertEquals(500L, BackoffSchedule.delayMsForFailure(1, "network_not_ready", 1_000L))
        assertEquals(1_000L, BackoffSchedule.delayMsForFailure(2, "network_not_ready", 3_000L))
        assertEquals(1_000L, BackoffSchedule.delayMsForFailure(3, "network_not_ready", 5_000L))
        assertEquals(2_000L, BackoffSchedule.delayMsForFailure(4, "network_not_ready", 8_000L))
        assertEquals(2_000L, BackoffSchedule.delayMsForFailure(5, "network_not_ready", 15_000L))
        // After 20s window, falls back to normal backoff
        assertEquals(16_000L, BackoffSchedule.delayMsForFailure(5, "network_not_ready", 25_000L))
        // Non-network_not_ready failures use normal backoff immediately
        assertEquals(1_000L, BackoffSchedule.delayMsForFailure(1, "refused", 1_000L))
        assertEquals(2_000L, BackoffSchedule.delayMsForFailure(2, "closed", 1_000L))
    }

    @Test
    fun nsdDiscoveryDeliversResolvedHostImmediatelyWithoutWaitingForWindowEnd() {
        val latch = java.util.concurrent.CountDownLatch(1)
        var delivered: com.ecosync.app.network.DiscoveredHost? = null
        var stopped = false

        val fakeTransport = object : com.ecosync.app.network.NsdDiscoveryTransport {
            override fun startDiscovery(
                onStarted: () -> Unit,
                onServiceFound: (String, String, ((com.ecosync.app.network.DiscoveredHost?) -> Unit) -> Unit) -> Unit,
                onStartFailed: (Int) -> Unit,
            ) {
                onStarted()
                // Simulate service found + async resolve arriving at t=150ms inside a 10_000ms window
                Thread {
                    Thread.sleep(150)
                    onServiceFound("mukund's MacBook Air", "_ecosync._tcp.") { onMatch ->
                        onMatch(com.ecosync.app.network.DiscoveredHost("10.78.254.141", 54321))
                    }
                }.start()
            }

            override fun stopDiscovery() {
                stopped = true
            }
        }

        val coordinator = com.ecosync.app.network.NsdDiscoveryCoordinator(fakeTransport)
        val startedNs = System.nanoTime()
        coordinator.discover(timeoutMs = 10_000L) { host ->
            delivered = host
            latch.countDown()
        }

        assertTrue("Expected NSD resolve well before 10s window end", latch.await(1_000L, java.util.concurrent.TimeUnit.MILLISECONDS))
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        assertTrue("Expected delivery within 1000ms, was ${elapsedMs}ms", elapsedMs < 1_000L)
        assertEquals(com.ecosync.app.network.DiscoveredHost("10.78.254.141", 54321), delivered)
        assertTrue("Expected timer/discovery stopped on resolve", stopped)
    }

    @Test
    fun errorActionPolicyHandlesAllServerErrorCodesAndStaleSocketRule() {
        // Fast reconnect (<= 1s) without unpairing
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.Reconnect(300L, "server_restart"),
            com.ecosync.app.network.ErrorActionPolicy.decide("SERVER_RESTART", fatal = true, hasStoredSecret = true),
        )
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.Reconnect(300L, "superseded"),
            com.ecosync.app.network.ErrorActionPolicy.decide("SUPERSEDED", fatal = true, hasStoredSecret = true),
        )

        // Normal backoff when paired
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.Reconnect(null, "hello_timeout"),
            com.ecosync.app.network.ErrorActionPolicy.decide("HELLO_TIMEOUT", fatal = true, hasStoredSecret = true),
        )
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.Reconnect(null, "message_too_large"),
            com.ecosync.app.network.ErrorActionPolicy.decide("MESSAGE_TOO_LARGE", fatal = true, hasStoredSecret = true),
        )
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.IgnoreNonFatal,
            com.ecosync.app.network.ErrorActionPolicy.decide("MESSAGE_TOO_LARGE", fatal = false, hasStoredSecret = true),
        )

        // Pairing errors stop when no stored secret, reconnect when already paired
        assertTrue(
            com.ecosync.app.network.ErrorActionPolicy.decide("INVALID_TOKEN", fatal = true, hasStoredSecret = false)
                is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage,
        )
        assertTrue(
            com.ecosync.app.network.ErrorActionPolicy.decide("RATE_LIMITED", fatal = true, hasStoredSecret = false)
                is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage,
        )
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.Reconnect(null, "rate_limited"),
            com.ecosync.app.network.ErrorActionPolicy.decide("RATE_LIMITED", fatal = true, hasStoredSecret = true),
        )

        // Unrecoverable
        assertTrue(
            com.ecosync.app.network.ErrorActionPolicy.decide("UNSUPPORTED_VERSION", fatal = true, hasStoredSecret = true)
                is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage,
        )
        assertEquals(
            com.ecosync.app.network.ErrorRecoveryAction.ClearCredentialsAndStop,
            com.ecosync.app.network.ErrorActionPolicy.decide("UNAUTHORIZED", fatal = true, hasStoredSecret = true),
        )
    }

    @Test
    fun errorActionPolicyMatrixAllCodesSecretAndFatalCombinations() {
        val allCodes = listOf(
            "SERVER_RESTART",
            "SUPERSEDED",
            "UNAUTHORIZED",
            "UNSUPPORTED_VERSION",
            "INVALID_TOKEN",
            "PAIRING_LOCKED",
            "RATE_LIMITED",
            "PAIRING_CLOSED",
            "HELLO_TIMEOUT",
            "MESSAGE_TOO_LARGE",
            "BAD_ENVELOPE",
        )
        for (code in allCodes) {
            for (fatal in listOf(false, true)) {
                for (hasSecret in listOf(false, true)) {
                    val action = com.ecosync.app.network.ErrorActionPolicy.decide(code, fatal = fatal, hasStoredSecret = hasSecret)
                    when (code) {
                        "UNAUTHORIZED" -> assertEquals(
                            "$code fatal=$fatal secret=$hasSecret",
                            com.ecosync.app.network.ErrorRecoveryAction.ClearCredentialsAndStop,
                            action,
                        )
                        "UNSUPPORTED_VERSION" -> assertTrue(
                            "$code fatal=$fatal secret=$hasSecret",
                            action is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage,
                        )
                        "SERVER_RESTART", "SUPERSEDED" -> assertEquals(
                            "$code fatal=$fatal secret=$hasSecret",
                            com.ecosync.app.network.ErrorRecoveryAction.Reconnect(300L, code.lowercase()),
                            action,
                        )
                        "INVALID_TOKEN", "PAIRING_LOCKED", "RATE_LIMITED", "PAIRING_CLOSED" -> {
                            if (!hasSecret) {
                                assertTrue(
                                    "$code fatal=$fatal secret=$hasSecret",
                                    action is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage,
                                )
                            } else {
                                assertEquals(
                                    "$code fatal=$fatal secret=$hasSecret",
                                    com.ecosync.app.network.ErrorRecoveryAction.Reconnect(null, code.lowercase()),
                                    action,
                                )
                            }
                        }
                        "HELLO_TIMEOUT", "MESSAGE_TOO_LARGE", "BAD_ENVELOPE" -> {
                            if (!fatal) {
                                assertEquals(
                                    "$code fatal=$fatal secret=$hasSecret",
                                    com.ecosync.app.network.ErrorRecoveryAction.IgnoreNonFatal,
                                    action,
                                )
                            } else if (!hasSecret) {
                                assertTrue(
                                    "$code fatal=$fatal secret=$hasSecret",
                                    action is com.ecosync.app.network.ErrorRecoveryAction.StopWithFatalMessage,
                                )
                            } else {
                                assertEquals(
                                    "$code fatal=$fatal secret=$hasSecret",
                                    com.ecosync.app.network.ErrorRecoveryAction.Reconnect(null, code.lowercase()),
                                    action,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun sameNetworkTimeoutAndUnreachableScheduleCapsAt10sWith4sTimeout() {
        val state = com.ecosync.app.network.ReconnectRetryState()
        val netId = 974068305933L
        val t0 = 1_000_000L
        assertTrue(state.onNetworkAvailable(netId, t0))
        // Initial pre-failure connect keeps default 10s timeout
        assertEquals(10_000L, state.nextConnectTimeoutMs(t0 + 100L, isInitialQrPair = false))

        // Unchanged network timeouts stay fast-capped: 1s, 2s, 4s, 8s, 10s, 10s with 4s connect timeout
        val expectedDelays = listOf(1_000L, 2_000L, 4_000L, 8_000L, 10_000L, 10_000L)
        var now = t0 + 30_000L
        for ((idx, expected) in expectedDelays.withIndex()) {
            val (attempt, delay) = state.recordFailureAndNextDelayMs("timeout", now)
            assertEquals(idx + 1, attempt)
            assertEquals(expected, delay)
            assertEquals(4_000L, state.nextConnectTimeoutMs(now + 1_000L, isInitialQrPair = false))
            // Initial QR pair still gets full 10s timeout
            assertEquals(10_000L, state.nextConnectTimeoutMs(now + 1_000L, isInitialQrPair = true))
            now += 14_000L
        }

        // Same behavior for network_not_ready outside the initial 20s window
        assertEquals(10_000L, BackoffSchedule.delayMsForFailure(6, "network_not_ready", 30_000L, sameWifiNetwork = true, continuousFailureMs = 120_000L))
        // Non timeout/unreachable (e.g. refused) does NOT use 4s timeout or 10s cap
        assertEquals(16_000L, BackoffSchedule.delayMsForFailure(5, "refused", 30_000L, sameWifiNetwork = true, continuousFailureMs = 60_000L))
        assertEquals(10_000L, BackoffSchedule.connectTimeoutMsForFailure("refused", sameWifiNetwork = true, continuousFailureMs = 60_000L))
    }

    @Test
    fun sameNetworkFastRetrySwitchesOverAfterFiveMinutesToNormalBackoff() {
        val state = com.ecosync.app.network.ReconnectRetryState()
        val netId = 1001L
        val t0 = 5_000_000L
        state.onNetworkAvailable(netId, t0)

        val failStart = t0 + 60_000L
        // Advance through 5 attempts inside the 5-minute window
        var now = failStart
        repeat(5) {
            state.recordFailureAndNextDelayMs("timeout", now)
            now += 14_000L
        }

        // At 4m 59.999s (299_999ms) since continuous failure began: still capped at 10s and 4s connect timeout
        val justBefore5Min = failStart + 299_999L
        val (attemptBefore, delayBefore) = state.recordFailureAndNextDelayMs("timeout", justBefore5Min)
        assertEquals(6, attemptBefore)
        assertEquals(10_000L, delayBefore)
        assertEquals(4_000L, state.nextConnectTimeoutMs(justBefore5Min, isInitialQrPair = false))

        // At exactly 5 minutes (300_000ms): switches back to existing schedule (30s) and 10s connect timeout
        val at5Min = failStart + 300_000L
        val (attemptAt5Min, delayAt5Min) = state.recordFailureAndNextDelayMs("timeout", at5Min)
        assertEquals(7, attemptAt5Min)
        assertEquals(30_000L, delayAt5Min)
        assertEquals(10_000L, state.nextConnectTimeoutMs(at5Min, isInitialQrPair = false))
    }

    @Test
    fun retryStateResetsOnSuccessAndOnNetworkChangeButNotSameNetwork() {
        val state = com.ecosync.app.network.ReconnectRetryState()
        val netA = 111L
        val netB = 222L
        val t0 = 10_000_000L
        assertTrue(state.onNetworkAvailable(netA, t0))

        // Climb attempts into 10s cap on netA
        var now = t0 + 30_000L
        repeat(5) {
            state.recordFailureAndNextDelayMs("timeout", now)
            now += 10_000L
        }
        assertEquals(5, state.backoffAttempt)
        assertEquals(4_000L, state.nextConnectTimeoutMs(now, isInitialQrPair = false))

        // Re-notifying the SAME network id must NOT reset backoff or failure start
        assertFalse(state.onNetworkAvailable(netA, now + 1_000L))
        assertEquals(5, state.backoffAttempt)
        assertTrue(state.continuousFailureStartMs > 0L)

        // Successful connect resets everything
        state.onConnectSuccess()
        assertEquals(0, state.backoffAttempt)
        assertEquals(0L, state.continuousFailureStartMs)
        assertEquals(null, state.lastFailureClass)
        assertEquals(10_000L, state.nextConnectTimeoutMs(now + 2_000L, isInitialQrPair = false))

        // Climb past 5 minutes on netA so delay reaches 30s
        val secondOutageStart = now + 10_000L
        repeat(5) { idx ->
            state.recordFailureAndNextDelayMs("timeout", secondOutageStart + idx * 1_000L)
        }
        val (_, delayAfter5m) = state.recordFailureAndNextDelayMs("timeout", secondOutageStart + 305_000L)
        assertEquals(30_000L, delayAfter5m)

        // Switching to a NEW network id resets everything (fresh attempt=1, 10s default initial connect timeout)
        assertTrue(state.onNetworkAvailable(netB, secondOutageStart + 306_000L))
        assertEquals(0, state.backoffAttempt)
        assertEquals(0L, state.continuousFailureStartMs)
        assertEquals(null, state.lastFailureClass)
        assertEquals(10_000L, state.nextConnectTimeoutMs(secondOutageStart + 306_000L, isInitialQrPair = false))
        val (freshAttempt, freshDelay) = state.recordFailureAndNextDelayMs("timeout", secondOutageStart + 307_000L)
        assertEquals(1, freshAttempt)
        assertEquals(1_000L, freshDelay)
    }

    @Test
    fun singleFlightGuardAllowsOnlyOneConnectWhenServiceStartAndWifiAvailableRaceBeforeActiveSocketAssigned() {
        val guard = ConnectSingleFlightGuard()
        val hasActiveSocket = AtomicBoolean(false)
        val socketOpenCount = AtomicInteger(0)
        val firstEnteredBeforeSocketAssigned = CountDownLatch(1)
        val allowSocketAssign = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            // Simulate onStartCommand claiming connect BEFORE activeSocket is assigned
            val startFuture = executor.submit {
                val gen = guard.tryBegin(
                    hasActiveSocket = hasActiveSocket.get(),
                    networkHandle = 100L,
                    preempt = false,
                )
                if (gen != null) {
                    firstEnteredBeforeSocketAssigned.countDown()
                    assertTrue(allowSocketAssign.await(2, TimeUnit.SECONDS))
                    socketOpenCount.incrementAndGet()
                    hasActiveSocket.set(true)
                }
            }

            assertTrue(firstEnteredBeforeSocketAssigned.await(2, TimeUnit.SECONDS))
            // activeSocket is STILL null here while openWebSocket is setting up TLS/OkHttpClient
            assertFalse(hasActiveSocket.get())

            // Simulate wifiCallback.onAvailable firing concurrently on ConnectivityThread / scheduler
            val wifiAvailableFuture = executor.submit {
                assertFalse(guard.shouldPreemptForNetwork(100L))
                val gen = guard.tryBegin(
                    hasActiveSocket = hasActiveSocket.get(),
                    networkHandle = 100L,
                    preempt = false,
                )
                if (gen != null) {
                    socketOpenCount.incrementAndGet()
                    hasActiveSocket.set(true)
                }
            }

            wifiAvailableFuture.get(2, TimeUnit.SECONDS)
            allowSocketAssign.countDown()
            startFuture.get(2, TimeUnit.SECONDS)
            assertEquals(1, socketOpenCount.get())

            // Also stress-test simultaneous CyclicBarrier starts (both firing together before activeSocket is set)
            repeat(25) {
                val cycleGuard = ConnectSingleFlightGuard()
                val cycleSocket = AtomicBoolean(false)
                val cycleOpens = AtomicInteger(0)
                val barrier = CyclicBarrier(2)

                val f1 = executor.submit {
                    barrier.await(2, TimeUnit.SECONDS)
                    if (cycleGuard.tryBegin(hasActiveSocket = cycleSocket.get(), networkHandle = 100L) != null) {
                        Thread.sleep(2)
                        cycleOpens.incrementAndGet()
                        cycleSocket.set(true)
                    }
                }
                val f2 = executor.submit {
                    barrier.await(2, TimeUnit.SECONDS)
                    if (cycleGuard.tryBegin(hasActiveSocket = cycleSocket.get(), networkHandle = 100L) != null) {
                        Thread.sleep(2)
                        cycleOpens.incrementAndGet()
                        cycleSocket.set(true)
                    }
                }
                f1.get(2, TimeUnit.SECONDS)
                f2.get(2, TimeUnit.SECONDS)
                assertEquals(1, cycleOpens.get())
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun singleFlightGuardReleasesOnDisconnectAndProtectsNewerGenerationFromStaleRelease() {
        val guard = ConnectSingleFlightGuard()
        val gen1 = guard.tryBegin(hasActiveSocket = false, networkHandle = 100L)
        assertEquals(1L, gen1)
        assertTrue(guard.isInFlight())

        // Same network cannot preempt while in-flight
        assertFalse(guard.shouldPreemptForNetwork(100L))
        assertEquals(null, guard.tryBegin(hasActiveSocket = false, networkHandle = 100L))

        // Different network handle CAN preempt
        assertTrue(guard.shouldPreemptForNetwork(200L))
        val gen2 = guard.tryBegin(hasActiveSocket = false, networkHandle = 200L, preempt = true)
        assertEquals(2L, gen2)

        // Release from superseded generation gen1 must NOT clear gen2's in-flight state
        guard.release(gen1!!)
        assertTrue(guard.isInFlight())

        // Releasing current generation gen2 opens the slot for next reconnect when activeSocket is null
        guard.release(gen2!!)
        assertFalse(guard.isInFlight())

        // Even after inFlight=false (e.g. pair_ok), non-null activeSocket still blocks duplicate connect
        assertEquals(null, guard.tryBegin(hasActiveSocket = true, networkHandle = 200L))

        // Once activeSocket clears on disconnect, next connect succeeds
        val gen3 = guard.tryBegin(hasActiveSocket = false, networkHandle = 200L)
        assertEquals(3L, gen3)
    }

    @Test
    fun diagnosticsPersistenceRecordsClearReasonsCapsAt500LinesAndRedactsSecrets() {
        val tempDir = java.nio.file.Files.createTempDirectory("ecosync_diag_").toFile()
        try {
            val diagFile = java.io.File(tempDir, "ecosync_diagnostics.log")
            val secretHex = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
            val buf = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)
            buf.attachFile(diagFile)

            // Record every clear reason + error code + Mac message text
            DiagnosticsLog.recordCredentialsClearedTo(buf, reason = "user_unpair", nowMs = 1_700_000_001_000L)
            DiagnosticsLog.recordCredentialsClearedTo(
                buf,
                reason = "mac_unpair",
                errorCode = "none",
                macMessage = "user_requested",
                nowMs = 1_700_000_002_000L,
            )
            DiagnosticsLog.recordCredentialsClearedTo(
                buf,
                reason = "error:UNAUTHORIZED",
                errorCode = "UNAUTHORIZED",
                macMessage = "Invalid deviceSecret",
                nowMs = 1_700_000_003_000L,
            )
            DiagnosticsLog.recordCredentialsClearedTo(
                buf,
                reason = "unexpected_custom_reason",
                errorCode = "ERR_X",
                macMessage = "deviceSecret=$secretHex pairToken=tok_12345 raw=$secretHex",
                nowMs = 1_700_000_004_000L,
            )

            // Verify reload after simulated process death / reinstall
            val reloadedBeforeCap = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)
            reloadedBeforeCap.attachFile(diagFile)
            val lines = reloadedBeforeCap.snapshot().map { it.message }
            assertEquals(4, lines.size)
            assertTrue(lines[0].contains("reason=user_unpair") && lines[0].contains("errorCode=none") && lines[0].contains("macMessage=none"))
            assertTrue(lines[1].contains("reason=mac_unpair") && lines[1].contains("errorCode=none") && lines[1].contains("macMessage=user_requested"))
            assertTrue(lines[2].contains("reason=error:UNAUTHORIZED") && lines[2].contains("errorCode=UNAUTHORIZED") && lines[2].contains("macMessage=Invalid deviceSecret"))
            assertTrue(lines[3].contains("reason=other") && lines[3].contains("errorCode=ERR_X"))

            val diskBeforeCap = diagFile.readText(Charsets.UTF_8)
            assertFalse(diskBeforeCap.contains(secretHex))
            assertFalse(diskBeforeCap.contains("tok_12345"))

            // Exceed 500 lines and confirm file remains capped at <= 500 lines with newest kept
            for (i in 1..600) {
                reloadedBeforeCap.add("Ping", "Pong seq=$i", nowMs = 1_700_000_010_000L + i)
            }
            val diskLines = diagFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            assertTrue("Expected persisted file <= 500 lines, got ${diskLines.size}", diskLines.size <= 500)
            assertTrue("Expected tail compaction near 450..500, got ${diskLines.size}", diskLines.size >= 450)
            assertTrue(diskLines.last().contains("Pong seq=600"))

            val reloadedAfterCap = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)
            reloadedAfterCap.attachFile(diagFile)
            assertEquals(diskLines.size, reloadedAfterCap.snapshot().size)
            assertEquals("Pong seq=600", reloadedAfterCap.snapshot().last().message)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun diagnosticsClearEmptiesOnScreenOnlyAndPreservesCredentialAuditLinesOnDisk() {
        val tempDir = java.nio.file.Files.createTempDirectory("ecosync_diag_clear_").toFile()
        try {
            val diagFile = java.io.File(tempDir, "ecosync_diagnostics.log")
            val buf = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)
            buf.attachFile(diagFile)

            buf.add("Net", "Wi-Fi available net=974068305933", nowMs = 1_700_000_000_100L)
            DiagnosticsLog.recordCredentialsClearedTo(
                buf,
                reason = "user_unpair",
                nowMs = 1_700_000_000_200L,
            )
            DiagnosticsLog.recordCredentialsClearedTo(
                buf,
                reason = "error:UNAUTHORIZED",
                errorCode = "UNAUTHORIZED",
                macMessage = "Invalid deviceSecret",
                nowMs = 1_700_000_000_300L,
            )

            // UI "Clear" button clears only the in-memory/on-screen list
            buf.clear()
            assertEquals(0, buf.snapshot().size)

            // File retains the credential-clear audit lines (reason, errorCode, timestamp)
            val afterClearLines = diagFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            assertEquals(3, afterClearLines.size)
            assertTrue(
                afterClearLines.any {
                    it.contains("reason=user_unpair") && it.contains("errorCode=none") && it.contains("at=")
                },
            )
            assertTrue(
                afterClearLines.any {
                    it.contains("reason=error:UNAUTHORIZED") &&
                        it.contains("errorCode=UNAUTHORIZED") &&
                        it.contains("macMessage=Invalid deviceSecret") &&
                        it.contains("at=")
                },
            )

            // Add 600 regular lines after Clear -> compaction preserves audit lines while capping <= 500
            for (i in 1..600) {
                buf.add("Ping", "Pong seq=$i", nowMs = 1_700_000_001_000L + i)
            }
            val postCompactionLines = diagFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            assertTrue("Expected <= 500 lines, got ${postCompactionLines.size}", postCompactionLines.size <= 500)
            assertTrue(postCompactionLines.any { it.contains("reason=user_unpair") && it.contains("at=") })
            assertTrue(
                postCompactionLines.any {
                    it.contains("reason=error:UNAUTHORIZED") &&
                        it.contains("errorCode=UNAUTHORIZED") &&
                        it.contains("at=")
                },
            )

            // Process restart / reinstall reloads preserved audit lines cleanly
            val restarted = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)
            restarted.attachFile(diagFile)
            val restartedMessages = restarted.snapshot().map { it.message }
            assertTrue(restartedMessages.any { it.contains("reason=user_unpair") })
            assertTrue(restartedMessages.any { it.contains("reason=error:UNAUTHORIZED") && it.contains("errorCode=UNAUTHORIZED") })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun heartbeatSummaryTrackerCompactionPriorityHotspotAndExitReasonHelpersWork() {
        val tracker = HeartbeatSummaryTracker(windowDurationMs = 60_000L)
        assertEquals(null, tracker.recordPong(seq = 1, latencyMs = 20L, nowMs = 1_000L))
        assertEquals(null, tracker.recordPong(seq = 2, latencyMs = 8L, nowMs = 16_000L))
        assertEquals(null, tracker.recordPong(seq = 3, latencyMs = 42L, nowMs = 31_000L))

        val rolled = tracker.recordPong(seq = 4, latencyMs = 12L, nowMs = 62_000L)
        assertTrue(rolled != null)
        assertEquals(3, rolled!!.count)
        assertEquals(1, rolled.firstSeq)
        assertEquals(3, rolled.lastSeq)
        assertEquals(8L, rolled.minLatencyMs)
        assertEquals(42L, rolled.maxLatencyMs)
        assertEquals("Heartbeat summary: pongs=3 seq=1..3 minLatency=8ms maxLatency=42ms", rolled.formatMessage())

        val flushed = tracker.flush()
        assertTrue(flushed != null)
        assertEquals(1, flushed!!.count)
        assertEquals(4, flushed.firstSeq)
        assertEquals(null, tracker.flush())

        // State-change events must survive compaction when > 500 Ping/Clip events occur
        val tempDir = java.nio.file.Files.createTempDirectory("ecosync_state_keep_").toFile()
        try {
            val diagFile = java.io.File(tempDir, "ecosync_diagnostics.log")
            val buf = DiagnosticsRingBuffer(maxEvents = 500, maxPersistedLines = 500, compactKeepLines = 450)
            buf.attachFile(diagFile)
            buf.add("Service", "Started (onCreate) batteryPct=90", nowMs = 1_700_000_000_000L)
            buf.add("Net", "Wi-Fi lost net=974068305933", nowMs = 1_700_000_001_000L)
            buf.add("Pair", "Reconnect pair_ok from Mac", nowMs = 1_700_000_002_000L)
            for (i in 1..600) {
                buf.add("Clip", "Sent clipboard #$i", nowMs = 1_700_000_010_000L + i)
            }
            val lines = diagFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            assertTrue(lines.size <= 500)
            assertTrue(lines.any { it.contains("[Service] Started (onCreate)") })
            assertTrue(lines.any { it.contains("[Net] Wi-Fi lost") })
            assertTrue(lines.any { it.contains("[Pair] Reconnect pair_ok") })
        } finally {
            tempDir.deleteRecursively()
        }

        // HotspotDetector & ProcessExitFormatter
        assertTrue(HotspotDetector.detectActiveHotspot(activeWifiInterfaceName = "ap_br_swlan0"))
        assertTrue(HotspotDetector.detectActiveHotspot(upInterfaceNames = listOf("rmnet0", "swlan0")))
        assertFalse(HotspotDetector.detectActiveHotspot(activeWifiInterfaceName = "wlan0", upInterfaceNames = listOf("wlan0", "rmnet_data0")))
        assertEquals("LOW_MEMORY", ProcessExitFormatter.reasonName(3))
        assertEquals("FREEZER", ProcessExitFormatter.reasonName(14))
        assertEquals("PACKAGE_UPDATED", ProcessExitFormatter.reasonName(16))
    }

    @Test
    fun notificationSanitizerScrubsOtpTitlesAndDropsRedactedTitleBeforeSending() {
        val placeholder = "Sensitive notification content hidden"
        assertFalse(
            NotificationSanitizer.shouldMirror(
                packageName = "com.google.android.apps.messaging",
                isOngoing = false,
                isGroupSummary = false,
                isCall = false,
                title = placeholder,
                text = "",
                isSecret = false,
                redactedPlaceholder = placeholder,
            ),
        )
        assertEquals(
            "Sensitive notification",
            NotificationSanitizer.scrubTitle("Your code is 482913", isCall = false),
        )
        assertEquals(
            "Sensitive notification",
            NotificationSanitizer.scrubTitle("482910 is your verification code", isCall = false),
        )
        assertEquals(
            "Sensitive notification",
            NotificationSanitizer.scrubTitle("G-482910 is your Google verification code", isCall = false),
        )
        assertEquals(
            "Sensitive notification",
            NotificationSanitizer.scrubTitle("Account balance debited Rs 500", isCall = false),
        )
        assertEquals(
            "Alex Morgan",
            NotificationSanitizer.scrubTitle("Alex\n   Morgan", isCall = false),
        )
        assertEquals("+1 415-555-0192", NotificationSanitizer.scrubTitle("+1 415-555-0192", isCall = false))
        assertEquals("JZ-JioBal-S", NotificationSanitizer.scrubTitle("JZ-JioBal-S", isCall = false))
        assertEquals("OTP Service", NotificationSanitizer.scrubTitle("OTP Service", isCall = true))
    }

    @Test
    fun samsungIncomingCallUsesAuthoritativeTelephonyRingingThenOffhookTimerAndNonEnglishFallback() {
        val notifWhenMs = 1_700_000_000_000L
        val offhookAtMs = 1_700_000_006_000L

        // 1. Samsung-like fixture: no answer intent, no callType, no chronometer, "Incoming call", telephony RINGING
        val samsungRinging = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = false,
                callType = -1,
                showsChronometer = false,
                notifWhenMs = notifWhenMs,
                text = "Incoming call",
                subText = "",
                nowMs = 1_700_000_004_000L,
                telephonyState = TelephonyCallState.RINGING,
                isSystemDialer = true,
            ),
        )
        assertEquals("ringing", samsungRinging.state)
        assertEquals(null, samsungRinging.connectedAtMs)
        assertEquals(null, samsungRinging.elapsedMs)

        // 2. Transitions RINGING -> OFFHOOK: active with timer starting at OFFHOOK (NOT notif.when)
        val samsungOffhook = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = false,
                callType = -1,
                showsChronometer = false,
                notifWhenMs = notifWhenMs,
                text = "Ongoing call",
                subText = "",
                nowMs = 1_700_000_009_000L,
                telephonyState = TelephonyCallState.OFFHOOK,
                telephonyOffhookAtMs = offhookAtMs,
                isSystemDialer = true,
                previousState = "ringing",
                previousNotifWhenMs = notifWhenMs,
            ),
        )
        assertEquals("active", samsungOffhook.state)
        assertEquals(offhookAtMs, samsungOffhook.connectedAtMs)
        assertEquals(3_000L, samsungOffhook.elapsedMs)

        // 3. Telephony IDLE -> ended
        val ended = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = false,
                callType = -1,
                showsChronometer = false,
                notifWhenMs = notifWhenMs,
                text = "",
                subText = "",
                nowMs = 1_700_000_012_000L,
                telephonyState = TelephonyCallState.IDLE,
                isSystemDialer = true,
            ),
        )
        assertEquals("ended", ended.state)
        assertEquals(null, ended.connectedAtMs)

        // 4. Non-English notification text ("Appel entrant" / Hindi) works via telephony, and falls back to "unknown" (never "active") when telephony missing
        val frenchRinging = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = false,
                callType = -1,
                showsChronometer = false,
                notifWhenMs = notifWhenMs,
                text = "Appel entrant",
                subText = "",
                nowMs = 1_700_000_003_000L,
                telephonyState = TelephonyCallState.RINGING,
            ),
        )
        assertEquals("ringing", frenchRinging.state)
        assertEquals(null, frenchRinging.connectedAtMs)

        val unknownFallback = CallMetadataExtractor.extract(
            CallTimingInput(
                hasAnswerIntent = false,
                hasDeclineIntent = false,
                hasHangUpIntent = false,
                callType = -1,
                showsChronometer = false,
                notifWhenMs = notifWhenMs,
                text = "कॉल आ रही है",
                subText = "",
                nowMs = 1_700_000_003_000L,
                telephonyState = null,
            ),
        )
        assertEquals("unknown", unknownFallback.state)
        assertEquals(null, unknownFallback.connectedAtMs)
        assertEquals(null, unknownFallback.elapsedMs)

        // 5. NotificationBridgeBus records OFFHOOK transition timestamp cleanly and clears on IDLE
        NotificationBridgeBus.updateTelephonyState(TelephonyCallState.RINGING, nowMs = 1_000L)
        assertEquals(null, NotificationBridgeBus.offhookTransitionAtMs)
        NotificationBridgeBus.updateTelephonyState(TelephonyCallState.OFFHOOK, nowMs = 5_000L)
        assertEquals(5_000L, NotificationBridgeBus.offhookTransitionAtMs)
        NotificationBridgeBus.updateTelephonyState(TelephonyCallState.OFFHOOK, nowMs = 7_500L)
        assertEquals(5_000L, NotificationBridgeBus.offhookTransitionAtMs)
        NotificationBridgeBus.updateTelephonyState(TelephonyCallState.IDLE, nowMs = 9_000L)
        assertEquals(null, NotificationBridgeBus.offhookTransitionAtMs)
        NotificationBridgeBus.updateTelephonyState(null)
    }

    @Test
    fun notificationAppFilterDefaultsSensitiveAppsToMutedAndNeverBlocksCalls() {
        val sampleApps = listOf(
            "com.whatsapp" to "WhatsApp",
            "com.samsung.android.messaging" to "Messages",
            "com.samsung.android.dialer" to "Phone",
            "com.google.android.gm" to "Gmail",
            "com.phonepe.app" to "PhonePe",
            "com.google.android.apps.authenticator2" to "Authenticator",
            "com.sbi.lotusintouch" to "YONO SBI",
        )
        val defaults = NotificationFilterPolicy.computeDefaultMutedSet(sampleApps)
        assertTrue(defaults.contains("com.google.android.gm"))
        assertTrue(defaults.contains("com.phonepe.app"))
        assertTrue(defaults.contains("com.google.android.apps.authenticator2"))
        assertTrue(defaults.contains("com.sbi.lotusintouch"))
        assertFalse(defaults.contains("com.whatsapp"))
        assertFalse(defaults.contains("com.samsung.android.messaging"))
        assertFalse(defaults.contains("com.samsung.android.dialer"))

        // Muted non-call notification is dropped BEFORE sending to Mac
        assertFalse(
            NotificationSanitizer.shouldMirror(
                packageName = "com.google.android.gm",
                isOngoing = false,
                isGroupSummary = false,
                isCall = false,
                title = "Statement ready",
                text = "Your monthly summary",
                isPackageBlocked = NotificationFilterPolicy.shouldBlockNotification("com.google.android.gm", isCall = false, mutedPackages = defaults),
            ),
        )

        // Incoming/active calls MUST never be blocked even if the package is muted
        assertTrue(
            NotificationSanitizer.shouldMirror(
                packageName = "com.whatsapp",
                isOngoing = true,
                isGroupSummary = false,
                isCall = true,
                title = "Alex Morgan",
                text = "Incoming voice call",
                isPackageBlocked = NotificationFilterPolicy.shouldBlockNotification("com.whatsapp", isCall = true, mutedPackages = setOf("com.whatsapp")),
            ),
        )
    }

    @Test
    fun androidFileTransferCallbacksReportProgressSentAndSaved() {
        val tempDir = java.nio.file.Files.createTempDirectory("ecosync_ft_anim_").toFile()
        try {
            val sourceFile = java.io.File(tempDir, "Screenshot_20261213_100258.jpg").apply {
                writeBytes(ByteArray(12_345) { (it % 251).toByte() })
            }
            val senderProgress = mutableListOf<com.ecosync.app.network.TransferProgress?>()
            val sentNames = mutableListOf<String>()
            val sender = AndroidFileTransferManager(
                tempDir = tempDir,
                freeSpaceProvider = { 100_000_000L },
                onProgress = { senderProgress.add(it) },
                onFileSent = { sentNames.add(it) },
            )
            val offer = sender.prepareOutboundFile(sourceFile, "image/jpeg")!!
            assertEquals("Screenshot_20261213_100258.jpg", offer.fileName)
            assertEquals(12_345L, offer.sizeBytes)

            val savedNames = mutableListOf<String>()
            val receiverProgress = mutableListOf<com.ecosync.app.network.TransferProgress?>()
            val receiver = AndroidFileTransferManager(
                tempDir = tempDir,
                freeSpaceProvider = { 100_000_000L },
                onProgress = { receiverProgress.add(it) },
                onFileSaved = { savedNames.add(it) },
            )
            assertTrue(receiver.handleOffer(offer).first)

            var completeHash = ""
            var completeOk = false
            sender.streamOutbound(
                transferId = offer.transferId,
                sendBinary = { frame -> receiver.handleBinaryChunk(frame) },
                sendComplete = { sha, ok ->
                    completeHash = sha
                    completeOk = ok
                },
            )
            assertTrue(completeOk)
            assertEquals(offer.sha256, completeHash)
            assertEquals(listOf("Screenshot_20261213_100258.jpg"), sentNames)
            assertTrue(senderProgress.any { it?.isOutbound == true && it.bytesTransferred == 12_345L })
            assertEquals(null, senderProgress.last())

            assertTrue(receiver.handleComplete(FileCompletePayload(offer.transferId, completeHash, true)))
            assertEquals(listOf("Screenshot_20261213_100258.jpg"), savedNames)
            assertTrue(receiverProgress.any { it?.isOutbound == false && it.bytesTransferred == 12_345L })
            assertEquals(null, receiverProgress.last())
        } finally {
            tempDir.deleteRecursively()
        }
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
