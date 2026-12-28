package dev.hydra.soulofmuse

import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.safety.ActionPolicyEngine
import dev.hydra.soulofmuse.safety.ApprovalCategory
import dev.hydra.soulofmuse.safety.ApprovalGateManager
import dev.hydra.soulofmuse.safety.AuditLogStore
import dev.hydra.soulofmuse.safety.AuditOutcome
import dev.hydra.soulofmuse.safety.BlockedAppsPolicy
import dev.hydra.soulofmuse.safety.KillSwitchController
import dev.hydra.soulofmuse.safety.PolicyDecision
import dev.hydra.soulofmuse.safety.PolicyRequest
import dev.hydra.soulofmuse.safety.ProtectedTargetsPolicy
import dev.hydra.soulofmuse.safety.SessionMode
import dev.hydra.soulofmuse.safety.SessionPolicyState
import dev.hydra.soulofmuse.safety.ToolKind
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyEngineTest {

    private val engine = ActionPolicyEngine()
    private val defaultBlocked = BlockedAppsPolicy()

    @Test
    fun sessionOffDeniesReadsAndActionsButAllowsKillAndStatus() {
        val off = SessionPolicyState(mode = SessionMode.OFF)
        assertTrue(
            engine.evaluate(off, defaultBlocked, PolicyRequest(ToolKind.SCREEN_READ)) is PolicyDecision.Deny,
        )
        assertTrue(
            engine.evaluate(off, defaultBlocked, PolicyRequest(ToolKind.TAP)) is PolicyDecision.Deny,
        )
        assertEquals(
            PolicyDecision.Allow,
            engine.evaluate(off, defaultBlocked, PolicyRequest(ToolKind.SESSION_STATUS)),
        )
        assertEquals(
            PolicyDecision.Allow,
            engine.evaluate(off, defaultBlocked, PolicyRequest(ToolKind.KILL)),
        )
    }

    @Test
    fun viewOnlyAllowsReadsAndRefusesEveryActionTool() {
        val viewOnly = SessionPolicyState(mode = SessionMode.VIEW_ONLY)
        assertEquals(
            PolicyDecision.Allow,
            engine.evaluate(viewOnly, defaultBlocked, PolicyRequest(ToolKind.SCREEN_READ, "com.example.notes")),
        )
        assertEquals(
            PolicyDecision.Allow,
            engine.evaluate(viewOnly, defaultBlocked, PolicyRequest(ToolKind.LIST_APPS)),
        )
        val actionTools = listOf(
            ToolKind.TAP,
            ToolKind.LONG_PRESS,
            ToolKind.SWIPE,
            ToolKind.SCROLL,
            ToolKind.TYPE_TEXT,
            ToolKind.KEY,
            ToolKind.OPEN_APP,
        )
        for (tool in actionTools) {
            val res = engine.evaluate(
                viewOnly,
                defaultBlocked,
                PolicyRequest(tool, activePackage = "com.example.notes", targetPackage = "com.example.notes"),
            )
            assertTrue("Expected VIEW_ONLY_MODE deny for $tool", res is PolicyDecision.Deny && res.code == "VIEW_ONLY_MODE")
        }
    }

    @Test
    fun multiWindowBlockedAppFailsClosedForReadsScreenshotsAndActions() {
        val trusted = SessionPolicyState(mode = SessionMode.TRUSTED)
        val splitScreenWindows = listOf("com.example.notes", "com.phonepe.app")
        for (tool in listOf(ToolKind.SCREEN_READ, ToolKind.SCREEN_SHOT, ToolKind.TAP, ToolKind.TYPE_TEXT)) {
            val res = engine.evaluate(
                trusted,
                defaultBlocked,
                PolicyRequest(
                    tool = tool,
                    activePackage = "com.example.notes",
                    visibleWindowPackages = splitScreenWindows,
                ),
            )
            assertTrue(
                "Expected BLOCKED_APP_VISIBLE for $tool in split-screen",
                res is PolicyDecision.Deny && res.code == "BLOCKED_APP_VISIBLE",
            )
        }
        val openGpay = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.OPEN_APP, targetPackage = "com.google.android.apps.nbu.paisa.user"),
        )
        assertTrue(openGpay is PolicyDecision.Deny && openGpay.code == "BLOCKED_APP")
    }

    @Test
    fun unblockingBankingAppRequiresBiometricVerification() {
        val refused = defaultBlocked.withUnblocked("com.phonepe.app", biometricVerified = false)
        assertTrue(refused.isFailure)
        assertTrue(defaultBlocked.isBlocked("com.phonepe.app"))

        val allowed = defaultBlocked.withUnblocked("com.phonepe.app", biometricVerified = true)
        assertTrue(allowed.isSuccess)
        assertFalse(allowed.getOrThrow().isBlocked("com.phonepe.app"))

        // Custom non-banking app does not require biometric, but heuristic banking app does.
        val withCustom = defaultBlocked
            .withBlocked("com.example.notes")
            .withBlocked("com.acme.mybank")
        assertTrue(withCustom.withUnblocked("com.example.notes", biometricVerified = false).isSuccess)
        assertTrue(withCustom.withUnblocked("com.acme.mybank", biometricVerified = false).isFailure)
        assertTrue(withCustom.withUnblocked("com.acme.mybank", biometricVerified = true).isSuccess)
    }

    @Test
    fun immutableGuardRefusesOwnAppInstallerPermissionsAndSecuritySettings() {
        val trusted = SessionPolicyState(mode = SessionMode.TRUSTED)
        val ownUi = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = ProtectedTargetsPolicy.OWN_PACKAGE),
        )
        assertTrue(ownUi is PolicyDecision.Deny && ownUi.code == "PROTECTED_TARGET")

        val installer = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = "com.google.android.packageinstaller"),
        )
        assertTrue(installer is PolicyDecision.Deny && installer.code == "PROTECTED_TARGET")

        val permissionDialog = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = "com.google.android.permissioncontroller"),
        )
        assertTrue(permissionDialog is PolicyDecision.Deny && permissionDialog.code == "PROTECTED_TARGET")

        val accessibilitySettings = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(
                ToolKind.TAP,
                activePackage = "com.android.settings",
                visibleScreenTexts = listOf("Downloaded apps", "Accessibility", "Soul of Muse"),
            ),
        )
        assertTrue(accessibilitySettings is PolicyDecision.Deny && accessibilitySettings.code == "PROTECTED_TARGET")
    }

    @Test
    fun passwordOtpAndCardNumbersAreAlwaysRefusedEvenInTrustedMode() {
        val trusted = SessionPolicyState(mode = SessionMode.TRUSTED)
        val pwdNode = UiNodeSnapshot(
            className = "android.widget.EditText",
            isEditable = true,
            isPassword = true,
        )
        val resPwd = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(
                ToolKind.TYPE_TEXT,
                activePackage = "com.example.chat",
                targetNode = pwdNode,
                typedText = "myPassword123",
            ),
        )
        assertTrue(resPwd is PolicyDecision.Deny && resPwd.code == "PASSWORD_FIELD_REFUSED")

        val otpNode = UiNodeSnapshot(
            className = "android.widget.EditText",
            hintText = "Enter 6-digit OTP",
            isEditable = true,
        )
        val resOtp = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(
                ToolKind.TYPE_TEXT,
                activePackage = "com.example.chat",
                targetNode = otpNode,
                typedText = "918273",
            ),
        )
        assertTrue(resOtp is PolicyDecision.Deny && resOtp.code == "PASSWORD_FIELD_REFUSED")

        // Luhn-valid test card number (4111-1111-1111-1111) refused even in normal field.
        val resCard = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(
                ToolKind.TYPE_TEXT,
                activePackage = "com.example.shop",
                typedText = "4111 1111 1111 1111",
            ),
        )
        assertTrue(resCard is PolicyDecision.Deny && resCard.code == "CARD_NUMBER_REFUSED")
    }

    @Test
    fun criticalApprovalsStayNonRelaxableEvenInTrustedMode() {
        val approval = SessionPolicyState(mode = SessionMode.APPROVAL)
        val trusted = SessionPolicyState(mode = SessionMode.TRUSTED)

        val payBtn = UiNodeSnapshot(className = "android.widget.Button", text = "Pay ₹500 now", isClickable = true)
        val payInTrusted = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = "com.example.food", targetNode = payBtn),
        )
        assertTrue(
            payInTrusted is PolicyDecision.RequireApproval &&
                payInTrusted.category == ApprovalCategory.PAYMENT &&
                payInTrusted.nonRelaxable,
        )

        val installBtn = UiNodeSnapshot(className = "android.widget.Button", text = "Install", isClickable = true)
        val installInTrusted = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = "com.android.vending", targetNode = installBtn),
        )
        assertTrue(
            installInTrusted is PolicyDecision.RequireApproval &&
                installInTrusted.category == ApprovalCategory.APP_INSTALL &&
                installInTrusted.nonRelaxable,
        )

        // Sending a message requires approval in APPROVAL mode, relaxable in TRUSTED mode.
        val sendBtn = UiNodeSnapshot(className = "android.widget.Button", text = "Send", isClickable = true)
        val sendInApproval = engine.evaluate(
            approval,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = "com.example.chat", targetNode = sendBtn),
        )
        assertTrue(
            sendInApproval is PolicyDecision.RequireApproval &&
                sendInApproval.category == ApprovalCategory.SEND_MESSAGE &&
                !sendInApproval.nonRelaxable,
        )
        val sendInTrusted = engine.evaluate(
            trusted,
            defaultBlocked,
            PolicyRequest(ToolKind.TAP, activePackage = "com.example.chat", targetNode = sendBtn),
        )
        assertEquals(PolicyDecision.Allow, sendInTrusted)
    }

    @Test
    fun clipboardReadDefaultsOffAndResetsOnSessionEnd() {
        val withoutOptIn = SessionPolicyState(mode = SessionMode.TRUSTED, clipboardOptIn = false)
        val denied = engine.evaluate(withoutOptIn, defaultBlocked, PolicyRequest(ToolKind.CLIPBOARD_READ))
        assertTrue(denied is PolicyDecision.Deny && denied.code == "CLIPBOARD_DISABLED")

        val withOptIn = withoutOptIn.copy(clipboardOptIn = true)
        assertEquals(
            PolicyDecision.Allow,
            engine.evaluate(withOptIn, defaultBlocked, PolicyRequest(ToolKind.CLIPBOARD_READ)),
        )

        val reset = withOptIn.resetForSessionEnd()
        assertEquals(SessionMode.OFF, reset.mode)
        assertFalse(reset.clipboardOptIn)
    }

    @Test
    fun killSwitchCancelsPendingApprovalsRunsAllHooksAndLogsKilled() = runBlocking {
        val audit = AuditLogStore()
        val gate = ApprovalGateManager(defaultTimeoutMs = 5_000L)
        val kill = KillSwitchController(audit, gate)

        var hookRan = false
        kill.registerTeardownHook { throw RuntimeException("hook boom") }
        kill.registerTeardownHook { hookRan = true }

        val (pending, deferred) = gate.enqueue(
            tool = ToolKind.TAP,
            targetPackage = "com.example.food",
            category = ApprovalCategory.PAYMENT,
            reason = "Pay ₹100",
            nonRelaxable = true,
            detail = "tap Pay",
        )
        val decisionJob = async { gate.awaitDecision(pending, deferred) }

        kill.trigger("test_owner")

        assertFalse(decisionJob.await())
        assertTrue(kill.isKilled())
        assertTrue(hookRan)
        assertTrue(gate.pending.value.isEmpty())
        assertEquals(AuditOutcome.KILLED, audit.snapshot().last().outcome)
    }

    @Test
    fun auditLogRedactsSecretsAndEnforcesEntryAndByteCaps() {
        val log = AuditLogStore(maxEntries = 3, maxBytes = 250)
        log.record("type_text", "com.example.login", AuditOutcome.PASSWORD_REFUSED, "Hunter2SuperSecret")
        log.record("type_text", "com.example.shop", AuditOutcome.ALLOWED, "4111 1111 1111 1111")
        assertFalse(log.exportJsonLines().contains("Hunter2SuperSecret"))
        assertFalse(log.exportJsonLines().contains("4111 1111 1111 1111"))

        repeat(10) { i ->
            log.record("tap", "com.example.app$i", AuditOutcome.ALLOWED, "Tapped safe button #$i")
        }
        val rows = log.snapshot()
        assertTrue("Expected <= 3 rows, got ${rows.size}", rows.size <= 3)
        assertTrue("Expected <= 250 bytes, got ${log.sizeBytes()}", log.sizeBytes() <= 250)
    }
}
