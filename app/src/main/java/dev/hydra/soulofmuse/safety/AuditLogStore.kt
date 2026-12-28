package dev.hydra.soulofmuse.safety

import java.time.Instant

enum class AuditOutcome {
    ALLOWED,
    APPROVED,
    DENIED,
    BLOCKED_APP,
    PASSWORD_REFUSED,
    VIEW_ONLY_REFUSED,
    KILLED,
    ERROR,
}

data class AuditEntry(
    val timestampIso: String,
    val tool: String,
    val targetPackage: String,
    val outcome: AuditOutcome,
    val summary: String,
    val pairingEpoch: Long = 0L,
) {
    fun toJsonLine(): String = buildString {
        append('{')
        append("\"ts\":\"").append(escapeJson(timestampIso)).append("\",")
        append("\"tool\":\"").append(escapeJson(tool)).append("\",")
        append("\"pkg\":\"").append(escapeJson(targetPackage)).append("\",")
        append("\"outcome\":\"").append(outcome.name).append("\",")
        append("\"epoch\":").append(pairingEpoch).append(',')
        append("\"summary\":\"").append(escapeJson(summary)).append("\"")
        append('}')
    }

    private fun escapeJson(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}

/**
 * Rolling, size- and count-capped audit log (Hard Rule 9).
 *
 * Guarantees:
 * - Never stores password-field text or raw secrets (scrubbed before append).
 * - Enforces both `maxEntries` (default 10,000) and `maxBytes` (default 5 MB)
 *   via FIFO rotation so storage cannot grow unbounded.
 * - Exportable as JSONL by the owner via Android Storage Access Framework.
 */
class AuditLogStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    private val entries = ArrayDeque<AuditEntry>()
    private var currentBytes: Int = 0

    @Synchronized
    fun record(
        tool: String,
        targetPackage: String,
        outcome: AuditOutcome,
        summary: String,
        pairingEpoch: Long = 0L,
        timestampIso: String = Instant.now().toString(),
        isSensitiveText: Boolean = false,
    ): AuditEntry {
        val safeSummary = when {
            isSensitiveText || outcome == AuditOutcome.PASSWORD_REFUSED ->
                "[REDACTED: secret input never logged]"
            else -> scrubSummary(summary)
        }
        val entry = AuditEntry(
            timestampIso = timestampIso,
            tool = tool.take(64),
            targetPackage = targetPackage.take(160),
            outcome = outcome,
            summary = safeSummary,
            pairingEpoch = pairingEpoch,
        )
        val lineSize = entry.toJsonLine().toByteArray(Charsets.UTF_8).size + 1
        entries.addLast(entry)
        currentBytes += lineSize
        enforceCaps()
        return entry
    }

    @Synchronized
    fun snapshot(): List<AuditEntry> = entries.toList()

    @Synchronized
    fun sizeBytes(): Int = currentBytes

    @Synchronized
    fun clear() {
        entries.clear()
        currentBytes = 0
    }

    @Synchronized
    fun exportJsonLines(): String =
        entries.joinToString(separator = "\n") { it.toJsonLine() }

    private fun enforceCaps() {
        while (entries.size > maxEntries || (entries.isNotEmpty() && currentBytes > maxBytes)) {
            val dropped = entries.removeFirst()
            currentBytes -= dropped.toJsonLine().toByteArray(Charsets.UTF_8).size + 1
            if (currentBytes < 0) currentBytes = 0
        }
    }

    private fun scrubSummary(raw: String): String {
        val trimmed = raw.take(MAX_SUMMARY_LENGTH)
        return if (ActionPolicyEngine.looksLikePaymentCardNumber(trimmed)) {
            "[REDACTED: card-like sequence]"
        } else {
            trimmed
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 10_000
        const val DEFAULT_MAX_BYTES = 5 * 1024 * 1024 // 5 MB
        const val MAX_SUMMARY_LENGTH = 240
    }
}
