package dev.hydra.soulofmuse

import dev.hydra.soulofmuse.crypto.E2eeProtocol
import dev.hydra.soulofmuse.crypto.PairingToken
import dev.hydra.soulofmuse.crypto.SoftwareIdentityKey
import dev.hydra.soulofmuse.network.BackoffCalculator
import dev.hydra.soulofmuse.network.ConnectionState
import dev.hydra.soulofmuse.network.RelayConfig
import dev.hydra.soulofmuse.network.RelaySessionManager
import dev.hydra.soulofmuse.network.RelayTransport
import dev.hydra.soulofmuse.network.WireCodec
import dev.hydra.soulofmuse.safety.ActionPolicyEngine
import dev.hydra.soulofmuse.safety.BlockedAppsPolicy
import dev.hydra.soulofmuse.safety.PolicyDecision
import dev.hydra.soulofmuse.safety.PolicyRequest
import dev.hydra.soulofmuse.safety.SafetyRuntime
import dev.hydra.soulofmuse.safety.SessionMode
import dev.hydra.soulofmuse.safety.ToolKind
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class E2eeProtocolTest {

    /**
     * In-memory fake blind relay capturing every byte forwarded so tests can
     * assert plaintext screen text NEVER crosses the relay in readable form.
     */
    private class CapturingFakeRelay {
        val phoneCapturedBytes = mutableListOf<ByteArray>()
        val agentCapturedBytes = mutableListOf<ByteArray>()
        var phoneListener: RelayTransport.Listener? = null
        var agentClosed = false
        var phoneClosed = false
        var onPhoneSendsText: ((String) -> Unit)? = null
        var onPhoneSendsBinary: ((ByteArray) -> Unit)? = null

        val transport = object : RelayTransport {
            override fun connect(url: String, listener: RelayTransport.Listener) {
                phoneListener = listener
                listener.onOpen()
            }

            override fun sendText(text: String): Boolean {
                onPhoneSendsText?.invoke(text)
                return true
            }

            override fun sendBinary(bytes: ByteArray): Boolean {
                phoneCapturedBytes.add(bytes.copyOf())
                onPhoneSendsBinary?.invoke(bytes)
                return true
            }

            override fun close(code: Int, reason: String) {
                phoneClosed = true
            }
        }
    }

    @Test
    fun pairingSucceedsMatchesSasAndRelaySeesOnlyCiphertext() {
        val secretScreenText = "SECRET_WHATSAPP_SCREEN_MESSAGE_99482"
        val token = PairingToken.generate(nowMs = 1_000L)
        val secretCopy = token.secretBytes.copyOf()
        val phoneId = SoftwareIdentityKey()
        val agentId = SoftwareIdentityKey()

        val phoneHs = E2eeProtocol.PhoneHandshakeSession(
            mailboxId = token.mailboxId,
            pairingEpoch = 1L,
            phoneIdentity = phoneId,
            pairingToken = token,
            pinnedAgentIdentityPub = null,
        )
        val agentHs = E2eeProtocol.AgentHandshakeSession(
            agentLabel = "Muse Cloud",
            agentIdentity = agentId,
            pairingSecret = secretCopy,
        )

        val phoneHello = WireCodec.decodePhoneHello(WireCodec.encodePhoneHello(phoneHs.createPhoneHello()))
        val agentHello = WireCodec.decodeAgentHello(WireCodec.encodeAgentHello(agentHs.processPhoneHello(phoneHello)))
        val (confirm, phoneRes) = phoneHs.processAgentHello(agentHello, nowMs = 2_000L)
        val decodedConfirm = WireCodec.decodePhoneConfirm(WireCodec.encodePhoneConfirm(confirm))
        val agentRes = agentHs.processPhoneConfirm(decodedConfirm)

        assertEquals(phoneRes.sasCode, agentRes.sasCode)
        assertEquals(6, phoneRes.sasCode.length)
        assertTrue(token.consumed)

        val wireBytes = phoneRes.channel.encryptFrame(secretScreenText.toByteArray(Charsets.UTF_8))
        val rawLatin = String(wireBytes, Charsets.ISO_8859_1)
        val b64Wire = Base64.getEncoder().encodeToString(wireBytes)
        assertFalse(rawLatin.contains(secretScreenText))
        assertFalse(b64Wire.contains(secretScreenText))

        val (_, decrypted) = agentRes.channel.decryptFrame(wireBytes)
        assertEquals(secretScreenText, String(decrypted, Charsets.UTF_8))
    }

    @Test
    fun wrongExpiredAndReusedPairingTokensAreRefused() {
        val phoneId = SoftwareIdentityKey()
        val agentId = SoftwareIdentityKey()

        // 1. Wrong pairing token
        val goodToken = PairingToken.generate(nowMs = 1_000L)
        val wrongSecret = ByteArray(16) { 0x5A }
        val hsWrong = E2eeProtocol.PhoneHandshakeSession(
            mailboxId = goodToken.mailboxId,
            pairingEpoch = 1L,
            phoneIdentity = phoneId,
            pairingToken = goodToken,
            pinnedAgentIdentityPub = null,
        )
        val agentWrong = E2eeProtocol.AgentHandshakeSession("Evil", agentId, wrongSecret)
        val agentHelloWrong = agentWrong.processPhoneHello(hsWrong.createPhoneHello())
        var wrongThrown = false
        try {
            hsWrong.processAgentHello(agentHelloWrong, nowMs = 2_000L)
        } catch (_: SecurityException) {
            wrongThrown = true
        }
        assertTrue("Wrong pairing token must be refused", wrongThrown)

        // 2. Expired pairing token
        val expiredToken = PairingToken.generate(nowMs = 1_000L, ttlMs = 5_000L)
        val expiredCopy = expiredToken.secretBytes.copyOf()
        val hsExpired = E2eeProtocol.PhoneHandshakeSession(
            mailboxId = expiredToken.mailboxId,
            pairingEpoch = 1L,
            phoneIdentity = phoneId,
            pairingToken = expiredToken,
            pinnedAgentIdentityPub = null,
        )
        val agentExpired = E2eeProtocol.AgentHandshakeSession("Muse", agentId, expiredCopy)
        val agentHelloExpired = agentExpired.processPhoneHello(hsExpired.createPhoneHello())
        var expiredThrown = false
        try {
            hsExpired.processAgentHello(agentHelloExpired, nowMs = 10_000L)
        } catch (_: SecurityException) {
            expiredThrown = true
        }
        assertTrue("Expired pairing token must be refused", expiredThrown)

        // 3. Reused pairing token
        val singleUse = PairingToken.generate(nowMs = 1_000L)
        val singleCopy = singleUse.secretBytes.copyOf()
        val hs1 = E2eeProtocol.PhoneHandshakeSession(singleUse.mailboxId, 1L, phoneId, singleUse, null)
        val ag1 = E2eeProtocol.AgentHandshakeSession("Muse", agentId, singleCopy)
        hs1.processAgentHello(ag1.processPhoneHello(hs1.createPhoneHello()), nowMs = 2_000L)
        assertTrue(singleUse.consumed)

        val hs2 = E2eeProtocol.PhoneHandshakeSession(singleUse.mailboxId, 2L, phoneId, singleUse, null)
        val ag2 = E2eeProtocol.AgentHandshakeSession("Muse", agentId, singleCopy)
        var reusedThrown = false
        try {
            hs2.processAgentHello(ag2.processPhoneHello(hs2.createPhoneHello()), nowMs = 2_500L)
        } catch (_: SecurityException) {
            reusedThrown = true
        }
        assertTrue("Reused pairing token must be refused", reusedThrown)
    }

    @Test
    fun replayedAndTamperedFramesAreRejectedAndCloseChannel() {
        val token = PairingToken.generate()
        val secretCopy = token.secretBytes.copyOf()
        val phoneHs = E2eeProtocol.PhoneHandshakeSession(token.mailboxId, 1L, SoftwareIdentityKey(), token, null)
        val agentHs = E2eeProtocol.AgentHandshakeSession("Muse", SoftwareIdentityKey(), secretCopy)
        val (confirm, phoneRes) = phoneHs.processAgentHello(agentHs.processPhoneHello(phoneHs.createPhoneHello()))
        val agentRes = agentHs.processPhoneConfirm(confirm)

        val frame1 = agentRes.channel.encryptFrame("tap 1".toByteArray(Charsets.UTF_8))
        val frame2 = agentRes.channel.encryptFrame("tap 2".toByteArray(Charsets.UTF_8))

        assertEquals("tap 1", String(phoneRes.channel.decryptFrame(frame1).second, Charsets.UTF_8))
        assertEquals("tap 2", String(phoneRes.channel.decryptFrame(frame2).second, Charsets.UTF_8))

        // Replay frame1 must fail and zeroize channel.
        var replayThrown = false
        try {
            phoneRes.channel.decryptFrame(frame1)
        } catch (_: SecurityException) {
            replayThrown = true
        }
        assertTrue(replayThrown)
        assertTrue(phoneRes.channel.isClosed())

        // Fresh channel rejects tampered ciphertext.
        val token2 = PairingToken.generate()
        val s2 = token2.secretBytes.copyOf()
        val p2 = E2eeProtocol.PhoneHandshakeSession(token2.mailboxId, 1L, SoftwareIdentityKey(), token2, null)
        val a2 = E2eeProtocol.AgentHandshakeSession("Muse", SoftwareIdentityKey(), s2)
        val (c2, pr2) = p2.processAgentHello(a2.processPhoneHello(p2.createPhoneHello()))
        val ar2 = a2.processPhoneConfirm(c2)
        val tampered = ar2.channel.encryptFrame("hello".toByteArray(Charsets.UTF_8)).copyOf()
        tampered[tampered.size - 1] = (tampered.last().toInt() xor 0xFF).toByte()
        var tamperThrown = false
        try {
            pr2.channel.decryptFrame(tampered)
        } catch (_: SecurityException) {
            tamperThrown = true
        }
        assertTrue(tamperThrown)
        assertTrue(pr2.channel.isClosed())
    }

    @Test
    fun unconfiguredRelayAndCleartextUrlFailClosedAsUnreachable() {
        assertFalse(RelayConfig.isValidRelayUrl(""))
        assertFalse(RelayConfig.isValidRelayUrl("ws://evil.example.com/relay"))
        assertFalse(RelayConfig.isValidRelayUrl("http://127.0.0.1:8787"))
        assertTrue(RelayConfig.isValidRelayUrl("wss://relay.example.org"))

        val mgr = RelaySessionManager(
            identityProvider = { SoftwareIdentityKey() },
            relayUrlProvider = { "" }, // Unconfigured default
        )
        mgr.startNewPairing()
        assertEquals(ConnectionState.AGENT_UNREACHABLE, mgr.connectionState.value)
        assertFalse(mgr.isChannelOpen())
    }

    @Test
    fun killSwitchClosesRelayAndZeroizesKeysAndRepairRevokesOldAgent() {
        val relay = CapturingFakeRelay()
        val agentId = SoftwareIdentityKey()
        val oldAgentId = SoftwareIdentityKey()
        val phoneId = SoftwareIdentityKey()
        var agentHs: E2eeProtocol.AgentHandshakeSession? = null
        var agentResChannel: dev.hydra.soulofmuse.crypto.EncryptedChannel? = null

        val mgr = RelaySessionManager(
            identityProvider = { phoneId },
            transportFactory = { relay.transport },
            relayUrlProvider = { "wss://relay.test.invalid" },
        )

        val token = mgr.startNewPairing()
        val tokenCopy = token.secretBytes.copyOf()
        relay.onPhoneSendsText = { text ->
            when {
                text.contains("PHONE_HELLO") -> {
                    val hs = E2eeProtocol.AgentHandshakeSession("Muse Test", agentId, tokenCopy)
                    agentHs = hs
                    val agentHello = hs.processPhoneHello(WireCodec.decodePhoneHello(text))
                    relay.phoneListener?.onText(WireCodec.encodeAgentHello(agentHello))
                }
                text.contains("PHONE_CONFIRM") -> {
                    agentResChannel = agentHs!!.processPhoneConfirm(WireCodec.decodePhoneConfirm(text)).channel
                }
            }
        }
        // Re-drive open since callback was attached after initial startNewPairing().
        relay.phoneListener?.onOpen()
        assertEquals(ConnectionState.AWAITING_OWNER_APPROVAL, mgr.connectionState.value)
        assertEquals(6, mgr.pendingAgentApproval.value?.sasCode?.length)

        // Owner approves -> defaults to VIEW_ONLY!
        mgr.approvePendingAgent(SessionMode.VIEW_ONLY)
        assertEquals(ConnectionState.CONNECTED, mgr.connectionState.value)
        assertEquals(SessionMode.VIEW_ONLY, SafetyRuntime.session.value.mode)
        assertTrue(mgr.isChannelOpen())

        // Relay capture proof during live send.
        val secretPayload = "BANK_BALANCE_NEVER_VISIBLE_TO_RELAY_777"
        assertTrue(mgr.sendEncryptedText(secretPayload))
        val rawForwarded = String(relay.phoneCapturedBytes.last(), Charsets.ISO_8859_1)
        assertFalse(rawForwarded.contains(secretPayload))
        val (_, plain) = agentResChannel!!.decryptFrame(relay.phoneCapturedBytes.last())
        assertEquals(secretPayload, String(plain, Charsets.UTF_8))

        // View-only mode refuses actions while connected.
        val tapCheck = ActionPolicyEngine().evaluate(
            SafetyRuntime.session.value,
            BlockedAppsPolicy(),
            PolicyRequest(ToolKind.TAP, activePackage = "com.example.notes"),
        )
        assertTrue(tapCheck is PolicyDecision.Deny && tapCheck.code == "VIEW_ONLY_MODE")

        // Kill switch closes socket & clears keys.
        SafetyRuntime.triggerKill("test")
        assertTrue(relay.phoneClosed)
        assertFalse(mgr.isChannelOpen())
        assertEquals(ConnectionState.OFF, mgr.connectionState.value)
        assertEquals(SessionMode.OFF, SafetyRuntime.session.value.mode)

        // Old agent key rejected on reconnect attempt after re-pair.
        val newToken = mgr.startNewPairing()
        val oldAgentHs = E2eeProtocol.AgentHandshakeSession("Old Agent", oldAgentId, newToken.secretBytes.copyOf())
        val wrongEpochPhone = E2eeProtocol.PhoneHandshakeSession(
            mailboxId = newToken.mailboxId,
            pairingEpoch = SafetyRuntime.session.value.pairingEpoch,
            phoneIdentity = phoneId,
            pairingToken = null,
            pinnedAgentIdentityPub = agentId.publicKeyX509(),
        )
        var revokedRejected = false
        try {
            wrongEpochPhone.processAgentHello(oldAgentHs.processPhoneHello(wrongEpochPhone.createPhoneHello()))
        } catch (_: SecurityException) {
            revokedRejected = true
        }
        assertTrue("Revoked/old agent identity must be rejected", revokedRejected)
        assertNotEquals(token.mailboxId, newToken.mailboxId)
        assertNull(mgr.pendingAgentApproval.value)
    }

    @Test
    fun backoffIncreasesExponentiallyAndResetsCleanly() {
        val backoff = BackoffCalculator(baseMs = 2_000L, maxMs = 60_000L)
        assertEquals(2_000L, backoff.nextDelayMs(0.0))
        assertEquals(4_000L, backoff.nextDelayMs(0.0))
        assertEquals(8_000L, backoff.nextDelayMs(0.0))
        assertEquals(16_000L, backoff.nextDelayMs(0.0))
        assertEquals(32_000L, backoff.nextDelayMs(0.0))
        assertEquals(60_000L, backoff.nextDelayMs(0.0))
        backoff.reset()
        assertEquals(2_000L, backoff.nextDelayMs(0.0))
    }
}
