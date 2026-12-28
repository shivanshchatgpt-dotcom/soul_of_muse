package dev.hydra.soulofmuse.tools

import android.content.ClipboardManager
import android.content.Context
import android.view.WindowManager
import dev.hydra.soulofmuse.accessibility.AccessibilityNodeMapper
import dev.hydra.soulofmuse.accessibility.ActionExecutor
import dev.hydra.soulofmuse.accessibility.ActionResult
import dev.hydra.soulofmuse.accessibility.AppLaunchEntry
import dev.hydra.soulofmuse.accessibility.MuseAccessibilityService
import dev.hydra.soulofmuse.model.UiTreeSnapshot
import dev.hydra.soulofmuse.network.SessionRuntime
import dev.hydra.soulofmuse.safety.SafetyRuntime

/**
 * Production Android implementation of [DeviceBridge] wiring all 14 MCP tools
 * to AccessibilityService, ActionExecutor, ScreenshotManager, NotificationBuffer,
 * and ClipboardManager (strictly gated behind SafetyRuntime policy checks).
 */
class AndroidDeviceBridge(
    private val context: Context,
) : DeviceBridge {

    override fun readUiTree(): UiTreeSnapshot? {
        val svc = MuseAccessibilityService.instance ?: return null
        return AccessibilityNodeMapper.captureSnapshot(svc)
    }

    override suspend fun takeScreenshot(): ScreenshotResult {
        val svc = MuseAccessibilityService.instance
            ?: return ScreenshotResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        return ScreenshotManager.capture(svc) {
            AccessibilityNodeMapper.captureSnapshot(svc).windowPackages
        }
    }

    override suspend fun tap(x: Float, y: Float): ActionResult {
        val svc = MuseAccessibilityService.instance
            ?: return ActionResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        return ActionExecutor.performTap(svc, x, y, preAuthorized = true)
    }

    override suspend fun longPress(x: Float, y: Float, durationMs: Long): ActionResult {
        val svc = MuseAccessibilityService.instance
            ?: return ActionResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        return ActionExecutor.performLongPress(svc, x, y, durationMs, preAuthorized = true)
    }

    override suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): ActionResult {
        val svc = MuseAccessibilityService.instance
            ?: return ActionResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        return ActionExecutor.performSwipe(svc, startX, startY, endX, endY, durationMs, preAuthorized = true)
    }

    override suspend fun scroll(direction: String): ActionResult {
        val svc = MuseAccessibilityService.instance
            ?: return ActionResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        val (w, h) = displaySize()
        return ActionExecutor.performScroll(svc, direction, w, h, preAuthorized = true)
    }

    override suspend fun typeText(text: String, targetHint: String?): ActionResult {
        val svc = MuseAccessibilityService.instance
            ?: return ActionResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        return ActionExecutor.performTypeText(svc, text, targetHint, preAuthorized = true)
    }

    override suspend fun key(keyName: String): ActionResult {
        val svc = MuseAccessibilityService.instance
            ?: return ActionResult(false, "ACCESSIBILITY_OFF", "Accessibility service is not enabled.")
        return ActionExecutor.performKey(svc, keyName, preAuthorized = true)
    }

    override suspend fun openApp(packageName: String): ActionResult =
        ActionExecutor.openApp(context, MuseAccessibilityService.instance, packageName, preAuthorized = true)

    override fun listApps(): List<AppLaunchEntry> = ActionExecutor.listLaunchableApps(context)

    override fun readNotifications(): List<NotificationEntry> =
        NotificationBuffer.snapshotFiltered { pkg -> SafetyRuntime.blockedApps.value.isBlocked(pkg) }

    override fun readClipboard(): String? {
        if (!SafetyRuntime.session.value.clipboardOptIn) return null
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val item = cm.primaryClip?.getItemAt(0) ?: return null
        return item.coerceToText(context)?.toString()
    }

    override fun connectionStateName(): String =
        SessionRuntime.relayManager.connectionState.value.name

    override fun triggerKill(source: String) {
        SafetyRuntime.triggerKill(source)
    }

    private fun displaySize(): Pair<Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = wm.currentWindowMetrics.bounds
        return bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
    }

    companion object {
        fun createDispatcher(context: Context): ToolDispatcher = ToolDispatcher(
            bridge = AndroidDeviceBridge(context.applicationContext),
            policyEngine = SafetyRuntime.policyEngine,
            sessionProvider = { SafetyRuntime.session.value },
            blockedAppsProvider = { SafetyRuntime.blockedApps.value },
            approvalGate = SafetyRuntime.approvalGate,
            auditLog = SafetyRuntime.auditLog,
        )
    }
}
