package dev.hydra.soulofmuse.tools

import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.model.UiTreeSnapshot
import dev.hydra.soulofmuse.network.WireCodec
import dev.hydra.soulofmuse.safety.ActionPolicyEngine
import dev.hydra.soulofmuse.safety.ApprovalGateManager
import dev.hydra.soulofmuse.safety.AuditLogStore
import dev.hydra.soulofmuse.safety.AuditOutcome
import dev.hydra.soulofmuse.safety.BlockedAppsPolicy
import dev.hydra.soulofmuse.safety.PolicyDecision
import dev.hydra.soulofmuse.safety.PolicyRequest
import dev.hydra.soulofmuse.safety.ProtectedTargetsPolicy
import dev.hydra.soulofmuse.safety.SessionPolicyState
import dev.hydra.soulofmuse.safety.ToolKind
import java.time.Instant

/**
 * Pure Kotlin MCP-style JSON-RPC 2.0 dispatcher for all 14 Soul of Muse tools.
 *
 * Pipeline for every call:
 *   parse -> rate limit -> policy engine (view-only, blocked apps, multi-window
 *   fail-closed, self-UI guard, password/card refusal, approval gate) -> execute
 *   -> untrusted envelope (for content-returning tools) -> size truncation cap
 *   -> audit log.
 */
class ToolDispatcher(
    private val bridge: DeviceBridge,
    private val policyEngine: ActionPolicyEngine,
    private val sessionProvider: () -> SessionPolicyState,
    private val blockedAppsProvider: () -> BlockedAppsPolicy,
    private val approvalGate: ApprovalGateManager,
    private val auditLog: AuditLogStore,
    private val rateLimiter: RateLimiter = RateLimiter(),
    private val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
) {
    suspend fun dispatch(rawRequestJson: String): String {
        val reqId = extractJsonValue(rawRequestJson, "id") ?: "0"
        val method = extractJsonString(rawRequestJson, "method") ?: "tools/call"

        if (method == "tools/list") {
            return jsonRpcResult(reqId, buildToolsListJson())
        }
        if (method != "tools/call") {
            return jsonRpcError(reqId, -32601, "METHOD_NOT_FOUND", "Unknown method: $method")
        }

        val toolName = extractToolName(rawRequestJson)
            ?: return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "Missing params.name")
        val toolKind = TOOL_MAP[toolName]
            ?: return jsonRpcError(reqId, -32601, "UNKNOWN_TOOL", "Unknown tool: $toolName")

        if (!rateLimiter.allow(toolName)) {
            auditLog.record(toolName, "", AuditOutcome.DENIED, "Rate limit exceeded")
            return jsonRpcError(reqId, -32029, "RATE_LIMITED", "Rate limit exceeded for '$toolName'.")
        }

        val session = sessionProvider()
        val blocked = blockedAppsProvider()
        val snapshot = if (toolKind != ToolKind.KILL && toolKind != ToolKind.SESSION_STATUS &&
            toolKind != ToolKind.LIST_APPS && toolKind != ToolKind.NOTIFICATIONS_READ
        ) {
            bridge.readUiTree()
        } else {
            null
        }
        val activePkg = snapshot?.activePackageName.orEmpty()
        val windowPkgs = snapshot?.windowPackages.orEmpty()
        val visibleTexts = snapshot?.root?.let { collectTexts(it) }.orEmpty()

        val argsBlock = extractArgsObject(rawRequestJson)
        val x = extractJsonNumber(argsBlock, "x")?.toFloat()
        val y = extractJsonNumber(argsBlock, "y")?.toFloat()
        val targetNode = if (snapshot?.root != null && x != null && y != null) {
            findNodeAt(snapshot.root, x.toInt(), y.toInt())
        } else if (toolKind == ToolKind.TYPE_TEXT) {
            snapshot?.root?.let { findFocusedNode(it) }
        } else {
            null
        }
        val targetPkgArg = extractJsonString(argsBlock, "package_name")
        val textArg = extractJsonString(argsBlock, "text")
        val hintArg = extractJsonString(argsBlock, "target_hint")
        val keyArg = extractJsonString(argsBlock, "key")

        // Deterministic policy check BEFORE execution (never delegates safety to agent).
        val decision = policyEngine.evaluate(
            session = session,
            blockedApps = blocked,
            request = PolicyRequest(
                tool = toolKind,
                activePackage = activePkg,
                visibleWindowPackages = windowPkgs,
                targetPackage = targetPkgArg,
                targetNode = targetNode,
                targetTextHint = hintArg ?: keyArg,
                typedText = textArg,
                visibleScreenTexts = visibleTexts,
            ),
        )

        when (decision) {
            is PolicyDecision.Deny -> {
                val outcome = when (decision.code) {
                    "BLOCKED_APP_VISIBLE", "BLOCKED_APP" -> AuditOutcome.BLOCKED_APP
                    "PASSWORD_FIELD_REFUSED", "SECRET_FIELD_REFUSED", "CARD_NUMBER_REFUSED" ->
                        AuditOutcome.PASSWORD_REFUSED
                    "VIEW_ONLY_MODE" -> AuditOutcome.VIEW_ONLY_REFUSED
                    else -> AuditOutcome.DENIED
                }
                auditLog.record(
                    tool = toolName,
                    targetPackage = targetPkgArg ?: activePkg,
                    outcome = outcome,
                    summary = decision.reason,
                    pairingEpoch = session.pairingEpoch,
                    isSensitiveText = outcome == AuditOutcome.PASSWORD_REFUSED,
                )
                return jsonRpcError(reqId, -32001, decision.code, decision.reason)
            }

            is PolicyDecision.RequireApproval -> {
                val detail = "$toolName on ${targetPkgArg ?: activePkg}"
                val (pending, deferred) = approvalGate.enqueue(
                    tool = toolKind,
                    targetPackage = targetPkgArg ?: activePkg,
                    category = decision.category,
                    reason = decision.reason,
                    nonRelaxable = decision.nonRelaxable,
                    detail = detail,
                )
                val approved = approvalGate.awaitDecision(pending, deferred)
                if (!approved) {
                    auditLog.record(
                        tool = toolName,
                        targetPackage = targetPkgArg ?: activePkg,
                        outcome = AuditOutcome.DENIED,
                        summary = "Denied or timed out: $detail",
                        pairingEpoch = session.pairingEpoch,
                    )
                    return jsonRpcError(reqId, -32003, "APPROVAL_DENIED", "Owner denied or timed out.")
                }
                auditLog.record(
                    tool = toolName,
                    targetPackage = targetPkgArg ?: activePkg,
                    outcome = AuditOutcome.APPROVED,
                    summary = "Owner approved: $detail",
                    pairingEpoch = session.pairingEpoch,
                )
            }

            PolicyDecision.Allow -> Unit
        }

        val nowIso = Instant.now().toString()
        val resultJson = when (toolKind) {
            ToolKind.SESSION_STATUS -> buildSessionStatusJson(session)
            ToolKind.KILL -> {
                bridge.triggerKill("agent_tool")
                "{\"ok\":true,\"status\":\"killed\"}"
            }

            ToolKind.SCREEN_READ -> {
                if (snapshot == null) {
                    return jsonRpcError(reqId, -32010, "NO_SCREEN", "Accessibility service unavailable or no window.")
                }
                val (treeJson, truncated) = serializeTreeCapped(snapshot, maxResponseBytes)
                auditLog.record(toolName, activePkg, AuditOutcome.ALLOWED, "Read ${snapshot.totalNodes} nodes", session.pairingEpoch)
                UntrustedEnvelope.wrap("screen_read", nowIso, activePkg, treeJson, truncated || snapshot.truncated)
            }

            ToolKind.SCREEN_SHOT -> {
                val shot = bridge.takeScreenshot()
                if (!shot.ok) {
                    auditLog.record(toolName, activePkg, AuditOutcome.ERROR, shot.errorMessage, session.pairingEpoch)
                    return jsonRpcError(reqId, -32011, shot.errorCode.ifBlank { "SCREENSHOT_FAILED" }, shot.errorMessage)
                }
                auditLog.record(toolName, activePkg, AuditOutcome.ALLOWED, "Screenshot ${shot.width}x${shot.height} (${shot.byteSize}B)", session.pairingEpoch)
                val data = buildString {
                    append('{')
                    append("\"mime_type\":\"").append(WireCodec.escape(shot.mimeType)).append("\",")
                    append("\"width\":").append(shot.width).append(',')
                    append("\"height\":").append(shot.height).append(',')
                    append("\"original_width\":").append(shot.originalWidth).append(',')
                    append("\"original_height\":").append(shot.originalHeight).append(',')
                    append("\"byte_size\":").append(shot.byteSize).append(',')
                    append("\"base64\":\"").append(shot.base64Data).append("\"")
                    append('}')
                }
                UntrustedEnvelope.wrap("screen_shot", nowIso, activePkg, data, truncated = false)
            }

            ToolKind.LIST_APPS -> {
                val apps = bridge.listApps().filterNot { blocked.isBlocked(it.packageName) }
                val appsJson = apps.joinToString(prefix = "[", postfix = "]") { entry ->
                    "{\"package_name\":\"${WireCodec.escape(entry.packageName)}\",\"label\":\"${WireCodec.escape(entry.label)}\"}"
                }
                auditLog.record(toolName, "", AuditOutcome.ALLOWED, "Listed ${apps.size} apps (blocked hidden)", session.pairingEpoch)
                "{\"apps\":$appsJson}"
            }

            ToolKind.NOTIFICATIONS_READ -> {
                val notes = bridge.readNotifications().filterNot { blocked.isBlocked(it.packageName) }
                val arrJson = notes.joinToString(prefix = "[", postfix = "]") { n ->
                    "{\"package_name\":\"${WireCodec.escape(n.packageName)}\"," +
                        "\"title\":\"${WireCodec.escape(n.title)}\"," +
                        "\"text\":\"${WireCodec.escape(n.text)}\"," +
                        "\"posted_at_ms\":${n.postedAtEpochMs}}"
                }
                val (capped, truncated) = capJsonString(arrJson, maxResponseBytes)
                auditLog.record(toolName, "", AuditOutcome.ALLOWED, "Read ${notes.size} notifications (blocked hidden)", session.pairingEpoch)
                UntrustedEnvelope.wrap("notifications_read", nowIso, "", capped, truncated)
            }

            ToolKind.CLIPBOARD_READ -> {
                val text = bridge.readClipboard().orEmpty()
                val (capped, truncated) = capPlainText(text, maxResponseBytes / 2)
                auditLog.record(toolName, "", AuditOutcome.ALLOWED, "Read clipboard (${capped.length} chars)", session.pairingEpoch)
                UntrustedEnvelope.wrap(
                    "clipboard_read",
                    nowIso,
                    activePkg,
                    "{\"text\":\"${WireCodec.escape(capped)}\"}",
                    truncated,
                )
            }

            ToolKind.TAP -> {
                if (x == null || y == null) {
                    return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "tap requires numeric x and y.")
                }
                actionResultJson(reqId, bridge.tap(x, y))
            }

            ToolKind.LONG_PRESS -> {
                if (x == null || y == null) {
                    return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "long_press requires numeric x and y.")
                }
                val dur = extractJsonNumber(argsBlock, "duration_ms")?.toLong() ?: 650L
                actionResultJson(reqId, bridge.longPress(x, y, dur))
            }

            ToolKind.SWIPE -> {
                val sx = extractJsonNumber(argsBlock, "start_x")?.toFloat()
                val sy = extractJsonNumber(argsBlock, "start_y")?.toFloat()
                val ex = extractJsonNumber(argsBlock, "end_x")?.toFloat()
                val ey = extractJsonNumber(argsBlock, "end_y")?.toFloat()
                if (sx == null || sy == null || ex == null || ey == null) {
                    return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "swipe requires start_x, start_y, end_x, end_y.")
                }
                val dur = extractJsonNumber(argsBlock, "duration_ms")?.toLong() ?: 300L
                actionResultJson(reqId, bridge.swipe(sx, sy, ex, ey, dur))
            }

            ToolKind.SCROLL -> {
                val dir = extractJsonString(argsBlock, "direction") ?: "down"
                actionResultJson(reqId, bridge.scroll(dir))
            }

            ToolKind.TYPE_TEXT -> {
                val text = textArg ?: return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "type_text requires 'text'.")
                actionResultJson(reqId, bridge.typeText(text, hintArg))
            }

            ToolKind.KEY -> {
                val k = keyArg ?: return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "key requires 'key' (back|home|recents).")
                actionResultJson(reqId, bridge.key(k))
            }

            ToolKind.OPEN_APP -> {
                val pkg = targetPkgArg ?: return jsonRpcError(reqId, -32602, "INVALID_PARAMS", "open_app requires 'package_name'.")
                actionResultJson(reqId, bridge.openApp(pkg))
            }
        }

        val (finalPayload, wasTruncated) = if (toolKind == ToolKind.SCREEN_SHOT) {
            resultJson to false
        } else {
            capJsonString(resultJson, maxResponseBytes)
        }
        val responseBody = if (wasTruncated) {
            "{\"truncated\":true,\"truncation_marker\":\"[TRUNCATED: response exceeded ${maxResponseBytes}B cap]\",\"preview\":\"${WireCodec.escape(finalPayload)}\"}"
        } else {
            finalPayload
        }
        return jsonRpcResult(reqId, responseBody)
    }

    private fun actionResultJson(reqId: String, result: dev.hydra.soulofmuse.accessibility.ActionResult): String {
        if (!result.ok) {
            return jsonRpcError(reqId, -32020, result.code, result.message)
        }
        return "{\"ok\":true,\"code\":\"${WireCodec.escape(result.code)}\",\"message\":\"${WireCodec.escape(result.message)}\"}"
    }

    private fun buildSessionStatusJson(session: SessionPolicyState): String = buildString {
        append('{')
        append("\"protocol_version\":1,")
        append("\"connection_state\":\"").append(WireCodec.escape(bridge.connectionStateName())).append("\",")
        append("\"mode\":\"").append(session.mode.name.lowercase()).append("\",")
        append("\"clipboard_opt_in\":").append(session.clipboardOptIn).append(',')
        append("\"killed\":").append(session.killed).append(',')
        append("\"pairing_epoch\":").append(session.pairingEpoch).append(',')
        append("\"own_package\":\"").append(ProtectedTargetsPolicy.OWN_PACKAGE).append("\"")
        append('}')
    }

    private fun buildToolsListJson(): String {
        val items = TOOL_MAP.keys.sorted().joinToString(",") { name ->
            "{\"name\":\"$name\"}"
        }
        return "{\"tools\":[$items]}"
    }

    private fun serializeTreeCapped(snapshot: UiTreeSnapshot, maxBytes: Int): Pair<String, Boolean> {
        val raw = buildString {
            append('{')
            append("\"active_package\":\"").append(WireCodec.escape(snapshot.activePackageName)).append("\",")
            append("\"windows_inspected\":").append(snapshot.windowsInspected).append(',')
            append("\"total_nodes\":").append(snapshot.totalNodes).append(',')
            append("\"redacted_count\":").append(snapshot.redactedCount).append(',')
            append("\"root\":")
            if (snapshot.root == null) {
                append("null")
            } else {
                appendNodeJson(this, snapshot.root)
            }
            append('}')
        }
        return if (raw.toByteArray(Charsets.UTF_8).size > maxBytes) {
            val clipped = raw.take((maxBytes - 128).coerceAtLeast(128))
            "{\"active_package\":\"${WireCodec.escape(snapshot.activePackageName)}\",\"truncated\":true,\"partial\":\"${WireCodec.escape(clipped)}\"}" to true
        } else {
            raw to false
        }
    }

    private fun appendNodeJson(sb: StringBuilder, node: UiNodeSnapshot) {
        sb.append('{')
        sb.append("\"c\":\"").append(WireCodec.escape(node.className.substringAfterLast('.'))).append("\",")
        sb.append("\"b\":[").append(node.bounds.left).append(',').append(node.bounds.top).append(',')
            .append(node.bounds.right).append(',').append(node.bounds.bottom).append("]")
        node.text?.takeIf { it.isNotEmpty() }?.let {
            sb.append(",\"t\":\"").append(WireCodec.escape(it)).append("\"")
        }
        node.contentDescription?.takeIf { it.isNotEmpty() }?.let {
            sb.append(",\"d\":\"").append(WireCodec.escape(it)).append("\"")
        }
        node.hintText?.takeIf { it.isNotEmpty() }?.let {
            sb.append(",\"h\":\"").append(WireCodec.escape(it)).append("\"")
        }
        node.viewIdResourceName?.takeIf { it.isNotEmpty() }?.let {
            sb.append(",\"id\":\"").append(WireCodec.escape(it.substringAfterLast('/'))).append("\"")
        }
        if (node.isClickable) sb.append(",\"click\":true")
        if (node.isEditable) sb.append(",\"edit\":true")
        if (node.isPassword || node.wasRedacted) sb.append(",\"secret\":true")
        if (node.children.isNotEmpty()) {
            sb.append(",\"ch\":[")
            node.children.forEachIndexed { i, child ->
                if (i > 0) sb.append(',')
                appendNodeJson(sb, child)
            }
            sb.append(']')
        }
        sb.append('}')
    }

    private fun capJsonString(raw: String, maxBytes: Int): Pair<String, Boolean> {
        val bytes = raw.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return raw to false
        return raw.take((maxBytes - 128).coerceAtLeast(64)) to true
    }

    private fun capPlainText(raw: String, maxChars: Int): Pair<String, Boolean> =
        if (raw.length <= maxChars) raw to false
        else raw.take(maxChars) + " [TRUNCATED]" to true

    private fun collectTexts(node: UiNodeSnapshot): List<String> {
        val out = mutableListOf<String>()
        fun walk(n: UiNodeSnapshot) {
            if (!n.wasRedacted) {
                n.text?.takeIf { it.isNotBlank() }?.let { out.add(it) }
                n.contentDescription?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            }
            n.children.forEach { walk(it) }
        }
        walk(node)
        return out
    }

    private fun findFocusedNode(node: UiNodeSnapshot): UiNodeSnapshot? {
        if (node.isFocused) return node
        for (child in node.children) {
            val found = findFocusedNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findNodeAt(node: UiNodeSnapshot, x: Int, y: Int): UiNodeSnapshot? {
        var best: UiNodeSnapshot? = null
        var bestArea = Int.MAX_VALUE
        fun walk(n: UiNodeSnapshot) {
            val b = n.bounds
            if (x in b.left..b.right && y in b.top..b.bottom) {
                val area = (b.right - b.left).coerceAtLeast(1) * (b.bottom - b.top).coerceAtLeast(1)
                if (area <= bestArea) {
                    bestArea = area
                    best = n
                }
            }
            n.children.forEach { walk(it) }
        }
        walk(node)
        return best
    }

    private fun jsonRpcResult(id: String, resultJson: String): String =
        "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":$resultJson}"

    private fun jsonRpcError(id: String, rpcCode: Int, code: String, message: String): String =
        "{\"jsonrpc\":\"2.0\",\"id\":$id,\"error\":{\"code\":$rpcCode,\"data\":{\"code\":\"${WireCodec.escape(code)}\"},\"message\":\"${WireCodec.escape(message)}\"}}"

    private fun extractToolName(json: String): String? {
        val paramsIdx = json.indexOf("\"params\"")
        val slice = if (paramsIdx >= 0) json.substring(paramsIdx) else json
        return extractJsonString(slice, "name")
    }

    private fun extractArgsObject(json: String): String {
        val idx = json.indexOf("\"arguments\"")
        if (idx < 0) return "{}"
        val brace = json.indexOf('{', idx)
        if (brace < 0) return "{}"
        var depth = 0
        var inStr = false
        var escape = false
        for (i in brace until json.length) {
            val ch = json[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inStr) {
                escape = true
                continue
            }
            if (ch == '"') {
                inStr = !inStr
                continue
            }
            if (!inStr) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) return json.substring(brace, i + 1)
                }
            }
        }
        return "{}"
    }

    private fun extractJsonString(json: String, key: String): String? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val raw = regex.find(json)?.groupValues?.get(1) ?: return null
        return raw
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")
    }

    private fun extractJsonNumber(json: String, key: String): Double? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)")
        return regex.find(json)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    private fun extractJsonValue(json: String, key: String): String? {
        val strRegex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(\"(?:\\\\.|[^\"\\\\])*\"|\\d+|null)")
        return strRegex.find(json)?.groupValues?.get(1)
    }

    companion object {
        const val DEFAULT_MAX_RESPONSE_BYTES = 64 * 1024 // 64 KB cap for text payloads

        val TOOL_MAP: Map<String, ToolKind> = mapOf(
            "screen_read" to ToolKind.SCREEN_READ,
            "screen_shot" to ToolKind.SCREEN_SHOT,
            "tap" to ToolKind.TAP,
            "long_press" to ToolKind.LONG_PRESS,
            "swipe" to ToolKind.SWIPE,
            "scroll" to ToolKind.SCROLL,
            "type_text" to ToolKind.TYPE_TEXT,
            "key" to ToolKind.KEY,
            "open_app" to ToolKind.OPEN_APP,
            "list_apps" to ToolKind.LIST_APPS,
            "notifications_read" to ToolKind.NOTIFICATIONS_READ,
            "clipboard_read" to ToolKind.CLIPBOARD_READ,
            "session_status" to ToolKind.SESSION_STATUS,
            "kill" to ToolKind.KILL,
        )
    }
}
