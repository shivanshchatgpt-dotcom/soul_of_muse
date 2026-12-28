package dev.hydra.soulofmuse.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Guided 3-step setup in plain Hinglish-friendly English.
 * One concise sentence per step explaining why the permission is needed.
 */
@Composable
fun SetupScreen(
    accessibilityEnabled: Boolean,
    notificationsEnabled: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenTreePreview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StatusPill(
            text = "Phase 1 · Offline only (no internet, no actions yet)",
            isActive = false,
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
            description = "Isse app aapki screen dekh sakega jab aap session ON karenge — band rakhne par kuch nahi padhega.",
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
            description = "Isse hamesha dikhega ki screen reading ON hai, aur ek tap me STOP button aur aage Approve popup milega.",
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

        // Step 3 — Pairing (arrives in Phase 3)
        StepCard(
            stepNumber = 3,
            title = "Agent pair karein (Phase 3)",
            description = "Agle phase me yahan QR + one-time code dikhega jo aap apne AI agent ko denge — zero camera permission, zero password.",
            done = false,
            doneLabel = "",
            badgeText = "Coming in Phase 3",
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Phase 1 me koi network permission nahi hai. Pairing aur encrypted connection Phase 3 me add honge.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = onOpenTreePreview,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.secondary,
            ),
        ) {
            Text(
                if (accessibilityEnabled) "Verify UI Tree Preview" else "Open UI Tree Preview",
            )
        }

        Text(
            text = "Hard defaults active: Control starts OFF · Zero INTERNET · Zero CAMERA · Password fields redacted.",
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
