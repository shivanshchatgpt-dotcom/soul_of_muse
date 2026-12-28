package dev.hydra.soulofmuse.safety

import dev.hydra.soulofmuse.accessibility.UiTreeSanitizer
import dev.hydra.soulofmuse.model.UiNodeSnapshot

enum class ApprovalCategory(val nonRelaxable: Boolean) {
    PAYMENT(nonRelaxable = true),
    SECURITY_SETTINGS(nonRelaxable = true),
    APP_INSTALL(nonRelaxable = true),
    OWN_APP(nonRelaxable = true),
    SEND_MESSAGE(nonRelaxable = false),
    POST_CONTENT(nonRelaxable = false),
    DELETE_ITEM(nonRelaxable = false),
    GENERAL_ACTION(nonRelaxable = false),
}

enum class ToolKind {
    SCREEN_READ,
    SCREEN_SHOT,
    LIST_APPS,
    NOTIFICATIONS_READ,
    CLIPBOARD_READ,
    SESSION_STATUS,
    KILL,
    TAP,
    LONG_PRESS,
    SWIPE,
    SCROLL,
    TYPE_TEXT,
    KEY,
    OPEN_APP,
    ;

    val isAction: Boolean
        get() = when (this) {
            TAP, LONG_PRESS, SWIPE, SCROLL, TYPE_TEXT, KEY, OPEN_APP -> true
            SCREEN_READ, SCREEN_SHOT, LIST_APPS, NOTIFICATIONS_READ,
            CLIPBOARD_READ, SESSION_STATUS, KILL,
            -> false
        }
}

data class PolicyRequest(
    val tool: ToolKind,
    val activePackage: String = "",
    val visibleWindowPackages: List<String> = emptyList(),
    val targetPackage: String? = null,
    val targetNode: UiNodeSnapshot? = null,
    val targetTextHint: String? = null,
    val typedText: String? = null,
    val visibleScreenTexts: List<String> = emptyList(),
    val bypassOwnAppGuardForLocalSelfTest: Boolean = false,
)

sealed class PolicyDecision {
    data object Allow : PolicyDecision()

    data class RequireApproval(
        val category: ApprovalCategory,
        val reason: String,
        val nonRelaxable: Boolean,
    ) : PolicyDecision()

    data class Deny(
        val code: String,
        val reason: String,
    ) : PolicyDecision()
}

/**
 * Deterministic in-app Safety Engine enforcing Hard Rules 2, 3, 5, 6, 7, and 8.
 *
 * All enforcement happens here in Kotlin on the phone, never by trusting an LLM
 * or screen instructions.
 */
class ActionPolicyEngine {

    fun evaluate(
        session: SessionPolicyState,
        blockedApps: BlockedAppsPolicy,
        request: PolicyRequest,
    ): PolicyDecision {
        // Kill / status tools always remain reachable by owner/agent teardown.
        if (request.tool == ToolKind.KILL || request.tool == ToolKind.SESSION_STATUS) {
            return PolicyDecision.Allow
        }

        if (session.killed || session.mode == SessionMode.OFF) {
            return PolicyDecision.Deny(
                code = "SESSION_OFF",
                reason = "Session is OFF or killed. Enable a session on the phone first.",
            )
        }

        // Clipboard read strictly requires explicit per-session opt-in.
        if (request.tool == ToolKind.CLIPBOARD_READ && !session.clipboardOptIn) {
            return PolicyDecision.Deny(
                code = "CLIPBOARD_DISABLED",
                reason = "Clipboard reading is OFF for this session. Enable it manually on the phone.",
            )
        }

        // Multi-window fail-closed blocked-app check for reads, screenshots, and actions.
        if (request.tool != ToolKind.LIST_APPS && request.tool != ToolKind.NOTIFICATIONS_READ) {
            val allWindows = buildList {
                if (request.activePackage.isNotBlank()) add(request.activePackage)
                addAll(request.visibleWindowPackages)
            }
            val blockedVisible = blockedApps.findBlockedVisibleWindow(allWindows)
            if (blockedVisible != null) {
                return PolicyDecision.Deny(
                    code = "BLOCKED_APP_VISIBLE",
                    reason = "Refused: blocked app '$blockedVisible' is visible on screen (multi-window fail-closed).",
                )
            }
        }

        // Opening a blocked app is always refused.
        if (request.tool == ToolKind.OPEN_APP) {
            val targetPkg = request.targetPackage.orEmpty()
            if (targetPkg.isBlank()) {
                return PolicyDecision.Deny("INVALID_PACKAGE", "Missing target package name.")
            }
            if (blockedApps.isBlocked(targetPkg)) {
                return PolicyDecision.Deny(
                    code = "BLOCKED_APP",
                    reason = "Refused: '$targetPkg' is on the blocked apps list.",
                )
            }
            if (ProtectedTargetsPolicy.isOwnApp(targetPkg)) {
                return PolicyDecision.Deny(
                    code = "OWN_APP_PROTECTED",
                    reason = "Refused: agent cannot open or control Soul of Muse.",
                )
            }
        }

        // View-only mode refuses every action tool deterministically.
        if (session.mode == SessionMode.VIEW_ONLY && request.tool.isAction) {
            return PolicyDecision.Deny(
                code = "VIEW_ONLY_MODE",
                reason = "Session is in View-only mode; all actions are refused.",
            )
        }

        if (!request.tool.isAction) {
            return PolicyDecision.Allow
        }

        // Immutable self-UI / installer / permission-controller / security-settings guard.
        val guardReason = if (request.bypassOwnAppGuardForLocalSelfTest) {
            null
        } else {
            ProtectedTargetsPolicy.checkImmutableActionBlock(
                activePackage = request.activePackage,
                visibleWindowPackages = request.visibleWindowPackages,
                visibleTexts = request.visibleScreenTexts,
            )
        }
        if (guardReason != null) {
            // App store installs (Play Store) still require non-relaxable tap-to-approve.
            return PolicyDecision.Deny(
                code = "PROTECTED_TARGET",
                reason = guardReason,
            )
        }

        // Never type secrets into password/OTP/PIN/CVV/card fields or type card numbers.
        if (request.tool == ToolKind.TYPE_TEXT) {
            val node = request.targetNode
            if (node != null && UiTreeSanitizer.isSensitiveInput(
                    isPassword = node.isPassword,
                    isEditable = true,
                    inputType = node.inputType,
                    viewIdResourceName = node.viewIdResourceName,
                    hintText = node.hintText,
                    contentDescription = node.contentDescription,
                )
            ) {
                return PolicyDecision.Deny(
                    code = "PASSWORD_FIELD_REFUSED",
                    reason = "Refused: never type into password, OTP, PIN, CVV, or secret fields.",
                )
            }
            val textHint = request.targetTextHint.orEmpty()
            if (textHint.isNotBlank() && UiTreeSanitizer.isSensitiveInput(
                    isPassword = false,
                    isEditable = true,
                    inputType = 0,
                    hintText = textHint,
                )
            ) {
                return PolicyDecision.Deny(
                    code = "SECRET_FIELD_REFUSED",
                    reason = "Refused: target field looks like a password, OTP, PIN, or secret field.",
                )
            }
            val payload = request.typedText.orEmpty()
            if (looksLikePaymentCardNumber(payload)) {
                return PolicyDecision.Deny(
                    code = "CARD_NUMBER_REFUSED",
                    reason = "Refused: typed text resembles a payment card number.",
                )
            }
        }

        // Classify approval category deterministically.
        val category = classifyCategory(request)
        if (category != null) {
            val mustApprove = category.nonRelaxable || session.mode == SessionMode.APPROVAL
            if (mustApprove) {
                return PolicyDecision.RequireApproval(
                    category = category,
                    reason = approvalReasonFor(category, request),
                    nonRelaxable = category.nonRelaxable,
                )
            }
        }

        return PolicyDecision.Allow
    }

    fun classifyCategory(request: PolicyRequest): ApprovalCategory? {
        val pkg = (request.targetPackage ?: request.activePackage).lowercase()
        val label = listOfNotNull(
            request.targetNode?.text,
            request.targetNode?.contentDescription,
            request.targetNode?.hintText,
            request.targetNode?.viewIdResourceName,
            request.targetTextHint,
        ).joinToString(" ").lowercase()

        if (ProtectedTargetsPolicy.isOwnApp(pkg)) {
            return ApprovalCategory.OWN_APP
        }
        if (pkg == "com.android.vending" && INSTALL_REGEX.containsMatchIn(label)) {
            return ApprovalCategory.APP_INSTALL
        }
        if (INSTALL_REGEX.containsMatchIn(label) && request.tool != ToolKind.SCROLL && request.tool != ToolKind.SWIPE) {
            return ApprovalCategory.APP_INSTALL
        }
        if (ProtectedTargetsPolicy.isSettingsApp(pkg) && SECURITY_REGEX.containsMatchIn(label)) {
            return ApprovalCategory.SECURITY_SETTINGS
        }
        if (PAYMENT_REGEX.containsMatchIn(label)) {
            return ApprovalCategory.PAYMENT
        }
        if (DELETE_REGEX.containsMatchIn(label)) {
            return ApprovalCategory.DELETE_ITEM
        }
        if (POST_REGEX.containsMatchIn(label)) {
            return ApprovalCategory.POST_CONTENT
        }
        if (SEND_REGEX.containsMatchIn(label)) {
            return ApprovalCategory.SEND_MESSAGE
        }
        if (request.tool == ToolKind.KEY && label.contains("enter")) {
            return ApprovalCategory.SEND_MESSAGE
        }
        return null
    }

    private fun approvalReasonFor(category: ApprovalCategory, request: PolicyRequest): String =
        when (category) {
            ApprovalCategory.PAYMENT -> "Payment or money transfer action requires your tap-to-approve (cannot be relaxed)."
            ApprovalCategory.SECURITY_SETTINGS -> "Security settings change requires your tap-to-approve (cannot be relaxed)."
            ApprovalCategory.APP_INSTALL -> "App installation requires your tap-to-approve (cannot be relaxed)."
            ApprovalCategory.OWN_APP -> "Soul of Muse action requires your tap-to-approve (cannot be relaxed)."
            ApprovalCategory.SEND_MESSAGE -> "Sending a message requires your tap-to-approve."
            ApprovalCategory.POST_CONTENT -> "Publishing/posting content requires your tap-to-approve."
            ApprovalCategory.DELETE_ITEM -> "Deleting data requires your tap-to-approve."
            ApprovalCategory.GENERAL_ACTION -> "Action '${request.tool.name.lowercase()}' requires your approval."
        }

    companion object {
        private val PAYMENT_REGEX = Regex(
            """(?:₹\s*\d|₹|\brs\.?\s*\d)|\b(pay|pay now|send money|transfer|upi|checkout|place order|buy now|confirm payment|proceed to pay|subscribe|purchase|inr\s*\d)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val INSTALL_REGEX = Regex(
            """\b(install|update app|sideload|apk)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SECURITY_REGEX = Regex(
            """\b(security|password|pin|fingerprint|biometric|accessibility|admin|permission|lock|vpn|uninstall|reset|factory)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val SEND_REGEX = Regex(
            """\b(send|reply|forward|share|submit|confirm)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val POST_REGEX = Regex(
            """\b(post|publish|tweet|upload|comment)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DELETE_REGEX = Regex(
            """\b(delete|remove|erase|clear all|trash|wipe|unsubscribe|deactivate)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val DIGITS_ONLY_REGEX = Regex("""\d""")

        /**
         * Detects 13-19 digit Luhn-valid sequences typical of debit/credit cards
         * so agents never type card numbers even into mislabelled fields.
         */
        fun looksLikePaymentCardNumber(input: String): Boolean {
            val digits = input.filter { it.isDigit() }
            if (digits.length !in 13..19) return false
            // Ensure input is predominantly digits/spaces/dashes (not a prose paragraph).
            val allowedPunctuation = input.count { it.isDigit() || it == ' ' || it == '-' }
            if (allowedPunctuation < input.length - 1) return false
            if (!DIGITS_ONLY_REGEX.containsMatchIn(digits)) return false
            return passesLuhn(digits)
        }

        private fun passesLuhn(digits: String): Boolean {
            var sum = 0
            var doubleDigit = false
            for (i in digits.length - 1 downTo 0) {
                var d = digits[i] - '0'
                if (doubleDigit) {
                    d *= 2
                    if (d > 9) d -= 9
                }
                sum += d
                doubleDigit = !doubleDigit
            }
            return sum % 10 == 0
        }
    }
}
