package dev.hydra.soulofmuse.accessibility

import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.model.UiTreeSnapshot

/**
 * Limits applied while capturing and sanitizing an accessibility tree so a very
 * deep or huge screen cannot exhaust memory or freeze the preview UI.
 */
data class UiTreeLimits(
    val maxDepth: Int = DEFAULT_MAX_DEPTH,
    val maxNodes: Int = DEFAULT_MAX_NODES,
    val maxTextLength: Int = DEFAULT_MAX_TEXT_LENGTH,
) {
    companion object {
        const val DEFAULT_MAX_DEPTH = 20
        const val DEFAULT_MAX_NODES = 400
        const val DEFAULT_MAX_TEXT_LENGTH = 300
    }
}

/**
 * Pure Kotlin sanitizer and formatter for UI tree snapshots.
 *
 * Enforces secret redaction right from Phase 1 (password flags, password
 * `InputType` variations, and secret-field heuristics on editable nodes) so
 * sensitive input values never appear even in the offline local preview.
 */
object UiTreeSanitizer {
    const val REDACTED_SECRET_PLACEHOLDER = "[REDACTED: secret field]"

    // Mirrors android.text.InputType constants without importing Android SDK.
    const val TYPE_MASK_CLASS = 0x0000000f
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_MASK_VARIATION = 0x00000ff0
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0
    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    private val sensitiveSubstrings = listOf(
        "password",
        "passwd",
        "passcode",
        "mpin",
        "upi pin",
        "upi_pin",
        "upi-pin",
        "atm pin",
        "atm_pin",
        "card number",
        "card_number",
        "cardnumber",
        "one-time",
        "one_time",
        "onetime",
        "cvv",
        "cvc",
        "secret",
        "auth_code",
        "authcode",
    )

    private val sensitiveWordRegex = Regex("""\b(pin|otp|pwd|pass)\b""", RegexOption.IGNORE_CASE)
    private val camelCaseBoundaryRegex = Regex("""([a-z])([A-Z])""")

    fun isPasswordInputType(inputType: Int): Boolean {
        val inputClass = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        return when (inputClass) {
            TYPE_CLASS_TEXT -> variation == TYPE_TEXT_VARIATION_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_WEB_PASSWORD

            TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    fun isSensitiveInput(
        isPassword: Boolean,
        isEditable: Boolean,
        inputType: Int,
        viewIdResourceName: String? = null,
        hintText: String? = null,
        contentDescription: String? = null,
    ): Boolean {
        if (isPassword || isPasswordInputType(inputType)) return true
        if (!isEditable) return false

        val signals = listOfNotNull(viewIdResourceName, hintText, contentDescription)
        return signals.any { raw ->
            val normalized = raw
                .replace(camelCaseBoundaryRegex, "$1 $2")
                .replace('_', ' ')
                .replace('-', ' ')
                .lowercase()
            sensitiveSubstrings.any { token ->
                normalized.contains(token.replace('_', ' ').replace('-', ' '))
            } || sensitiveWordRegex.containsMatchIn(normalized)
        }
    }

    fun sanitizeSnapshot(
        snapshot: UiTreeSnapshot,
        limits: UiTreeLimits = UiTreeLimits(),
    ): UiTreeSnapshot {
        val state = SanitizeState(truncated = snapshot.truncated)
        val sanitizedRoot = snapshot.root?.let { root ->
            sanitizeNode(root, depth = 0, state = state, limits = limits)
        }
        return snapshot.copy(
            root = sanitizedRoot,
            totalNodes = state.nodeCount,
            redactedCount = state.redactedCount,
            truncated = state.truncated,
        )
    }

    private fun sanitizeNode(
        node: UiNodeSnapshot,
        depth: Int,
        state: SanitizeState,
        limits: UiTreeLimits,
    ): UiNodeSnapshot? {
        if (state.nodeCount >= limits.maxNodes || depth > limits.maxDepth) {
            state.truncated = true
            return null
        }
        state.nodeCount++

        val sensitive = isSensitiveInput(
            isPassword = node.isPassword,
            isEditable = node.isEditable,
            inputType = node.inputType,
            viewIdResourceName = node.viewIdResourceName,
            hintText = node.hintText,
            contentDescription = node.contentDescription,
        )

        val safeText: String?
        val safeContentDesc: String?
        val redactedNow: Boolean

        if (sensitive) {
            redactedNow = !node.text.isNullOrEmpty() || !node.contentDescription.isNullOrEmpty() || node.isPassword
            if (redactedNow) {
                state.redactedCount++
            }
            safeText = if (!node.text.isNullOrEmpty()) REDACTED_SECRET_PLACEHOLDER else null
            // Avoid leaking typed digits that custom views mirror into contentDescription.
            safeContentDesc = if (!node.contentDescription.isNullOrEmpty() && !node.text.isNullOrEmpty()) {
                REDACTED_SECRET_PLACEHOLDER
            } else {
                node.contentDescription?.let { truncate(it, limits.maxTextLength) }
            }
        } else {
            redactedNow = false
            safeText = node.text?.let { truncate(it, limits.maxTextLength) }
            safeContentDesc = node.contentDescription?.let { truncate(it, limits.maxTextLength) }
        }

        val sanitizedChildren = mutableListOf<UiNodeSnapshot>()
        if (depth < limits.maxDepth) {
            for (child in node.children) {
                if (state.nodeCount >= limits.maxNodes) {
                    state.truncated = true
                    break
                }
                sanitizeNode(child, depth + 1, state, limits)?.let { sanitizedChildren.add(it) }
            }
        } else if (node.children.isNotEmpty()) {
            state.truncated = true
        }

        return node.copy(
            className = truncate(node.className.ifBlank { "View" }, 120),
            text = safeText,
            contentDescription = safeContentDesc,
            viewIdResourceName = node.viewIdResourceName?.let { truncate(it, 160) },
            hintText = node.hintText?.let { truncate(it, limits.maxTextLength) },
            wasRedacted = redactedNow || node.wasRedacted,
            children = sanitizedChildren,
        )
    }

    fun formatTree(snapshot: UiTreeSnapshot): String {
        val sb = StringBuilder()
        sb.appendLine("Active package: ${snapshot.activePackageName.ifBlank { "(unknown)" }}")
        sb.appendLine(
            "Windows (${snapshot.windowsInspected}): " +
                snapshot.windowPackages.ifEmpty { listOf("(none)") }.joinToString(", "),
        )
        sb.append("Nodes: ${snapshot.totalNodes} | Redacted: ${snapshot.redactedCount}")
        if (snapshot.truncated) {
            sb.append(" | TRUNCATED (safety cap)")
        }
        sb.appendLine()
        sb.appendLine("─".repeat(36))

        val root = snapshot.root
        if (root == null) {
            sb.appendLine("(No readable UI root right now.)")
            return sb.toString()
        }
        appendNode(sb, root, depth = 0)
        return sb.toString().trimEnd()
    }

    private fun appendNode(sb: StringBuilder, node: UiNodeSnapshot, depth: Int) {
        val indent = "  ".repeat(depth)
        val shortClass = node.className.substringAfterLast('.')
        sb.append(indent).append(shortClass)

        val flags = buildList {
            if (node.isClickable) add("click")
            if (node.isLongClickable) add("long")
            if (node.isScrollable) add("scroll")
            if (node.isEditable) add("edit")
            if (node.isPassword || node.wasRedacted) add("secret")
            if (node.isFocused) add("focus")
            if (!node.isEnabled) add("disabled")
        }
        if (flags.isNotEmpty()) {
            sb.append(" [").append(flags.joinToString(",")).append("]")
        }
        sb.append(" ").append(node.bounds)

        node.text?.takeIf { it.isNotEmpty() }?.let {
            sb.append(" text=\"").append(escapeForDisplay(it)).append("\"")
        }
        node.contentDescription?.takeIf { it.isNotEmpty() && it != node.text }?.let {
            sb.append(" desc=\"").append(escapeForDisplay(it)).append("\"")
        }
        node.hintText?.takeIf { it.isNotEmpty() }?.let {
            sb.append(" hint=\"").append(escapeForDisplay(it)).append("\"")
        }
        node.viewIdResourceName?.takeIf { it.isNotEmpty() }?.let {
            sb.append(" id=").append(it.substringAfterLast('/'))
        }
        sb.appendLine()

        for (child in node.children) {
            appendNode(sb, child, depth + 1)
        }
    }

    private fun truncate(value: String, maxLength: Int): String {
        if (value.length <= maxLength) return value
        return value.take(maxLength) + "…"
    }

    private fun escapeForDisplay(value: String): String =
        value.replace("\n", "\\n").replace("\r", "\\r")

    private class SanitizeState(
        var nodeCount: Int = 0,
        var redactedCount: Int = 0,
        var truncated: Boolean = false,
    )
}
