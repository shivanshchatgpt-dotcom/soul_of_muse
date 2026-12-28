package dev.hydra.soulofmuse.safety

import android.content.Context
import dev.hydra.soulofmuse.accessibility.PreviewStateHolder
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-wide singleton wiring the pure-Kotlin Safety Engine components together.
 *
 * - Session mode and clipboard opt-in ALWAYS start OFF in memory.
 * - Custom blocked/unblocked packages and rolling audit log live strictly in
 *   app-private internal storage (`allowBackup="false"`).
 */
object SafetyRuntime {
    val policyEngine = ActionPolicyEngine()
    val auditLog = AuditLogStore()
    val approvalGate = ApprovalGateManager()
    val killSwitch = KillSwitchController(auditLog = auditLog, approvalGate = approvalGate)

    private val _session = MutableStateFlow(SessionPolicyState())
    val session: StateFlow<SessionPolicyState> = _session.asStateFlow()

    private val _blockedApps = MutableStateFlow(BlockedAppsPolicy())
    val blockedApps: StateFlow<BlockedAppsPolicy> = _blockedApps.asStateFlow()

    private val _auditEntries = MutableStateFlow<List<AuditEntry>>(emptyList())
    val auditEntries: StateFlow<List<AuditEntry>> = _auditEntries.asStateFlow()

    private var initialized = false
    private var auditFile: File? = null
    private var blocklistPrefsName = "soul_of_muse_blocklist"
    private var appContext: Context? = null

    init {
        killSwitch.registerTeardownHook {
            _session.value = _session.value.markKilled()
            PreviewStateHolder.stopImmediately()
            refreshAuditSnapshot()
        }
    }

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val ctx = context.applicationContext
        appContext = ctx
        auditFile = File(ctx.filesDir, "audit_log.jsonl")
        loadBlocklistFromPrefs(ctx)
        loadAuditFromFile()
        refreshAuditSnapshot()
        initialized = true
    }

    fun setSessionMode(mode: SessionMode) {
        if (mode != SessionMode.OFF) {
            killSwitch.clearKilledForNewOwnerSession()
        }
        _session.value = _session.value.copy(
            mode = mode,
            killed = if (mode != SessionMode.OFF) false else _session.value.killed,
            clipboardOptIn = if (mode == SessionMode.OFF) false else _session.value.clipboardOptIn,
        )
        auditLog.record(
            tool = "session_mode",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.ALLOWED,
            summary = "Session mode set to ${mode.name}",
            pairingEpoch = _session.value.pairingEpoch,
        )
        persistAndRefreshAudit()
    }

    fun setClipboardOptIn(enabled: Boolean) {
        _session.value = _session.value.copy(clipboardOptIn = enabled)
        auditLog.record(
            tool = "clipboard_opt_in",
            targetPackage = ProtectedTargetsPolicy.OWN_PACKAGE,
            outcome = AuditOutcome.ALLOWED,
            summary = if (enabled) "Clipboard read enabled for this session" else "Clipboard read disabled",
            pairingEpoch = _session.value.pairingEpoch,
        )
        persistAndRefreshAudit()
    }

    fun bumpPairingEpoch(): Long {
        val next = _session.value.pairingEpoch + 1L
        _session.value = _session.value.copy(
            pairingEpoch = next,
            mode = SessionMode.OFF,
            clipboardOptIn = false,
        )
        persistAndRefreshAudit()
        return next
    }

    fun endSessionReset() {
        approvalGate.denyAll()
        _session.value = _session.value.resetForSessionEnd()
        persistAndRefreshAudit()
    }

    fun triggerKill(source: String = "owner") {
        killSwitch.trigger(source)
        persistAndRefreshAudit()
    }

    fun recordAudit(
        tool: String,
        targetPackage: String,
        outcome: AuditOutcome,
        summary: String,
        isSensitiveText: Boolean = false,
    ) {
        auditLog.record(
            tool = tool,
            targetPackage = targetPackage,
            outcome = outcome,
            summary = summary,
            pairingEpoch = _session.value.pairingEpoch,
            isSensitiveText = isSensitiveText,
        )
        persistAndRefreshAudit()
    }

    fun clearAudit() {
        auditLog.clear()
        auditFile?.delete()
        refreshAuditSnapshot()
    }

    fun blockPackage(packageName: String) {
        val next = _blockedApps.value.withBlocked(packageName)
        _blockedApps.value = next
        saveBlocklistToPrefs(next)
        recordAudit("block_app", packageName, AuditOutcome.ALLOWED, "Added $packageName to blocked apps")
    }

    fun unblockPackage(
        packageName: String,
        appLabel: String = "",
        biometricVerified: Boolean = false,
    ): Result<Unit> {
        val res = _blockedApps.value.withUnblocked(packageName, appLabel, biometricVerified)
        return res.map { updated ->
            _blockedApps.value = updated
            saveBlocklistToPrefs(updated)
            recordAudit(
                "unblock_app",
                packageName,
                AuditOutcome.APPROVED,
                if (biometricVerified) {
                    "Unblocked $packageName after device PIN/biometric verification"
                } else {
                    "Unblocked non-sensitive app $packageName"
                },
            )
        }
    }

    private fun refreshAuditSnapshot() {
        _auditEntries.value = auditLog.snapshot().asReversed()
    }

    private fun persistAndRefreshAudit() {
        refreshAuditSnapshot()
        val file = auditFile ?: return
        try {
            val content = auditLog.exportJsonLines()
            file.writeText(content, Charsets.UTF_8)
        } catch (_: Throwable) {
            // Never crash safety enforcement due to disk I/O failure.
        }
    }

    private fun loadAuditFromFile() {
        val file = auditFile ?: return
        if (!file.exists()) return
        try {
            file.readLines(Charsets.UTF_8).forEach { line ->
                if (line.isBlank()) return@forEach
                val ts = extractJsonString(line, "ts") ?: return@forEach
                val tool = extractJsonString(line, "tool") ?: "unknown"
                val pkg = extractJsonString(line, "pkg") ?: ""
                val outcomeName = extractJsonString(line, "outcome") ?: AuditOutcome.ALLOWED.name
                val outcome = runCatching { AuditOutcome.valueOf(outcomeName) }.getOrDefault(AuditOutcome.ALLOWED)
                val summary = extractJsonString(line, "summary") ?: ""
                auditLog.record(
                    tool = tool,
                    targetPackage = pkg,
                    outcome = outcome,
                    summary = summary,
                    timestampIso = ts,
                )
            }
        } catch (_: Throwable) {
            // Corrupt audit file starts clean without crashing.
        }
    }

    private fun loadBlocklistFromPrefs(context: Context) {
        val prefs = context.getSharedPreferences(blocklistPrefsName, Context.MODE_PRIVATE)
        val extra = prefs.getStringSet("extra_blocked", emptySet())?.toSet().orEmpty()
        val unblocked = prefs.getStringSet("unblocked_defaults", emptySet())?.toSet().orEmpty()
        _blockedApps.value = BlockedAppsPolicy(
            extraBlockedPackages = extra,
            unblockedDefaultPackages = unblocked,
        )
    }

    private fun saveBlocklistToPrefs(policy: BlockedAppsPolicy) {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(blocklistPrefsName, Context.MODE_PRIVATE)
        val extra = policy.activeBlockedPackages - BlockedAppsPolicy.DEFAULT_BLOCKED_PACKAGES
        val unblocked = BlockedAppsPolicy.DEFAULT_BLOCKED_PACKAGES - policy.activeBlockedPackages
        prefs.edit()
            .putStringSet("extra_blocked", extra)
            .putStringSet("unblocked_defaults", unblocked)
            .apply()
    }

    private fun extractJsonString(json: String, key: String): String? {
        val needle = "\"$key\":\""
        val start = json.indexOf(needle)
        if (start < 0) return null
        val sb = StringBuilder()
        var i = start + needle.length
        while (i < json.length) {
            val ch = json[i]
            if (ch == '\\' && i + 1 < json.length) {
                when (val next = json[i + 1]) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    else -> sb.append(next)
                }
                i += 2
            } else if (ch == '"') {
                return sb.toString()
            } else {
                sb.append(ch)
                i++
            }
        }
        return null
    }
}
