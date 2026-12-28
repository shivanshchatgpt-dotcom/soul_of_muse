package dev.hydra.soulofmuse.network

enum class ConnectionState {
    OFF,
    WAITING_FOR_PAIRING,
    CONNECTING,
    AGENT_UNREACHABLE,
    AWAITING_OWNER_APPROVAL,
    CONNECTED,
    REVOKED,
}

data class PendingAgentApproval(
    val agentLabel: String,
    val sasCode: String,
    val agentIdentityPubB64: String,
)

data class BackoffCalculator(
    private val baseMs: Long = 2_000L,
    private val maxMs: Long = 60_000L,
) {
    private var attempt: Int = 0

    @Synchronized
    fun nextDelayMs(jitterFraction: Double = 0.0): Long {
        val exp = (baseMs * (1L shl attempt.coerceAtMost(5))).coerceAtMost(maxMs)
        attempt = (attempt + 1).coerceAtMost(6)
        val jitter = (exp * jitterFraction.coerceIn(-0.2, 0.2)).toLong()
        return (exp + jitter).coerceIn(500L, maxMs)
    }

    @Synchronized
    fun reset() {
        attempt = 0
    }
}
