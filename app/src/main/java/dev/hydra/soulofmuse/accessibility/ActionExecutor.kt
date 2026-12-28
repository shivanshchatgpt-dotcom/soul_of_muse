package dev.hydra.soulofmuse.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import dev.hydra.soulofmuse.model.UiBounds
import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.safety.AuditOutcome
import dev.hydra.soulofmuse.safety.PolicyDecision
import dev.hydra.soulofmuse.safety.PolicyRequest
import dev.hydra.soulofmuse.safety.SafetyRuntime
import dev.hydra.soulofmuse.safety.ToolKind
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

data class ActionResult(
    val ok: Boolean,
    val code: String,
    val message: String,
)

data class AppLaunchEntry(
    val packageName: String,
    val label: String,
)

/**
 * Executes Accessibility actions ONLY after deterministic clearance from
 * [SafetyRuntime.policyEngine] (and owner tap-to-approve when required).
 */
object ActionExecutor {

    suspend fun performTap(
        service: AccessibilityService,
        x: Float,
        y: Float,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult = performGesturePoint(
        service = service,
        tool = ToolKind.TAP,
        x = x,
        y = y,
        durationMs = 80L,
        bypassOwnAppForLocalSelfTest = bypassOwnAppForLocalSelfTest,
        preAuthorized = preAuthorized,
    )

    suspend fun performLongPress(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long = 650L,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult = performGesturePoint(
        service = service,
        tool = ToolKind.LONG_PRESS,
        x = x,
        y = y,
        durationMs = durationMs.coerceIn(450L, 2_000L),
        bypassOwnAppForLocalSelfTest = bypassOwnAppForLocalSelfTest,
        preAuthorized = preAuthorized,
    )

    suspend fun performSwipe(
        service: AccessibilityService,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult {
        if (SafetyRuntime.killSwitch.isKilled()) return ActionResult(false, "KILLED", "Session was killed.")
        val ctx = captureContext(service)
        if (!preAuthorized) {
            val request = PolicyRequest(
                tool = ToolKind.SWIPE,
                activePackage = ctx.activePackage,
                visibleWindowPackages = ctx.windowPackages,
                visibleScreenTexts = ctx.visibleTexts,
                bypassOwnAppGuardForLocalSelfTest = bypassOwnAppForLocalSelfTest,
            )
            val gate = authorize(request, "swipe (${startX.toInt()},${startY.toInt()})->(${endX.toInt()},${endY.toInt()})")
            if (gate != null) return gate
        }

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val dispatched = dispatchStroke(service, path, durationMs.coerceIn(100L, 1_500L))
        return if (dispatched) {
            SafetyRuntime.recordAudit("swipe", ctx.activePackage, AuditOutcome.ALLOWED, "Swipe gesture dispatched")
            ActionResult(true, "OK", "Swipe executed.")
        } else {
            SafetyRuntime.recordAudit("swipe", ctx.activePackage, AuditOutcome.ERROR, "Swipe gesture failed")
            ActionResult(false, "GESTURE_FAILED", "Swipe gesture was cancelled or unsupported.")
        }
    }

    suspend fun performScroll(
        service: AccessibilityService,
        direction: String,
        screenWidth: Int,
        screenHeight: Int,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult {
        if (SafetyRuntime.killSwitch.isKilled()) return ActionResult(false, "KILLED", "Session was killed.")
        val midX = screenWidth / 2f
        val (sx, sy, ex, ey) = when (direction.lowercase()) {
            "down" -> listOf(midX, screenHeight * 0.72f, midX, screenHeight * 0.28f)
            "up" -> listOf(midX, screenHeight * 0.28f, midX, screenHeight * 0.72f)
            "left" -> listOf(screenWidth * 0.80f, screenHeight * 0.50f, screenWidth * 0.20f, screenHeight * 0.50f)
            "right" -> listOf(screenWidth * 0.20f, screenHeight * 0.50f, screenWidth * 0.80f, screenHeight * 0.50f)
            else -> return ActionResult(false, "INVALID_DIRECTION", "Direction must be up, down, left, or right.")
        }
        val ctx = captureContext(service)
        if (!preAuthorized) {
            val request = PolicyRequest(
                tool = ToolKind.SCROLL,
                activePackage = ctx.activePackage,
                visibleWindowPackages = ctx.windowPackages,
                visibleScreenTexts = ctx.visibleTexts,
                bypassOwnAppGuardForLocalSelfTest = bypassOwnAppForLocalSelfTest,
            )
            val gate = authorize(request, "scroll $direction")
            if (gate != null) return gate
        }

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val dispatched = dispatchStroke(service, path, 280L)
        return if (dispatched) {
            SafetyRuntime.recordAudit("scroll", ctx.activePackage, AuditOutcome.ALLOWED, "Scrolled $direction")
            ActionResult(true, "OK", "Scrolled $direction.")
        } else {
            SafetyRuntime.recordAudit("scroll", ctx.activePackage, AuditOutcome.ERROR, "Scroll gesture failed")
            ActionResult(false, "GESTURE_FAILED", "Scroll gesture failed.")
        }
    }

    suspend fun performTypeText(
        service: AccessibilityService,
        text: String,
        targetHint: String? = null,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult {
        if (SafetyRuntime.killSwitch.isKilled()) return ActionResult(false, "KILLED", "Session was killed.")
        val ctx = captureContext(service)
        val focusedNode = try {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: RuntimeException) {
            null
        }
        try {
            val focusedSnapshot = focusedNode?.let { toSnapshot(it) }
            // Defense-in-depth: ALWAYS refuse password/OTP/PIN/card input even if preAuthorized.
            val isPasswordTarget = focusedSnapshot?.isPassword == true ||
                UiTreeSanitizer.isSensitiveInput(
                    isPassword = focusedSnapshot?.isPassword == true,
                    isEditable = true,
                    inputType = focusedSnapshot?.inputType ?: 0,
                    viewIdResourceName = focusedSnapshot?.viewIdResourceName,
                    hintText = focusedSnapshot?.hintText ?: targetHint,
                    contentDescription = focusedSnapshot?.contentDescription,
                )
            if (isPasswordTarget) {
                SafetyRuntime.recordAudit(
                    "type_text",
                    ctx.activePackage,
                    AuditOutcome.PASSWORD_REFUSED,
                    "Refused secret field input",
                    isSensitiveText = true,
                )
                return ActionResult(false, "PASSWORD_FIELD_REFUSED", "Refused: never type into password, OTP, PIN, CVV, or secret fields.")
            }
            if (!preAuthorized) {
                val request = PolicyRequest(
                    tool = ToolKind.TYPE_TEXT,
                    activePackage = ctx.activePackage,
                    visibleWindowPackages = ctx.windowPackages,
                    targetNode = focusedSnapshot,
                    targetTextHint = targetHint,
                    typedText = text,
                    visibleScreenTexts = ctx.visibleTexts,
                    bypassOwnAppGuardForLocalSelfTest = bypassOwnAppForLocalSelfTest,
                )
                val gate = authorize(request, "type_text (${text.length} chars) into ${ctx.activePackage}")
                if (gate != null) return gate
            }

            if (focusedNode == null) {
                return ActionResult(false, "NO_FOCUSED_INPUT", "Tap a non-password text field first.")
            }

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            return if (ok) {
                SafetyRuntime.recordAudit(
                    "type_text",
                    ctx.activePackage,
                    AuditOutcome.ALLOWED,
                    "Typed ${text.length} char(s)",
                )
                ActionResult(true, "OK", "Text entered (${text.length} chars).")
            } else {
                SafetyRuntime.recordAudit(
                    "type_text",
                    ctx.activePackage,
                    AuditOutcome.ERROR,
                    "ACTION_SET_TEXT returned false",
                )
                ActionResult(false, "TYPE_FAILED", "Field did not accept text input.")
            }
        } finally {
            if (focusedNode != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                focusedNode.recycle()
            }
        }
    }

    suspend fun performKey(
        service: AccessibilityService,
        key: String,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult {
        if (SafetyRuntime.killSwitch.isKilled()) return ActionResult(false, "KILLED", "Session was killed.")
        val ctx = captureContext(service)
        val normalized = key.lowercase().trim()
        if (!preAuthorized) {
            val request = PolicyRequest(
                tool = ToolKind.KEY,
                activePackage = ctx.activePackage,
                visibleWindowPackages = ctx.windowPackages,
                targetTextHint = normalized,
                visibleScreenTexts = ctx.visibleTexts,
                bypassOwnAppGuardForLocalSelfTest = bypassOwnAppForLocalSelfTest,
            )
            val gate = authorize(request, "key $normalized")
            if (gate != null) return gate
        }

        val globalAction = when (normalized) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            else -> return ActionResult(false, "INVALID_KEY", "Supported keys: back, home, recents.")
        }
        val ok = service.performGlobalAction(globalAction)
        return if (ok) {
            SafetyRuntime.recordAudit("key", ctx.activePackage, AuditOutcome.ALLOWED, "Global key: $normalized")
            ActionResult(true, "OK", "Pressed $normalized.")
        } else {
            ActionResult(false, "KEY_FAILED", "Could not perform key '$normalized'.")
        }
    }

    suspend fun openApp(
        context: Context,
        service: AccessibilityService?,
        packageName: String,
        bypassOwnAppForLocalSelfTest: Boolean = false,
        preAuthorized: Boolean = false,
    ): ActionResult {
        if (SafetyRuntime.killSwitch.isKilled()) return ActionResult(false, "KILLED", "Session was killed.")
        val ctx = service?.let { captureContext(it) } ?: VisibleContext("", emptyList(), emptyList())
        if (!preAuthorized) {
            val request = PolicyRequest(
                tool = ToolKind.OPEN_APP,
                activePackage = ctx.activePackage,
                visibleWindowPackages = ctx.windowPackages,
                targetPackage = packageName,
                bypassOwnAppGuardForLocalSelfTest = bypassOwnAppForLocalSelfTest,
            )
            val gate = authorize(request, "open_app $packageName")
            if (gate != null) return gate
        } else if (SafetyRuntime.blockedApps.value.isBlocked(packageName)) {
            return ActionResult(false, "BLOCKED_APP", "Refused: '$packageName' is blocked.")
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return ActionResult(false, "APP_NOT_FOUND", "No launchable activity for $packageName.")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        SafetyRuntime.recordAudit("open_app", packageName, AuditOutcome.ALLOWED, "Opened $packageName")
        return ActionResult(true, "OK", "Opened $packageName.")
    }

    fun listLaunchableApps(context: Context): List<AppLaunchEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val blocked = SafetyRuntime.blockedApps.value
        return resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (blocked.isBlocked(pkg)) return@mapNotNull null
                val label = info.loadLabel(pm).toString().ifBlank { pkg }
                AppLaunchEntry(packageName = pkg, label = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private suspend fun performGesturePoint(
        service: AccessibilityService,
        tool: ToolKind,
        x: Float,
        y: Float,
        durationMs: Long,
        bypassOwnAppForLocalSelfTest: Boolean,
        preAuthorized: Boolean,
    ): ActionResult {
        if (SafetyRuntime.killSwitch.isKilled()) {
            return ActionResult(false, "KILLED", "Session was killed.")
        }
        val ctx = captureContext(service)
        if (!preAuthorized) {
            val targetNode = findNodeAt(service, x.toInt(), y.toInt())
            val request = PolicyRequest(
                tool = tool,
                activePackage = ctx.activePackage,
                visibleWindowPackages = ctx.windowPackages,
                targetNode = targetNode,
                visibleScreenTexts = ctx.visibleTexts,
                bypassOwnAppGuardForLocalSelfTest = bypassOwnAppForLocalSelfTest,
            )
            val gate = authorize(request, "${tool.name.lowercase()} (${x.toInt()},${y.toInt()})")
            if (gate != null) return gate
        }

        val path = Path().apply { moveTo(x, y) }
        val ok = dispatchStroke(service, path, durationMs)
        return if (ok) {
            SafetyRuntime.recordAudit(
                tool.name.lowercase(),
                ctx.activePackage,
                AuditOutcome.ALLOWED,
                "${tool.name.lowercase()} at (${x.toInt()},${y.toInt()})",
            )
            ActionResult(true, "OK", "${tool.name.lowercase()} dispatched.")
        } else {
            ActionResult(false, "GESTURE_FAILED", "Gesture failed or cancelled.")
        }
    }

    private suspend fun authorize(
        request: PolicyRequest,
        detail: String,
        isSensitiveText: Boolean = false,
    ): ActionResult? {
        val decision = SafetyRuntime.policyEngine.evaluate(
            session = SafetyRuntime.session.value,
            blockedApps = SafetyRuntime.blockedApps.value,
            request = request,
        )
        return when (decision) {
            PolicyDecision.Allow -> null
            is PolicyDecision.Deny -> {
                val outcome = when (decision.code) {
                    "BLOCKED_APP_VISIBLE", "BLOCKED_APP" -> AuditOutcome.BLOCKED_APP
                    "PASSWORD_FIELD_REFUSED", "SECRET_FIELD_REFUSED", "CARD_NUMBER_REFUSED" ->
                        AuditOutcome.PASSWORD_REFUSED
                    "VIEW_ONLY_MODE" -> AuditOutcome.VIEW_ONLY_REFUSED
                    else -> AuditOutcome.DENIED
                }
                SafetyRuntime.recordAudit(
                    tool = request.tool.name.lowercase(),
                    targetPackage = request.targetPackage ?: request.activePackage,
                    outcome = outcome,
                    summary = decision.reason,
                    isSensitiveText = isSensitiveText || outcome == AuditOutcome.PASSWORD_REFUSED,
                )
                ActionResult(false, decision.code, decision.reason)
            }

            is PolicyDecision.RequireApproval -> {
                val (pending, deferred) = SafetyRuntime.approvalGate.enqueue(
                    tool = request.tool,
                    targetPackage = request.targetPackage ?: request.activePackage,
                    category = decision.category,
                    reason = decision.reason,
                    nonRelaxable = decision.nonRelaxable,
                    detail = detail,
                )
                val approved = SafetyRuntime.approvalGate.awaitDecision(pending, deferred)
                if (approved) {
                    SafetyRuntime.recordAudit(
                        tool = request.tool.name.lowercase(),
                        targetPackage = request.targetPackage ?: request.activePackage,
                        outcome = AuditOutcome.APPROVED,
                        summary = "Owner approved: $detail",
                    )
                    null
                } else {
                    SafetyRuntime.recordAudit(
                        tool = request.tool.name.lowercase(),
                        targetPackage = request.targetPackage ?: request.activePackage,
                        outcome = AuditOutcome.DENIED,
                        summary = "Owner denied or timed out: $detail",
                    )
                    ActionResult(false, "APPROVAL_DENIED", "Owner denied or did not approve in time.")
                }
            }
        }
    }

    private suspend fun dispatchStroke(
        service: AccessibilityService,
        path: Path,
        durationMs: Long,
    ): Boolean = suspendCancellableCoroutine { cont ->
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        val accepted = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null,
        )
        if (!accepted && cont.isActive) {
            cont.resume(false)
        }
    }

    private fun captureContext(service: AccessibilityService): VisibleContext {
        val snapshot = AccessibilityNodeMapper.captureSnapshot(service)
        val texts = mutableListOf<String>()
        fun collect(node: UiNodeSnapshot?) {
            if (node == null) return
            node.text?.takeIf { it.isNotBlank() && !node.wasRedacted }?.let { texts.add(it) }
            node.contentDescription?.takeIf { it.isNotBlank() && !node.wasRedacted }?.let { texts.add(it) }
            node.children.forEach { collect(it) }
        }
        collect(snapshot.root)
        return VisibleContext(
            activePackage = snapshot.activePackageName,
            windowPackages = snapshot.windowPackages,
            visibleTexts = texts,
        )
    }

    private fun findNodeAt(service: AccessibilityService, x: Int, y: Int): UiNodeSnapshot? {
        val snapshot = AccessibilityNodeMapper.captureSnapshot(service)
        var best: UiNodeSnapshot? = null
        var bestArea = Int.MAX_VALUE
        fun walk(node: UiNodeSnapshot?) {
            if (node == null) return
            val b = node.bounds
            if (x in b.left..b.right && y in b.top..b.bottom) {
                val area = (b.right - b.left).coerceAtLeast(1) * (b.bottom - b.top).coerceAtLeast(1)
                if (area <= bestArea) {
                    bestArea = area
                    best = node
                }
            }
            node.children.forEach { walk(it) }
        }
        walk(snapshot.root)
        return best
    }

    private fun toSnapshot(node: AccessibilityNodeInfo): UiNodeSnapshot {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return UiNodeSnapshot(
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            viewIdResourceName = node.viewIdResourceName,
            hintText = node.hintText?.toString(),
            bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom),
            isClickable = node.isClickable,
            isLongClickable = node.isLongClickable,
            isScrollable = node.isScrollable,
            isEditable = node.isEditable,
            isPassword = node.isPassword,
            isEnabled = node.isEnabled,
            isFocused = node.isFocused,
            isVisibleToUser = node.isVisibleToUser,
            inputType = node.inputType,
        )
    }

    private data class VisibleContext(
        val activePackage: String,
        val windowPackages: List<String>,
        val visibleTexts: List<String>,
    )
}
