package dev.hydra.soulofmuse.crypto

import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Abstraction for the device's long-term EC P-256 signing identity.
 *
 * Production Android builds use [AndroidKeystoreIdentity] (hardware-backed,
 * non-exportable). JVM unit tests and agent reference code use
 * [SoftwareIdentityKey].
 */
interface IdentityKeyPair {
    fun publicKeyX509(): ByteArray
    fun sign(data: ByteArray): ByteArray
}

class SoftwareIdentityKey(
    private val keyPair: KeyPair = E2eeProtocol.generateEcP256KeyPair(),
) : IdentityKeyPair {
    override fun publicKeyX509(): ByteArray = keyPair.public.encoded

    override fun sign(data: ByteArray): ByteArray {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(data)
        return signer.sign()
    }
}

data class PhoneHello(
    val version: Int = E2eeProtocol.PROTOCOL_VERSION,
    val mailboxId: String,
    val pairingEpoch: Long,
    val phoneIdentityPub: ByteArray,
    val phoneEphemeralPub: ByteArray,
    val phoneNonce: ByteArray,
)

data class AgentHello(
    val version: Int = E2eeProtocol.PROTOCOL_VERSION,
    val mailboxId: String,
    val agentLabel: String,
    val agentIdentityPub: ByteArray,
    val agentEphemeralPub: ByteArray,
    val agentNonce: ByteArray,
    val agentSignature: ByteArray,
    val pairingMac: ByteArray,
)

data class PhoneConfirm(
    val phoneSignature: ByteArray,
    val phoneMac: ByteArray,
)

data class HandshakeResult(
    val channel: EncryptedChannel,
    val sasCode: String,
    val agentLabel: String,
    val agentIdentityPub: ByteArray,
)

/**
 * End-to-end encrypted framing channel using AES-256-GCM with:
 * - Separate directional 32-byte keys (`phone->agent` and `agent->phone`).
 * - Deterministic 96-bit nonce `[dirByte(1) | 0x00,0x00,0x00 | seq(8)]`.
 * - AAD binding `version | frameType | dirByte | seq | mailboxId`.
 * - Strict monotonic sequence counter: duplicate or regressed frames are
 *   rejected immediately (replay protection) and tear down the channel.
 * - Explicit `zeroize()` overwriting key bytes on kill switch / disconnect.
 */
class EncryptedChannel(
    private val sendKey: ByteArray,
    private val recvKey: ByteArray,
    private val sendDirection: Byte,
    private val recvDirection: Byte,
    val mailboxId: String,
) {
    private var nextSendSeq: Long = 1L
    private var lastRecvSeq: Long = 0L

    @Volatile
    private var closed: Boolean = false

    fun isClosed(): Boolean = closed

    @Synchronized
    fun encryptFrame(
        plaintext: ByteArray,
        frameType: Byte = FRAME_TYPE_DATA,
    ): ByteArray {
        check(!closed) { "EncryptedChannel is closed or zeroized." }
        val seq = nextSendSeq++
        val nonce = buildNonce(sendDirection, seq)
        val aad = buildAad(frameType, sendDirection, seq, mailboxId)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sendKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)

        // Binary envelope: [version(1) | frameType(1) | direction(1) | seq(8) | ciphertext+tag]
        val buf = ByteBuffer.allocate(HEADER_BYTES + ct.size)
        buf.put(E2eeProtocol.PROTOCOL_VERSION.toByte())
        buf.put(frameType)
        buf.put(sendDirection)
        buf.putLong(seq)
        buf.put(ct)
        return buf.array()
    }

    @Synchronized
    fun decryptFrame(wireFrame: ByteArray): Pair<Byte, ByteArray> {
        check(!closed) { "EncryptedChannel is closed or zeroized." }
        if (wireFrame.size < HEADER_BYTES + GCM_TAG_BYTES) {
            zeroize()
            throw SecurityException("Truncated encrypted frame.")
        }
        val buf = ByteBuffer.wrap(wireFrame)
        val version = buf.get().toInt() and 0xFF
        val frameType = buf.get()
        val direction = buf.get()
        val seq = buf.getLong()
        if (version != E2eeProtocol.PROTOCOL_VERSION) {
            zeroize()
            throw SecurityException("Unsupported protocol version: $version")
        }
        if (direction != recvDirection) {
            zeroize()
            throw SecurityException("Direction mismatch (possible reflection attack).")
        }
        if (seq <= lastRecvSeq) {
            zeroize()
            throw SecurityException("Replayed or out-of-order frame (seq=$seq, last=$lastRecvSeq).")
        }

        val ct = ByteArray(buf.remaining())
        buf.get(ct)
        val nonce = buildNonce(direction, seq)
        val aad = buildAad(frameType, direction, seq, mailboxId)

        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(recvKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(ct)
        } catch (ex: Exception) {
            zeroize()
            throw SecurityException("Ciphertext authentication failed (tampered or wrong key).", ex)
        }

        lastRecvSeq = seq
        return frameType to plaintext
    }

    @Synchronized
    fun zeroize() {
        closed = true
        sendKey.fill(0)
        recvKey.fill(0)
    }

    private fun buildNonce(direction: Byte, seq: Long): ByteArray {
        val buf = ByteBuffer.allocate(12)
        buf.put(direction)
        buf.put(0)
        buf.put(0)
        buf.put(0)
        buf.putLong(seq)
        return buf.array()
    }

    private fun buildAad(frameType: Byte, direction: Byte, seq: Long, mailboxId: String): ByteArray {
        val mailboxBytes = mailboxId.toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(1 + 1 + 1 + 8 + mailboxBytes.size)
        buf.put(E2eeProtocol.PROTOCOL_VERSION.toByte())
        buf.put(frameType)
        buf.put(direction)
        buf.putLong(seq)
        buf.put(mailboxBytes)
        return buf.array()
    }

    companion object {
        const val DIR_PHONE_TO_AGENT: Byte = 0x01
        const val DIR_AGENT_TO_PHONE: Byte = 0x02
        const val FRAME_TYPE_DATA: Byte = 0x10
        const val FRAME_TYPE_REVOKED: Byte = 0x7F
        private const val HEADER_BYTES = 1 + 1 + 1 + 8
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
    }
}

/**
 * Transcript-bound mutual handshake & key derivation for Soul of Muse v1.
 *
 * - Initial pairing authenticates with a 128-bit single-use [PairingToken]
 *   (10-min TTL) + ECDSA identity signatures + on-phone 6-digit SAS approval.
 * - Reconnect authenticates strictly against the pinned `agentIdentityPub`.
 * - Blind relay sees only public handshake metadata and AES-256-GCM ciphertext.
 */
object E2eeProtocol {
    const val PROTOCOL_VERSION = 1

    fun generateEcP256KeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        return gen.generateKeyPair()
    }

    fun decodeEcPublicKey(x509Bytes: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(x509Bytes))

    fun verifySignature(publicKeyBytes: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        try {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(decodeEcPublicKey(publicKeyBytes))
            verifier.update(data)
            verifier.verify(signature)
        } catch (_: Exception) {
            false
        }

    fun ecdhSharedSecret(localPrivate: KeyPair, remotePublicBytes: ByteArray): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(localPrivate.private)
        ka.doPhase(decodeEcPublicKey(remotePublicBytes), true)
        return ka.generateSecret()
    }

    fun transcriptHash(
        mailboxId: String,
        pairingEpoch: Long,
        phoneIdentityPub: ByteArray,
        phoneEphemeralPub: ByteArray,
        phoneNonce: ByteArray,
        agentIdentityPub: ByteArray,
        agentEphemeralPub: ByteArray,
        agentNonce: ByteArray,
        agentLabel: String,
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(bytes: ByteArray) {
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        digest.update(PROTOCOL_VERSION.toByte())
        feed(mailboxId.toByteArray(Charsets.UTF_8))
        digest.update(ByteBuffer.allocate(8).putLong(pairingEpoch).array())
        feed(phoneIdentityPub)
        feed(phoneEphemeralPub)
        feed(phoneNonce)
        feed(agentIdentityPub)
        feed(agentEphemeralPub)
        feed(agentNonce)
        feed(agentLabel.toByteArray(Charsets.UTF_8))
        return digest.digest()
    }

    fun computeSasCode(sharedSecret: ByteArray, transcriptHash: ByteArray): String {
        val bytes = HkdfSha256.derive(
            salt = transcriptHash,
            ikm = sharedSecret,
            info = "soul-of-muse-sas-v1".toByteArray(Charsets.UTF_8),
            length = 4,
        )
        val raw = ByteBuffer.wrap(bytes).int and 0x7FFFFFFF
        return (raw % 1_000_000).toString().padStart(6, '0')
    }

    /**
     * Phone side handshake helper.
     */
    class PhoneHandshakeSession(
        val mailboxId: String,
        val pairingEpoch: Long,
        private val phoneIdentity: IdentityKeyPair,
        private val pairingToken: PairingToken?,
        private val pinnedAgentIdentityPub: ByteArray?,
    ) {
        private val ephemeral = generateEcP256KeyPair()
        private val phoneNonce = ByteArray(16).also { SecureRandom().nextBytes(it) }

        fun createPhoneHello(): PhoneHello = PhoneHello(
            mailboxId = mailboxId,
            pairingEpoch = pairingEpoch,
            phoneIdentityPub = phoneIdentity.publicKeyX509(),
            phoneEphemeralPub = ephemeral.public.encoded,
            phoneNonce = phoneNonce.copyOf(),
        )

        fun processAgentHello(
            agentHello: AgentHello,
            nowMs: Long = System.currentTimeMillis(),
        ): Pair<PhoneConfirm, HandshakeResult> {
            if (agentHello.version != PROTOCOL_VERSION) {
                throw SecurityException("Unsupported protocol version: ${agentHello.version}")
            }
            if (agentHello.mailboxId != mailboxId) {
                throw SecurityException("Mailbox mismatch in AGENT_HELLO.")
            }

            // Reconnect mode requires pinned agent key match.
            if (pinnedAgentIdentityPub != null && !MessageDigest.isEqual(pinnedAgentIdentityPub, agentHello.agentIdentityPub)) {
                throw SecurityException("Agent identity key mismatch (revoked or wrong agent).")
            }

            // Pairing mode requires valid, unexpired, single-use pairing token.
            val macKey: ByteArray
            if (pinnedAgentIdentityPub == null) {
                val token = pairingToken ?: throw SecurityException("Missing pairing token.")
                if (token.consumed) {
                    throw SecurityException("Pairing token already used.")
                }
                if (token.isExpired(nowMs)) {
                    throw SecurityException("Pairing token expired.")
                }
                macKey = token.secretBytes.copyOf()
            } else {
                macKey = pinnedAgentIdentityPub.copyOf()
            }

            val txHash = transcriptHash(
                mailboxId = mailboxId,
                pairingEpoch = pairingEpoch,
                phoneIdentityPub = phoneIdentity.publicKeyX509(),
                phoneEphemeralPub = ephemeral.public.encoded,
                phoneNonce = phoneNonce,
                agentIdentityPub = agentHello.agentIdentityPub,
                agentEphemeralPub = agentHello.agentEphemeralPub,
                agentNonce = agentHello.agentNonce,
                agentLabel = agentHello.agentLabel,
            )

            if (!verifySignature(agentHello.agentIdentityPub, txHash, agentHello.agentSignature)) {
                macKey.fill(0)
                throw SecurityException("Invalid agent ECDSA signature.")
            }

            val expectedMac = HkdfSha256.hmac(macKey, txHash)
            macKey.fill(0)
            if (!MessageDigest.isEqual(expectedMac, agentHello.pairingMac)) {
                throw SecurityException("Invalid pairing token / MAC.")
            }

            // Consume single-use token right after cryptographic verification succeeds.
            pairingToken?.markConsumed()

            val shared = ecdhSharedSecret(ephemeral, agentHello.agentEphemeralPub)
            val phoneToAgent = HkdfSha256.derive(
                salt = txHash,
                ikm = shared,
                info = "phone-to-agent-v1".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val agentToPhone = HkdfSha256.derive(
                salt = txHash,
                ikm = shared,
                info = "agent-to-phone-v1".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val sas = computeSasCode(shared, txHash)
            val confirmKey = HkdfSha256.derive(
                salt = txHash,
                ikm = shared,
                info = "phone-confirm-v1".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            shared.fill(0)

            val phoneSig = phoneIdentity.sign(txHash)
            val phoneMac = HkdfSha256.hmac(confirmKey, txHash)
            confirmKey.fill(0)

            val channel = EncryptedChannel(
                sendKey = phoneToAgent,
                recvKey = agentToPhone,
                sendDirection = EncryptedChannel.DIR_PHONE_TO_AGENT,
                recvDirection = EncryptedChannel.DIR_AGENT_TO_PHONE,
                mailboxId = mailboxId,
            )
            return PhoneConfirm(phoneSig, phoneMac) to HandshakeResult(
                channel = channel,
                sasCode = sas,
                agentLabel = agentHello.agentLabel,
                agentIdentityPub = agentHello.agentIdentityPub.copyOf(),
            )
        }
    }

    /**
     * Agent-side handshake helper (used in tests and as reference spec for cloud agents).
     */
    class AgentHandshakeSession(
        private val agentLabel: String,
        private val agentIdentity: IdentityKeyPair,
        private val pairingSecret: ByteArray?,
        private val expectedPhoneIdentityPub: ByteArray? = null,
    ) {
        private val ephemeral = generateEcP256KeyPair()
        private val agentNonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        private var lastTxHash: ByteArray? = null
        private var lastPhonePub: ByteArray? = null
        private var pendingShared: ByteArray? = null
        private var pendingMailbox: String = ""

        fun processPhoneHello(phoneHello: PhoneHello): AgentHello {
            if (phoneHello.version != PROTOCOL_VERSION) {
                throw SecurityException("Unsupported protocol version.")
            }
            if (expectedPhoneIdentityPub != null &&
                !MessageDigest.isEqual(expectedPhoneIdentityPub, phoneHello.phoneIdentityPub)
            ) {
                throw SecurityException("Unexpected phone identity key.")
            }
            val macKey = pairingSecret ?: agentIdentity.publicKeyX509()
            val txHash = transcriptHash(
                mailboxId = phoneHello.mailboxId,
                pairingEpoch = phoneHello.pairingEpoch,
                phoneIdentityPub = phoneHello.phoneIdentityPub,
                phoneEphemeralPub = phoneHello.phoneEphemeralPub,
                phoneNonce = phoneHello.phoneNonce,
                agentIdentityPub = agentIdentity.publicKeyX509(),
                agentEphemeralPub = ephemeral.public.encoded,
                agentNonce = agentNonce,
                agentLabel = agentLabel,
            )
            lastTxHash = txHash
            lastPhonePub = phoneHello.phoneIdentityPub.copyOf()
            pendingMailbox = phoneHello.mailboxId
            pendingShared = ecdhSharedSecret(ephemeral, phoneHello.phoneEphemeralPub)

            val sig = agentIdentity.sign(txHash)
            val mac = HkdfSha256.hmac(macKey, txHash)
            return AgentHello(
                mailboxId = phoneHello.mailboxId,
                agentLabel = agentLabel,
                agentIdentityPub = agentIdentity.publicKeyX509(),
                agentEphemeralPub = ephemeral.public.encoded,
                agentNonce = agentNonce.copyOf(),
                agentSignature = sig,
                pairingMac = mac,
            )
        }

        fun processPhoneConfirm(confirm: PhoneConfirm): HandshakeResult {
            val txHash = lastTxHash ?: error("Call processPhoneHello first")
            val phonePub = lastPhonePub ?: error("Missing phone public key")
            val shared = pendingShared ?: error("Missing ECDH secret")

            if (!verifySignature(phonePub, txHash, confirm.phoneSignature)) {
                shared.fill(0)
                throw SecurityException("Invalid phone signature.")
            }
            val confirmKey = HkdfSha256.derive(
                salt = txHash,
                ikm = shared,
                info = "phone-confirm-v1".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val expectedMac = HkdfSha256.hmac(confirmKey, txHash)
            confirmKey.fill(0)
            if (!MessageDigest.isEqual(expectedMac, confirm.phoneMac)) {
                shared.fill(0)
                throw SecurityException("Invalid phone confirm MAC.")
            }

            val phoneToAgent = HkdfSha256.derive(
                salt = txHash,
                ikm = shared,
                info = "phone-to-agent-v1".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val agentToPhone = HkdfSha256.derive(
                salt = txHash,
                ikm = shared,
                info = "agent-to-phone-v1".toByteArray(Charsets.UTF_8),
                length = 32,
            )
            val sas = computeSasCode(shared, txHash)
            shared.fill(0)

            val channel = EncryptedChannel(
                sendKey = agentToPhone,
                recvKey = phoneToAgent,
                sendDirection = EncryptedChannel.DIR_AGENT_TO_PHONE,
                recvDirection = EncryptedChannel.DIR_PHONE_TO_AGENT,
                mailboxId = pendingMailbox,
            )
            return HandshakeResult(
                channel = channel,
                sasCode = sas,
                agentLabel = agentLabel,
                agentIdentityPub = agentIdentity.publicKeyX509(),
            )
        }
    }

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun unb64(str: String): ByteArray = Base64.getDecoder().decode(str)
}
