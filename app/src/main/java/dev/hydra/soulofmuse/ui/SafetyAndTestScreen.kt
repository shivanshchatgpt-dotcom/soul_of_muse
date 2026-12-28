package dev.hydra.soulofmuse.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.hydra.soulofmuse.accessibility.ActionExecutor
import dev.hydra.soulofmuse.accessibility.MuseAccessibilityService
import dev.hydra.soulofmuse.safety.AuditEntry
import dev.hydra.soulofmuse.safety.BlockedAppsPolicy
import dev.hydra.soulofmuse.safety.SessionMode
import dev.hydra.soulofmuse.safety.SessionPolicyState
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SafetyAndTestScreen(
    session: SessionPolicyState,
    blockedApps: BlockedAppsPolicy,
    auditEntries: List<AuditEntry>,
    onSelectMode: (SessionMode) -> Unit,
    onToggleClipboardOptIn: (Boolean) -> Unit,
    onKill: () -> Unit,
    onBlockPackage: (String) -> Unit,
    onRequestUnblock: (String) -> Unit,
    onExportAudit: () -> Unit,
    onClearAudit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var normalTestText by remember { mutableStateOf("") }
    var passwordTestText by remember { mutableStateOf("") }
    var testPackageInput by remember { mutableStateOf("com.phonepe.app") }
    var blockInput by remember { mutableStateOf("") }
    var lastTestResult by remember { mutableStateOf("Pick a mode above, then run an offline safety test.") }
    var showAllBlocked by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Session control & kill switch card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Session mode: ${session.mode.name}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Button(
                        onClick = onKill,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Text("KILL")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SessionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = session.mode == mode,
                            onClick = { onSelectMode(mode) },
                            label = { Text(mode.name.replace('_', ' ')) },
                        )
                    }
                }
                Text(
                    text = when (session.mode) {
                        SessionMode.OFF -> "OFF: no reads, no actions."
                        SessionMode.VIEW_ONLY -> "View-only: reads allowed; every action refused."
                        SessionMode.APPROVAL -> "Approval: sensitive actions require tap-to-approve."
                        SessionMode.TRUSTED -> "Trusted: routine actions relaxed for this session only. Paying, security settings, app install, and Soul of Muse UI stay ALWAYS tap-to-approve."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Clipboard read (this session)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "OFF by default; resets when session ends.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = session.clipboardOptIn,
                        onCheckedChange = onToggleClipboardOptIn,
                        enabled = session.mode != SessionMode.OFF,
                    )
                }
            }
        }

        // Offline action test harness
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Offline Safety & Action Test Harness",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Test refusal rules locally (tap a field below first, then press Test Type):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = normalTestText,
                    onValueChange = { normalTestText = it },
                    label = { Text("Normal text box") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = passwordTestText,
                    onValueChange = { passwordTestText = it },
                    label = { Text("Password box (must refuse typing)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = testPackageInput,
                    onValueChange = { testPackageInput = it },
                    label = { Text("Package to test open_app (blocked by default)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val svc = MuseAccessibilityService.instance
                        if (svc == null) {
                            lastTestResult = "Enable Accessibility first in Step 1."
                        } else {
                            scope.launch {
                                val res = ActionExecutor.performTypeText(
                                    svc,
                                    "hello muse test",
                                    bypassOwnAppForLocalSelfTest = true,
                                )
                                lastTestResult = "${res.code}: ${res.message}"
                            }
                        }
                    }) {
                        Text("Test Type")
                    }
                    OutlinedButton(onClick = {
                        val svc = MuseAccessibilityService.instance
                        scope.launch {
                            val res = ActionExecutor.openApp(
                                context,
                                svc,
                                testPackageInput.trim(),
                                bypassOwnAppForLocalSelfTest = true,
                            )
                            lastTestResult = "${res.code}: ${res.message}"
                        }
                    }) {
                        Text("Test Open App")
                    }
                    OutlinedButton(onClick = {
                        val svc = MuseAccessibilityService.instance
                        if (svc == null) {
                            lastTestResult = "Enable Accessibility first in Step 1."
                        } else {
                            scope.launch {
                                val res = ActionExecutor.performKey(
                                    svc,
                                    "recents",
                                    bypassOwnAppForLocalSelfTest = true,
                                )
                                lastTestResult = "${res.code}: ${res.message}"
                            }
                        }
                    }) {
                        Text("Test Recents")
                    }
                }
                Text(
                    text = "Result: $lastTestResult",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        // Blocked apps manager (PIN/biometric required to unblock sensitive apps)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Blocked Apps (${blockedApps.activeBlockedPackages.size} protected)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Banks, UPI, payments, password managers, and authenticators stay hidden & fail-closed across split-screen/PiP. Unblocking requires phone PIN/biometric.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = blockInput,
                        onValueChange = { blockInput = it },
                        label = { Text("Add package name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (blockInput.isNotBlank()) {
                                onBlockPackage(blockInput.trim())
                                blockInput = ""
                            }
                        },
                    ) {
                        Text("Block")
                    }
                }
                val list = blockedApps.activeBlockedPackages.sorted()
                val shown = if (showAllBlocked) list else list.take(6)
                shown.forEach { pkg ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = pkg,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = { onRequestUnblock(pkg) }) {
                            Text("Unblock")
                        }
                    }
                }
                if (list.size > 6) {
                    OutlinedButton(
                        onClick = { showAllBlocked = !showAllBlocked },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (showAllBlocked) "Show fewer" else "Show all ${list.size} blocked apps")
                    }
                }
            }
        }

        // Audit log viewer + SAF export
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Audit Log (${auditEntries.size} entries · capped 5 MB / 10k)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onExportAudit, modifier = Modifier.weight(1f)) {
                        Text("Export JSONL")
                    }
                    OutlinedButton(onClick = onClearAudit) {
                        Text("Clear")
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                if (auditEntries.isEmpty()) {
                    Text(
                        text = "No entries yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    auditEntries.take(25).forEach { entry ->
                        Text(
                            text = "${entry.timestampIso.takeLast(12)} [${entry.outcome.name}] ${entry.tool} (${entry.targetPackage}): ${entry.summary}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                        )
                    }
                }
            }
        }
    }
}
