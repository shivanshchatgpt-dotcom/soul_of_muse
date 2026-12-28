package dev.hydra.soulofmuse.safety

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

data class PendingApproval(
    val id: String,
    val tool: ToolKind,
    val targetPackage: String,
    val category: ApprovalCategory,
    val reason: String,
    val nonRelaxable: Boolean,
    val detail: String,
    val createdAtEpochMs: Long,
)

/**
 * Coordinates tap-to-approve requests between the Safety Engine and the UI /
 * notification layer. Every pending request fails closed (denied) on timeout,
 * kill switch, or disconnect.
 */
class ApprovalGateManager(
    private val defaultTimeoutMs: Long = 60_000L,
) {
    private val _pending = MutableStateFlow<List<PendingApproval>>(emptyList())
    val pending: StateFlow<List<PendingApproval>> = _pending.asStateFlow()

    private val waiters = HashMap<String, CompletableDeferred<Boolean>>()

    @Synchronized
    fun enqueue(
        tool: ToolKind,
        targetPackage: String,
        category: ApprovalCategory,
        reason: String,
        nonRelaxable: Boolean,
        detail: String,
    ): Pair<PendingApproval, CompletableDeferred<Boolean>> {
        val request = PendingApproval(
            id = UUID.randomUUID().toString(),
            tool = tool,
            targetPackage = targetPackage,
            category = category,
            reason = reason,
            nonRelaxable = nonRelaxable,
            detail = detail.take(200),
            createdAtEpochMs = System.currentTimeMillis(),
        )
        val deferred = CompletableDeferred<Boolean>()
        waiters[request.id] = deferred
        _pending.value = _pending.value + request
        return request to deferred
    }

    suspend fun awaitDecision(
        request: PendingApproval,
        deferred: CompletableDeferred<Boolean>,
        timeoutMs: Long = defaultTimeoutMs,
    ): Boolean {
        val approved = withTimeoutOrNull(timeoutMs) {
            deferred.await()
        } ?: false
        remove(request.id)
        return approved
    }

    @Synchronized
    fun decide(id: String, approved: Boolean): Boolean {
        val deferred = waiters.remove(id) ?: return false
        _pending.value = _pending.value.filterNot { it.id == id }
        deferred.complete(approved)
        return true
    }

    @Synchronized
    fun denyAll() {
        val snapshot = waiters.values.toList()
        waiters.clear()
        _pending.value = emptyList()
        snapshot.forEach { it.complete(false) }
    }

    @Synchronized
    private fun remove(id: String) {
        waiters.remove(id)
        _pending.value = _pending.value.filterNot { it.id == id }
    }
}
