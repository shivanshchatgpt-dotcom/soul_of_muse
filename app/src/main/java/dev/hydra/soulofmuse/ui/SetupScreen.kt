package dev.hydra.soulofmuse.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.hydra.soulofmuse.network.ConnectionState
import dev.hydra.soulofmuse.network.PendingAgentApproval
import dev.hydra.soulofmuse.network.QrBitmapGenerator

/**
 * Guided 3-step setup in plain Hinglish-friendly English.
 * One concise sentence per step explaining why; zero server/IP fields for owner.
 */
@Composable
fun SetupScreen(
    accessibilityEnabled: Boolean,
    notificationsEnabled: Boolean,
    connectionState: ConnectionState,
    statusDetail: String,
    pairingDisplayCode: String?,
    pairingQrPayload: String?,
    pendingAgentApproval: PendingAgentApproval?,
    pairedAgentLabel: String?,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRequestNotifications: () -> Unit,
    onStartPairing: () -> Unit,
    onApproveAgent: () -> Unit,
    onRejectAgent: () -> Unit,
    onRevokeAgent: () -> Unit,
    onOpenTreePreview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val qrBitmap = remember(pairingQrPayload) {
        pairingQrPayload?.let { runCatching { QrBitmapGenerator.generate(it, 420) }.getOrNull() }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusPill(
            text = "Connection: ${connectionState.name.replace('_', ' ')}",
            isActive = connectionState == ConnectionState.CONNECTED,
        )

        Text(
            text = "3 chhote steps — no Tailscale, no server, no laptop.",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        // Step 1 — Accessibility
        StepCard(
            stepNumber = 1,
            title = "Accessibility ON karein",
            description = "Isse app aapki screen dekh sakega aur tap/type kar sakega jab aap session ON karenge — band rakhne par kuch nahi karega.",
            done = accessibilityEnabled,
            doneLabel = "ON hai",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onOpenAccessibilitySettings,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (accessibilityEnabled) "Settings dekhein" else "Open Accessibility")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !accessibilityEnabled) {
                    OutlinedButton(onClick = onOpenAppInfo) {
                        Text("App Info")
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !accessibilityEnabled) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Android 13+ tip: Agar toggle grey ho, toh App Info → ⋮ → Allow restricted settings tap karein.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Step 2 — Notifications
        StepCard(
            stepNumber = 2,
            title = "Notifications allow karein",
            description = "Isse hamesha dikhega ki agent connected hai, aur ek tap me KILL button aur Approve popup milega.",
            done = notificationsEnabled,
            doneLabel = "Allowed",
        ) {
            Button(
                onClick = onRequestNotifications,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (notificationsEnabled) "Notification Settings" else "Allow Notifications")
            }
        }

        // Step 3 — Outbound E2EE Pairing (zero CAMERA permission, phone shows QR + code)
        StepCard(
            stepNumber = 3,
            title = "Agent pair karein",
            description = "Yeh one-time QR ya code apne AI agent ko dein; connect hone par phone par Approve/Reject aayega.",
            done = connectionState == ConnectionState.CONNECTED,
            doneLabel = "Connected",
            badgeText = when (connectionState) {
                ConnectionState.AGENT_UNREACHABLE -> "Unreachable"
                ConnectionState.AWAITING_OWNER_APPROVAL -> "Verify SAS"
                ConnectionState.WAITING_FOR_PAIRING, ConnectionState.CONNECTING -> "Waiting"
                else -> null
            },
        ) {
            Text(
                text = statusDetail,
                style = MaterialTheme.typography.bodySmall,
                color = if (connectionState == ConnectionState.AGENT_UNREACHABLE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (pendingAgentApproval != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Agent connected: ${pendingAgentApproval.agentLabel}",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = "Verification code (SAS): ${pendingAgentApproval.sasCode}",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onApproveAgent, modifier = Modifier.weight(1f)) {
                                Text("Approve (View-only)")
                            }
                            OutlinedButton(onClick = onRejectAgent) {
                                Text("Reject")
                            }
                        }
                    }
                }
            } else if (pairingDisplayCode != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "One-time pairing QR code",
                            modifier = Modifier
                                .size(192.dp)
                                .background(Color.White, RoundedCornerShape(12.dp))
                                .padding(8.dp),
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = pairingDisplayCode,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(pairingDisplayCode))
                                Toast.makeText(context, "Pairing code copied (expires in 10 min).", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Copy Code")
                        }
                        OutlinedButton(onClick = onStartPairing) {
                            Text("New Code")
                        }
                    }
                }
            } else if (pairedAgentLabel != null && connectionState == ConnectionState.CONNECTED) {
                Text(
                    text = "Paired with: $pairedAgentLabel (E2EE active · relay sees ciphertext only)",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onStartPairing, modifier = Modifier.weight(1f)) {
                        Text("Re-pair (Revoke Old)")
                    }
                    Button(
                        onClick = onRevokeAgent,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) {
                        Text("Revoke")
                    }
                }
            } else {
                Button(
                    onClick = onStartPairing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Generate Pairing QR & Code")
                }
            }
        }

        Button(
            onClick = onOpenTreePreview,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
        ) {
            Text(if (accessibilityEnabled) "Verify UI Tree Preview" else "Open UI Tree Preview")
        }

        Text(
            text = "Defaults: Control starts OFF · Zero CAMERA · E2EE wss:// · Blind relay sees ciphertext only · PIN/biometric to unblock banks.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 16.dp),
        )
    }
}

@Composable
private fun StepCard(
    stepNumber: Int,
    title: String,
    description: String,
    done: Boolean,
    doneLabel: String,
    badgeText: String? = null,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Step $stepNumber · $title",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                val pillLabel = when {
                    done -> doneLabel
                    badgeText != null -> badgeText
                    else -> "Pending"
                }
                StatusPill(text = pillLabel, isActive = done)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val bg = if (isActive) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val fg = if (isActive) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
