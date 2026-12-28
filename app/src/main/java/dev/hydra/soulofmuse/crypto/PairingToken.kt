package dev.hydra.soulofmuse.crypto

import java.security.SecureRandom
import java.util.Base64

/**
 * One-time, short-lived pairing token (Hard Rule 4).
 *
 * - 128 bits of SecureRandom entropy prevents offline brute force by a
 *   malicious relay observing handshake transcripts.
 * - Default TTL: 10 minutes.
 * - Single-use: marked consumed immediately after a valid pairing handshake.
 * - Rendered both as a QR code URI and as a copyable grouped Base32 code.
 */
class PairingToken(
    val mailboxId: String,
    val secretBytes: ByteArray,
    val createdAtEpochMs: Long,
    val ttlMs: Long = DEFAULT_TTL_MS,
) {
    @Volatile
    var consumed: Boolean = false
        private set

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAtEpochMs > ttlMs

    fun isUsable(nowMs: Long = System.currentTimeMillis()): Boolean =
        !consumed && !isExpired(nowMs)

    fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Long =
        ((createdAtEpochMs + ttlMs - nowMs) / 1000L).coerceAtLeast(0L)

    fun markConsumed() {
        consumed = true
        secretBytes.fill(0)
    }

    /**
     * Copyable grouped Base32 string (no ambiguous characters like 0/O/1/I).
     */
    fun displayCode(): String {
        val encoded = encodeBase32(secretBytes)
        return encoded.chunked(4).joinToString("-")
    }

    /**
     * QR payload containing protocol version, ephemeral mailbox ID, and token.
     * Note: zero camera permission required — the phone displays this QR.
     */
    fun toQrPayload(): String {
        val tokenB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes)
        return "soulofmuse://pair?v=1&m=$mailboxId&t=$tokenB64"
    }

    companion object {
        const val DEFAULT_TTL_MS = 10 * 60 * 1000L // 10 minutes
        private const val TOKEN_BYTES = 16         // 128-bit secret
        private const val MAILBOX_BYTES = 16       // 128-bit opaque routing ID
        private const val BASE32_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun generate(
            nowMs: Long = System.currentTimeMillis(),
            ttlMs: Long = DEFAULT_TTL_MS,
            random: SecureRandom = SecureRandom(),
        ): PairingToken {
            val secret = ByteArray(TOKEN_BYTES).also { random.nextBytes(it) }
            val mailboxRaw = ByteArray(MAILBOX_BYTES).also { random.nextBytes(it) }
            val mailboxId = Base64.getUrlEncoder().withoutPadding().encodeToString(mailboxRaw)
            return PairingToken(
                mailboxId = mailboxId,
                secretBytes = secret,
                createdAtEpochMs = nowMs,
                ttlMs = ttlMs,
            )
        }

        private fun encodeBase32(bytes: ByteArray): String {
            val out = StringBuilder((bytes.size * 8 + 4) / 5)
            var buffer = 0
            var bitsLeft = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bitsLeft += 8
                while (bitsLeft >= 5) {
                    val index = (buffer shr (bitsLeft - 5)) and 0x1F
                    out.append(BASE32_ALPHABET[index])
                    bitsLeft -= 5
                }
            }
            if (bitsLeft > 0) {
                val index = (buffer shl (5 - bitsLeft)) and 0x1F
                out.append(BASE32_ALPHABET[index])
            }
            return out.toString()
        }
    }
}
