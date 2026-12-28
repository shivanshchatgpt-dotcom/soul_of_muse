package dev.hydra.soulofmuse.network

import dev.hydra.soulofmuse.crypto.AndroidKeystoreIdentity
import dev.hydra.soulofmuse.crypto.E2eeProtocol
import dev.hydra.soulofmuse.crypto.EncryptedChannel
import dev.hydra.soulofmuse.crypto.HandshakeResult
import dev.hydra.soulofmuse.crypto.IdentityKeyPair
import dev.hydra.soulofmuse.crypto.PairingToken
import dev.hydra.soulofmuse.safety.AuditOutcome
import dev.hydra.soulofmuse.safety.ProtectedTargetsPolicy
import dev.hydra.soulofmuse.safety.SafetyRuntime
import dev.hydra.soulofmuse.safety.SessionMode
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Manages the outbound end-to-end encrypted session lifecycle:
 * - Unconfigured / unreachable relay => `AGENT_UNREACHABLE` (fail-closed).
 * - Initial pairing => 128-bit single-use token (10-min TTL) + on-phone SAS
 *   verification + Approve/Reject (defaults to `VIEW_ONLY`!).
 * - Reconnect => pinned agent key verification + exponential backoff w/ jitter.
 * - Instant revocation on re-pair or kill switch (socket close + key zeroize).
 */
class RelaySessionManager(
    private val identityProvider: () -> IdentityKeyPair = { AndroidKeystoreIdentity() },
    private val transportFactory: () -> RelayTransport = { OkHttpRelayTransport() },
    private val relayUrlProvider: () -> String = { RelayConfig.defaultRelayUrl },
    private val allowInsecureLoopbackForTests: Boolean = false,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backoff = BackoffCalculator()

    private val _connectionState = MutableStateFlow(ConnectionState.OFF)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _statusDetail = MutableStateFlow("Not paired yet. Control is OFF.")
    val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

    private val _activePairingDisplayCode = MutableStateFlow<String?>(null)
    val activePairingDisplayCode: StateFlow<String?> = _activePairingDisplayCode.asStateFlow()

    private val _activePairingQrPayload = MutableStateFlow<String?>(null)
    val activePairingQrPayload: StateFlow<String?> = _activePairingQrPayload.asStateFlow()

    private val _activePairingExpiresAtMs = MutableStateFlow<Long?>(null)
    val activePairingExpiresAtMs: StateFlow<Long?> = _activePairingExpiresAtMs.asStateFlow()

    private val _pendingAgentApproval = MutableStateFlow<PendingAgentApproval?>(null)
    val pendingAgentApproval: StateFlow<PendingAgentApproval?> = _pendingAgentApproval.asStateFlow()

    private val _pairedAgentLabel = MutableStateFlow<String?>(null)
    val pairedAgentLabel: StateFlow<String?> = _pairedAgentLabel.asStateFlow()

    @Volatile
    private var transport: RelayTransport? = null

    @Volatile
    private var channel: EncryptedChannel? = null

    @Volatile
    private var activeToken: PairingToken? = null

    @Volatile
    private var activeHandshake: E2eeProtocol.PhoneHandshakeSession? = null

    @Volatile
    private var pendingHandshakeResult: HandshakeResult? = null

    @Volatile
    private var pinnedAgentPub: ByteArray? = null

    @Volatile
    private var mailboxId: String? = null

    @Volatile
    private var shouldReconnect: Boolean = false

    @Volatile
    private var reconnectJob: Job? = null

    /**
     * Hook wired in Phase 4 to dispatch decrypted JSON-RPC tool requests.
     */
    @Volatile
    var onEncryptedRequest: (suspend (String) -> String)? = null

    /**
     * Optional callback fired whenever the foreground service should stop/update.
     */
    @Volatile
    var onSessionStateChanged: ((ConnectionState, String) -> Unit)? = null

    init {
        SafetyRuntime.killSwitch.registerTeardownHook {
            shutdownInternal(nextState = ConnectionState.OFF, detail = "Killed — connection closed and keys wiped.")
        }
    }

    fun startNewPairing(): PairingToken {
        revokeOldAgentLocked(reason = "Re-pairing started")
        SafetyRuntime.killSwitch.clearKilledForNewOwnerSession()

        val token = PairingToken.generate()
        activeToken = token
        mailboxId = token.mailboxId
        _activePairingDisplayCode.value = token.displayCode()
        _activePairingQrPayload.value = token.toQrPayload()
        _activePairingExpiresAtMs.value = token.createdAtEpochMs + token.ttlMs
        shouldReconnect = true
        backoff.reset()

        SafetyRuntime.recordAudit(
            tool = "pairing_start",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.ALLOWED,
            summary = "Generated single-use 128-bit pairing token (10 min TTL)",
        )

        val relayUrl = relayUrlProvider()
        if (!RelayConfig.isValidRelayUrl(relayUrl, allowInsecureLoopbackForTests)) {
            updateState(
                ConnectionState.AGENT_UNREACHABLE,
                "Agent unreachable — relay endpoint is not configured in this build.",
            )
            return token
        }

        updateState(ConnectionState.WAITING_FOR_PAIRING, "Share QR or code with your agent (valid 10 min).")
        dialRelay(relayUrl, token.mailboxId)
        return token
    }

    fun approvePendingAgent(initialMode: SessionMode = SessionMode.VIEW_ONLY) {
        val result = pendingHandshakeResult ?: return
        pendingHandshakeResult = null
        _pendingAgentApproval.value = null

        pinnedAgentPub = result.agentIdentityPub.copyOf()
        _pairedAgentLabel.value = result.agentLabel
        channel = result.channel

        // Pairing token is strictly single-use; clear UI code once approved.
        activeToken?.markConsumed()
        _activePairingDisplayCode.value = null
        _activePairingQrPayload.value = null
        _activePairingExpiresAtMs.value = null

        // Default to VIEW_ONLY on fresh agent approval (safest!).
        val safeMode = if (initialMode == SessionMode.OFF) SessionMode.VIEW_ONLY else initialMode
        SafetyRuntime.setSessionMode(safeMode)
        updateState(
            ConnectionState.CONNECTED,
            "Agent connected: ${result.agentLabel} (${safeMode.name}).",
        )
        SafetyRuntime.recordAudit(
            tool = "pairing_approved",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.APPROVED,
            summary = "Approved agent '${result.agentLabel}' (SAS ${result.sasCode}) in ${safeMode.name} mode",
        )
    }

    fun rejectPendingAgent() {
        val pending = _pendingAgentApproval.value
        pendingHandshakeResult?.channel?.zeroize()
        pendingHandshakeResult = null
        _pendingAgentApproval.value = null
        shutdownInternal(
            nextState = ConnectionState.REVOKED,
            detail = "Rejected agent '${pending?.agentLabel.orEmpty()}'. Connection closed.",
        )
        SafetyRuntime.recordAudit(
            tool = "pairing_rejected",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.DENIED,
            summary = "Rejected pairing attempt from '${pending?.agentLabel.orEmpty()}'",
        )
    }

    fun revokeAndClearPairing() {
        revokeOldAgentLocked(reason = "Owner revoked paired agent")
        updateState(ConnectionState.REVOKED, "Old agent revoked. Start new pairing to reconnect.")
    }

    fun onNetworkAvailable() {
        if (!shouldReconnect || SafetyRuntime.killSwitch.isKilled()) return
        val relayUrl = relayUrlProvider()
        val mb = mailboxId ?: return
        if (!RelayConfig.isValidRelayUrl(relayUrl, allowInsecureLoopbackForTests)) return
        backoff.reset()
        if (_connectionState.value == ConnectionState.AGENT_UNREACHABLE) {
            dialRelay(relayUrl, mb)
        }
    }

    fun sendEncryptedText(plaintext: String): Boolean {
        val ch = channel ?: return false
        val tr = transport ?: return false
        if (ch.isClosed()) return false
        val frame = ch.encryptFrame(plaintext.toByteArray(Charsets.UTF_8))
        return tr.sendBinary(frame)
    }

    fun isChannelOpen(): Boolean = channel?.isClosed() == false

    private fun dialRelay(relayUrl: String, mb: String) {
        if (!shouldReconnect || SafetyRuntime.killSwitch.isKilled()) return
        transport?.close(1000, "redial")
        val nextTransport = transportFactory()
        transport = nextTransport

        updateState(ConnectionState.CONNECTING, "Connecting outbound to relay…")
        val wsUrl = RelayConfig.buildPhoneSocketUrl(relayUrl, mb)
        nextTransport.connect(
            wsUrl,
            object : RelayTransport.Listener {
                override fun onOpen() {
                    backoff.reset()
                    startHandshake(nextTransport, mb)
                }

                override fun onText(text: String) {
                    handleHandshakeText(nextTransport, text)
                }

                override fun onBinary(bytes: ByteArray) {
                    handleEncryptedBinary(bytes)
                }

                override fun onClosed(code: Int, reason: String) {
                    channel?.zeroize()
                    channel = null
                    if (shouldReconnect && !SafetyRuntime.killSwitch.isKilled()) {
                        scheduleReconnect("Connection closed ($code). Retrying…")
                    }
                }

                override fun onFailure(error: Throwable) {
                    channel?.zeroize()
                    channel = null
                    if (shouldReconnect && !SafetyRuntime.killSwitch.isKilled()) {
                        scheduleReconnect("Agent unreachable (${error.javaClass.simpleName}).")
                    }
                }
            },
        )
    }

    private fun startHandshake(tr: RelayTransport, mb: String) {
        val identity = identityProvider()
        val hs = E2eeProtocol.PhoneHandshakeSession(
            mailboxId = mb,
            pairingEpoch = SafetyRuntime.session.value.pairingEpoch,
            phoneIdentity = identity,
            pairingToken = if (pinnedAgentPub == null) activeToken else null,
            pinnedAgentIdentityPub = pinnedAgentPub,
        )
        activeHandshake = hs
        val hello = hs.createPhoneHello()
        if (pinnedAgentPub == null) {
            updateState(ConnectionState.WAITING_FOR_PAIRING, "Waiting for agent to join with pairing code…")
        }
        tr.sendText(WireCodec.encodePhoneHello(hello))
    }

    private fun handleHandshakeText(tr: RelayTransport, text: String) {
        val hs = activeHandshake ?: return
        try {
            val agentHello = WireCodec.decodeAgentHello(text)
            val (confirm, result) = hs.processAgentHello(agentHello)
            tr.sendText(WireCodec.encodePhoneConfirm(confirm))

            if (pinnedAgentPub != null) {
                // Previously approved agent with matching pinned EC identity key.
                channel = result.channel
                updateState(
                    ConnectionState.CONNECTED,
                    "Reconnected to ${result.agentLabel} (${SafetyRuntime.session.value.mode.name}).",
                )
            } else {
                // New pairing: MUST pause for explicit on-phone SAS Approve/Reject.
                pendingHandshakeResult = result
                _pendingAgentApproval.value = PendingAgentApproval(
                    agentLabel = result.agentLabel,
                    sasCode = result.sasCode,
                    agentIdentityPubB64 = Base64.getEncoder().encodeToString(result.agentIdentityPub),
                )
                updateState(
                    ConnectionState.AWAITING_OWNER_APPROVAL,
                    "Agent connected — verify SAS code ${result.sasCode} and Approve or Reject.",
                )
            }
        } catch (ex: Exception) {
            SafetyRuntime.recordAudit(
                tool = "handshake_failed",
                targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
                outcome = AuditOutcome.DENIED,
                summary = "Refused handshake: ${ex.message}",
            )
            tr.close(1008, "handshake refused")
            updateState(ConnectionState.WAITING_FOR_PAIRING, "Handshake refused: ${ex.message}")
        }
    }

    private fun handleEncryptedBinary(bytes: ByteArray) {
        val ch = channel
        if (ch == null || ch.isClosed()) return
        try {
            val (frameType, plaintextBytes) = ch.decryptFrame(bytes)
            if (frameType == EncryptedChannel.FRAME_TYPE_REVOKED) {
                revokeAndClearPairing()
                return
            }
            val requestJson = String(plaintextBytes, Charsets.UTF_8)
            val handler = onEncryptedRequest ?: return
            scope.launch {
                val responseJson = handler(requestJson)
                sendEncryptedText(responseJson)
            }
        } catch (ex: SecurityException) {
            SafetyRuntime.recordAudit(
                tool = "e2ee_frame_rejected",
                targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
                outcome = AuditOutcome.DENIED,
                summary = "Rejected frame: ${ex.message}",
            )
            shutdownInternal(ConnectionState.AGENT_UNREACHABLE, "Security error — session closed: ${ex.message}")
        }
    }

    private fun scheduleReconnect(detail: String) {
        // Fail closed: reset privileged modes/clipboard whenever connection drops.
        SafetyRuntime.endSessionReset()
        updateState(ConnectionState.AGENT_UNREACHABLE, detail)
        reconnectJob?.cancel()
        val delayMs = backoff.nextDelayMs(jitterFraction = (Math.random() * 0.4) - 0.2)
        val relayUrl = relayUrlProvider()
        val mb = mailboxId ?: return
        if (!RelayConfig.isValidRelayUrl(relayUrl, allowInsecureLoopbackForTests)) return
        reconnectJob = scope.launch {
            delay(delayMs)
            if (shouldReconnect && !SafetyRuntime.killSwitch.isKilled()) {
                dialRelay(relayUrl, mb)
            }
        }
    }

    private fun revokeOldAgentLocked(reason: String) {
        // Notify active peer of revocation if currently open, then tear down.
        val ch = channel
        val tr = transport
        if (ch != null && tr != null && !ch.isClosed()) {
            try {
                val revokedFrame = ch.encryptFrame(
                    plaintext = "{\"revoked\":true}".toByteArray(Charsets.UTF_8),
                    frameType = EncryptedChannel.FRAME_TYPE_REVOKED,
                )
                tr.sendBinary(revokedFrame)
            } catch (_: Throwable) {
                // Best effort only.
            }
        }
        pinnedAgentPub = null
        _pairedAgentLabel.value = null
        _pendingAgentApproval.value = null
        pendingHandshakeResult?.channel?.zeroize()
        pendingHandshakeResult = null
        activeToken?.markConsumed()
        activeToken = null
        _activePairingDisplayCode.value = null
        _activePairingQrPayload.value = null
        _activePairingExpiresAtMs.value = null
        SafetyRuntime.bumpPairingEpoch()
        shutdownInternal(ConnectionState.REVOKED, reason)
        SafetyRuntime.recordAudit(
            tool = "agent_revoked",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.ALLOWED,
            summary = reason,
        )
    }

    private fun shutdownInternal(nextState: ConnectionState, detail: String) {
        shouldReconnect = false
        reconnectJob?.cancel()
        reconnectJob = null
        pendingHandshakeResult?.channel?.zeroize()
        pendingHandshakeResult = null
        _pendingAgentApproval.value = null
        channel?.zeroize()
        channel = null
        val tr = transport
        transport = null
        tr?.close(1000, detail.take(64))
        activeHandshake = null
        updateState(nextState, detail)
    }

    private fun updateState(state: ConnectionState, detail: String) {
        _connectionState.value = state
        _statusDetail.value = detail
        onSessionStateChanged?.invoke(state, detail)
    }
}
