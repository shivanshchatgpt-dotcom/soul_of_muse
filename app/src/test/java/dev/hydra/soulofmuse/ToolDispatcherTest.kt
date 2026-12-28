package dev.hydra.soulofmuse

import dev.hydra.soulofmuse.accessibility.ActionResult
import dev.hydra.soulofmuse.accessibility.AppLaunchEntry
import dev.hydra.soulofmuse.model.UiBounds
import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.model.UiTreeSnapshot
import dev.hydra.soulofmuse.safety.ActionPolicyEngine
import dev.hydra.soulofmuse.safety.ApprovalGateManager
import dev.hydra.soulofmuse.safety.AuditLogStore
import dev.hydra.soulofmuse.safety.BlockedAppsPolicy
import dev.hydra.soulofmuse.safety.SessionMode
import dev.hydra.soulofmuse.safety.SessionPolicyState
import dev.hydra.soulofmuse.tools.DeviceBridge
import dev.hydra.soulofmuse.tools.NotificationBuffer
import dev.hydra.soulofmuse.tools.NotificationEntry
import dev.hydra.soulofmuse.tools.RateLimiter
import dev.hydra.soulofmuse.tools.ScreenshotResult
import dev.hydra.soulofmuse.tools.ToolDispatcher
import dev.hydra.soulofmuse.tools.UntrustedEnvelope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDispatcherTest {

    private class FakeDeviceBridge(
        var snapshot: UiTreeSnapshot? = defaultSnapshot(),
        var notifications: List<NotificationEntry> = emptyList(),
        var apps: List<AppLaunchEntry> = emptyList(),
        var clipboardText: String = "copied hello",
    ) : DeviceBridge {
        var killed = false
        val executed = mutableListOf<String>()

        override fun readUiTree(): UiTreeSnapshot? = snapshot
        override suspend fun takeScreenshot(): ScreenshotResult = ScreenshotResult(
            ok = true,
            base64Data = "ZmFrZQ==",
            width = 360,
            height = 720,
            originalWidth = 1080,
            originalHeight = 2160,
            byteSize = 4,
        )

        override suspend fun tap(x: Float, y: Float): ActionResult {
            executed.add("tap($x,$y)")
            return ActionResult(true, "OK", "tapped")
        }

        override suspend fun longPress(x: Float, y: Float, durationMs: Long): ActionResult {
            executed.add("long_press($x,$y,$durationMs)")
            return ActionResult(true, "OK", "long pressed")
        }

        override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): ActionResult {
            executed.add("swipe")
            return ActionResult(true, "OK", "swiped")
        }

        override suspend fun scroll(direction: String): ActionResult {
            executed.add("scroll($direction)")
            return ActionResult(true, "OK", "scrolled")
        }

        override suspend fun typeText(text: String, targetHint: String?): ActionResult {
            executed.add("type($text)")
            return ActionResult(true, "OK", "typed")
        }

        override suspend fun key(keyName: String): ActionResult {
            executed.add("key($keyName)")
            return ActionResult(true, "OK", "key")
        }

        override suspend fun openApp(packageName: String): ActionResult {
            executed.add("open($packageName)")
            return ActionResult(true, "OK", "opened")
        }

        override fun listApps(): List<AppLaunchEntry> = apps
        override fun readNotifications(): List<NotificationEntry> = notifications
        override fun readClipboard(): String? = clipboardText
        override fun connectionStateName(): String = "CONNECTED"
        override fun triggerKill(source: String) {
            killed = true
            executed.add("kill($source)")
        }
    }

    private fun makeDispatcher(
        bridge: FakeDeviceBridge,
        mode: SessionMode = SessionMode.APPROVAL,
        clipboardOptIn: Boolean = false,
        clockMs: () -> Long = { 10_000L },
        maxResponseBytes: Int = 64 * 1024,
    ): Pair<ToolDispatcher, ApprovalGateManager> {
        val gate = ApprovalGateManager(defaultTimeoutMs = 2_000L)
        val state = SessionPolicyState(mode = mode, clipboardOptIn = clipboardOptIn)
        val dispatcher = ToolDispatcher(
            bridge = bridge,
            policyEngine = ActionPolicyEngine(),
            sessionProvider = { state },
            blockedAppsProvider = { BlockedAppsPolicy() },
            approvalGate = gate,
            auditLog = AuditLogStore(),
            rateLimiter = RateLimiter(clockMs),
            maxResponseBytes = maxResponseBytes,
        )
        return dispatcher to gate
    }

    private fun call(id: Int, name: String, argsJson: String = "{}"): String =
        """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$argsJson}}"""

    @Test
    fun all14ToolsAreListedAndHappyPathsWorkWithUntrustedEnvelope() = runBlocking {
        val bridge = FakeDeviceBridge(
            apps = listOf(
                AppLaunchEntry("com.example.notes", "Notes"),
                AppLaunchEntry("com.phonepe.app", "PhonePe"),
            ),
            notifications = listOf(
                NotificationEntry("com.example.chat", "Alice", "Hi there", 1L),
                NotificationEntry("com.google.android.apps.nbu.paisa.user", "GPay", "OTP 1234", 2L),
            ),
        )
        var clock = 1_000L
        val (dispatcher, _) = makeDispatcher(bridge, mode = SessionMode.TRUSTED, clipboardOptIn = true, clockMs = { clock })

        val listResp = dispatcher.dispatch("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        for (toolName in ToolDispatcher.TOOL_MAP.keys) {
            assertTrue("Missing tool $toolName", listResp.contains("\"$toolName\""))
        }

        val screen = dispatcher.dispatch(call(2, "screen_read"))
        assertTrue(screen.contains(UntrustedEnvelope.TRUST_LEVEL))
        assertTrue(screen.contains("com.example.notes"))

        val shot = dispatcher.dispatch(call(3, "screen_shot"))
        assertTrue(shot.contains(UntrustedEnvelope.TRUST_LEVEL))
        assertTrue(shot.contains("\"base64\":\"ZmFrZQ==\""))

        val apps = dispatcher.dispatch(call(4, "list_apps"))
        assertTrue(apps.contains("com.example.notes"))
        assertFalse("Blocked app must be hidden from list_apps", apps.contains("com.phonepe.app"))

        val notes = dispatcher.dispatch(call(5, "notifications_read"))
        assertTrue(notes.contains(UntrustedEnvelope.TRUST_LEVEL))
        assertTrue(notes.contains("Alice"))
        assertFalse("Blocked app notification must be hidden", notes.contains("OTP 1234"))

        val clip = dispatcher.dispatch(call(6, "clipboard_read"))
        assertTrue(clip.contains(UntrustedEnvelope.TRUST_LEVEL))
        assertTrue(clip.contains("copied hello"))

        assertTrue(dispatcher.dispatch(call(7, "tap", """{"x":10,"y":10}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(8, "long_press", """{"x":10,"y":10,"duration_ms":700}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(9, "swipe", """{"start_x":1,"start_y":2,"end_x":3,"end_y":4}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(10, "scroll", """{"direction":"down"}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(11, "type_text", """{"text":"hello"}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(12, "key", """{"key":"back"}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(13, "open_app", """{"package_name":"com.example.notes"}""")).contains("\"ok\":true"))
        assertTrue(dispatcher.dispatch(call(14, "session_status")).contains("\"protocol_version\":1"))
        assertTrue(dispatcher.dispatch(call(15, "kill")).contains("\"killed\""))
        assertTrue(bridge.killed)
    }

    @Test
    fun refusalPathsCoverBlockedAppPasswordViewOnlyClipboardAndApprovalGate() = runBlocking {
        val bridge = FakeDeviceBridge(
            snapshot = UiTreeSnapshot(
                capturedAtEpochMs = 1L,
                activePackageName = "com.example.shop",
                windowPackages = listOf("com.example.shop"),
                root = UiNodeSnapshot(
                    className = "android.widget.LinearLayout",
                    children = listOf(
                        UiNodeSnapshot(
                            className = "android.widget.Button",
                            text = "Pay ₹999",
                            bounds = UiBounds(0, 0, 100, 100),
                            isClickable = true,
                        ),
                        UiNodeSnapshot(
                            className = "android.widget.EditText",
                            isEditable = true,
                            isPassword = true,
                            isFocused = true,
                            bounds = UiBounds(0, 120, 100, 200),
                        ),
                    ),
                ),
                totalNodes = 3,
                redactedCount = 0,
                truncated = false,
                windowsInspected = 1,
            ),
        )

        // Clipboard OFF refused even in TRUSTED mode.
        val (trustedNoClip, _) = makeDispatcher(bridge, mode = SessionMode.TRUSTED, clipboardOptIn = false)
        assertTrue(trustedNoClip.dispatch(call(1, "clipboard_read")).contains("CLIPBOARD_DISABLED"))

        // Password typing refused even in TRUSTED mode.
        assertTrue(trustedNoClip.dispatch(call(2, "type_text", """{"text":"secretPass"}""")).contains("PASSWORD_FIELD_REFUSED"))

        // Open blocked app refused.
        assertTrue(trustedNoClip.dispatch(call(3, "open_app", """{"package_name":"com.phonepe.app"}""")).contains("BLOCKED_APP"))

        // Non-relaxable payment button hits approval gate even in TRUSTED mode -> deny returns APPROVAL_DENIED.
        val (dispWithGate, gate) = makeDispatcher(bridge, mode = SessionMode.TRUSTED)
        val payJob = async { dispWithGate.dispatch(call(4, "tap", """{"x":50,"y":50}""")) }
        delay(50)
        val pending = gate.pending.value.single()
        gate.decide(pending.id, false)
        assertTrue(payJob.await().contains("APPROVAL_DENIED"))
        assertTrue(bridge.executed.isEmpty())

        // View-only refuses tap.
        val (viewOnly, _) = makeDispatcher(bridge, mode = SessionMode.VIEW_ONLY)
        assertTrue(viewOnly.dispatch(call(5, "tap", """{"x":10,"y":10}""")).contains("VIEW_ONLY_MODE"))
    }

    @Test
    fun rateLimiterCapsScreenshotsAt1FpsAndOversizedResponsesCarryTruncationMarker() = runBlocking {
        var now = 5_000L
        val bridge = FakeDeviceBridge(
            snapshot = UiTreeSnapshot(
                capturedAtEpochMs = 1L,
                activePackageName = "com.example.big",
                windowPackages = listOf("com.example.big"),
                root = UiNodeSnapshot(
                    className = "android.widget.TextView",
                    text = "A".repeat(2_000),
                ),
                totalNodes = 1,
                redactedCount = 0,
                truncated = false,
                windowsInspected = 1,
            ),
        )
        val (dispatcher, _) = makeDispatcher(
            bridge,
            mode = SessionMode.VIEW_ONLY,
            clockMs = { now },
            maxResponseBytes = 400,
        )

        val firstShot = dispatcher.dispatch(call(1, "screen_shot"))
        assertTrue(firstShot.contains("\"base64\""))
        val secondShotSameSecond = dispatcher.dispatch(call(2, "screen_shot"))
        assertTrue(secondShotSameSecond.contains("RATE_LIMITED"))

        now += 1_100L
        assertTrue(dispatcher.dispatch(call(3, "screen_shot")).contains("\"base64\""))

        val truncatedRead = dispatcher.dispatch(call(4, "screen_read"))
        assertTrue("Expected truncated marker in oversized screen_read", truncatedRead.contains("\"truncated\":true"))

        // Notification buffer also filters blocked packages.
        NotificationBuffer.clear()
        NotificationBuffer.add(NotificationEntry("com.phonepe.app", "Bank", "UPI alert", 1L))
        NotificationBuffer.add(NotificationEntry("com.example.chat", "Bob", "Dinner?", 2L))
        val filtered = NotificationBuffer.snapshotFiltered { BlockedAppsPolicy().isBlocked(it) }
        assertEquals(1, filtered.size)
        assertEquals("com.example.chat", filtered.single().packageName)
        NotificationBuffer.clear()
    }

    companion object {
        private fun defaultSnapshot(): UiTreeSnapshot = UiTreeSnapshot(
            capturedAtEpochMs = 1L,
            activePackageName = "com.example.notes",
            windowPackages = listOf("com.example.notes"),
            root = UiNodeSnapshot(
                className = "android.widget.TextView",
                text = "Safe Note",
                bounds = UiBounds(0, 0, 200, 200),
            ),
            totalNodes = 1,
            redactedCount = 0,
            truncated = false,
            windowsInspected = 1,
        )
    }
}
