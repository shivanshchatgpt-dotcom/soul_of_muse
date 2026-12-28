package dev.hydra.soulofmuse.safety

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Global one-tap Kill Switch (Hard Rule 3).
 *
 * Works instantaneously offline or online: marks the session killed, cancels
 * every pending approval (fail-closed), invokes every teardown hook (clearing
 * preview memory, closing encrypted WebSockets, zeroing session keys, stopping
 * foreground service), and writes a `KILLED` audit entry.
 */
class KillSwitchController(
    private val auditLog: AuditLogStore,
    private val approvalGate: ApprovalGateManager,
) {
    private val killedFlag = AtomicBoolean(false)
    private val hooks = CopyOnWriteArrayList<() -> Unit>()

    fun registerTeardownHook(hook: () -> Unit) {
        hooks.add(hook)
    }

    fun isKilled(): Boolean = killedFlag.get()

    fun trigger(source: String = "owner") {
        killedFlag.set(true)
        approvalGate.denyAll()
        for (hook in hooks) {
            try {
                hook()
            } catch (_: Throwable) {
                // Kill switch must run every hook even if one throws.
            }
        }
        auditLog.record(
            tool = "kill",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.KILLED,
            summary = "Kill switch triggered by $source",
        )
    }

    fun clearKilledForNewOwnerSession() {
        killedFlag.set(false)
    }
}
