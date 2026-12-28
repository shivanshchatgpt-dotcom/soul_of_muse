package dev.hydra.soulofmuse

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.hydra.soulofmuse.accessibility.PreviewStateHolder
import dev.hydra.soulofmuse.safety.SafetyRuntime
import dev.hydra.soulofmuse.safety.SessionMode
import dev.hydra.soulofmuse.ui.ApprovalDialog
import dev.hydra.soulofmuse.ui.SafetyAndTestScreen
import dev.hydra.soulofmuse.ui.SetupScreen
import dev.hydra.soulofmuse.ui.TreePreviewScreen
import dev.hydra.soulofmuse.ui.theme.SoulOfMuseTheme
import dev.hydra.soulofmuse.util.BiometricUnblockHelper
import dev.hydra.soulofmuse.util.SystemSettingsHelper

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SafetyRuntime.init(this)
        enableEdgeToEdge()
        setContent {
            SoulOfMuseTheme {
                SoulOfMuseApp(activity = this)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoulOfMuseApp(activity: FragmentActivity) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var selectedTab by remember { mutableIntStateOf(0) }
    var accessibilityEnabled by remember {
        mutableStateOf(SystemSettingsHelper.isAccessibilityServiceEnabled(context))
    }
    var notificationsEnabled by remember {
        mutableStateOf(SystemSettingsHelper.isNotificationPermissionGranted(context))
    }

    val isServiceConnected by PreviewStateHolder.isServiceConnected.collectAsStateWithLifecycle()
    val isPreviewEnabled by PreviewStateHolder.isPreviewEnabled.collectAsStateWithLifecycle()
    val latestSnapshot by PreviewStateHolder.latestSnapshot.collectAsStateWithLifecycle()
    val statusMessage by PreviewStateHolder.statusMessage.collectAsStateWithLifecycle()

    val session by SafetyRuntime.session.collectAsStateWithLifecycle()
    val blockedApps by SafetyRuntime.blockedApps.collectAsStateWithLifecycle()
    val auditEntries by SafetyRuntime.auditEntries.collectAsStateWithLifecycle()
    val pendingApprovals by SafetyRuntime.approvalGate.pending.collectAsStateWithLifecycle()

    val connectionState by dev.hydra.soulofmuse.network.SessionRuntime.relayManager.connectionState.collectAsStateWithLifecycle()
    val statusDetail by dev.hydra.soulofmuse.network.SessionRuntime.relayManager.statusDetail.collectAsStateWithLifecycle()
    val pairingDisplayCode by dev.hydra.soulofmuse.network.SessionRuntime.relayManager.activePairingDisplayCode.collectAsStateWithLifecycle()
    val pairingQrPayload by dev.hydra.soulofmuse.network.SessionRuntime.relayManager.activePairingQrPayload.collectAsStateWithLifecycle()
    val pendingAgentApproval by dev.hydra.soulofmuse.network.SessionRuntime.relayManager.pendingAgentApproval.collectAsStateWithLifecycle()
    val pairedAgentLabel by dev.hydra.soulofmuse.network.SessionRuntime.relayManager.pairedAgentLabel.collectAsStateWithLifecycle()

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsEnabled = granted && SystemSettingsHelper.isNotificationPermissionGranted(context)
    }

    val exportAuditLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-ndjson"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val content = SafetyRuntime.auditLog.exportJsonLines()
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            }
        }.onSuccess {
            Toast.makeText(
                context,
                "Audit log exported. Keep this file private.",
                Toast.LENGTH_LONG,
            ).show()
        }.onFailure { err ->
            Toast.makeText(
                context,
                "Export failed: ${err.message}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessibilityEnabled = SystemSettingsHelper.isAccessibilityServiceEnabled(context)
                notificationsEnabled = SystemSettingsHelper.isNotificationPermissionGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeTitle = when {
        session.mode != SessionMode.OFF -> "Soul of Muse · ${session.mode.name}"
        isPreviewEnabled -> "Soul of Muse · Preview ON"
        else -> "Soul of Muse"
    }

    val activeIndicator = session.mode != SessionMode.OFF ||
        isPreviewEnabled ||
        connectionState == dev.hydra.soulofmuse.network.ConnectionState.CONNECTED

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = activeTitle,
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (activeIndicator) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.background
                    },
                    titleContentColor = if (activeIndicator) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onBackground
                    },
                ),
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_setup),
                            contentDescription = "Setup",
                        )
                    },
                    label = { Text("Setup") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_tree),
                            contentDescription = "UI Tree",
                        )
                    },
                    label = { Text("UI Tree") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_safety),
                            contentDescription = "Safety",
                        )
                    },
                    label = { Text("Safety") },
                )
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding)
        when (selectedTab) {
            0 -> SetupScreen(
                accessibilityEnabled = accessibilityEnabled || isServiceConnected,
                notificationsEnabled = notificationsEnabled,
                connectionState = connectionState,
                statusDetail = statusDetail,
                pairingDisplayCode = pairingDisplayCode,
                pairingQrPayload = pairingQrPayload,
                pendingAgentApproval = pendingAgentApproval,
                pairedAgentLabel = pairedAgentLabel,
                onOpenAccessibilitySettings = {
                    SystemSettingsHelper.openAccessibilitySettings(context)
                },
                onOpenAppInfo = {
                    SystemSettingsHelper.openAppInfoSettings(context)
                },
                onRequestNotifications = {
                    if (notificationsEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        SystemSettingsHelper.openNotificationSettings(context)
                    } else {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                onStartPairing = {
                    dev.hydra.soulofmuse.network.SessionRuntime.relayManager.startNewPairing()
                    if (dev.hydra.soulofmuse.network.RelayConfig.isConfigured()) {
                        androidx.core.content.ContextCompat.startForegroundService(
                            context,
                            android.content.Intent(
                                context,
                                dev.hydra.soulofmuse.network.MuseSessionService::class.java,
                            ),
                        )
                    }
                },
                onApproveAgent = {
                    dev.hydra.soulofmuse.network.SessionRuntime.relayManager.approvePendingAgent(SessionMode.VIEW_ONLY)
                },
                onRejectAgent = {
                    dev.hydra.soulofmuse.network.SessionRuntime.relayManager.rejectPendingAgent()
                },
                onRevokeAgent = {
                    dev.hydra.soulofmuse.network.SessionRuntime.relayManager.revokeAndClearPairing()
                },
                onOpenTreePreview = { selectedTab = 1 },
                modifier = contentModifier,
            )

            1 -> TreePreviewScreen(
                isServiceConnected = isServiceConnected,
                isPreviewEnabled = isPreviewEnabled,
                statusMessage = statusMessage,
                snapshot = latestSnapshot,
                onTogglePreview = { enabled -> PreviewStateHolder.setPreviewEnabled(enabled) },
                onReadNow = { PreviewStateHolder.refreshSnapshotNow() },
                onStopImmediately = { SafetyRuntime.triggerKill("in_app_preview_stop") },
                onOpenAccessibilitySettings = {
                    SystemSettingsHelper.openAccessibilitySettings(context)
                },
                modifier = contentModifier,
            )

            2 -> SafetyAndTestScreen(
                session = session,
                blockedApps = blockedApps,
                auditEntries = auditEntries,
                onSelectMode = { mode -> SafetyRuntime.setSessionMode(mode) },
                onToggleClipboardOptIn = { enabled -> SafetyRuntime.setClipboardOptIn(enabled) },
                onKill = { SafetyRuntime.triggerKill("in_app_kill") },
                onBlockPackage = { pkg -> SafetyRuntime.blockPackage(pkg) },
                onRequestUnblock = { pkg ->
                    val needsBiometric = blockedApps.requiresBiometricToUnblock(pkg)
                    if (needsBiometric) {
                        BiometricUnblockHelper.authenticateToUnblock(
                            activity = activity,
                            appLabel = pkg,
                            onSuccess = {
                                SafetyRuntime.unblockPackage(pkg, biometricVerified = true)
                                Toast.makeText(context, "Unblocked $pkg.", Toast.LENGTH_SHORT).show()
                            },
                            onFailure = { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            },
                        )
                    } else {
                        SafetyRuntime.unblockPackage(pkg, biometricVerified = false)
                        Toast.makeText(context, "Unblocked $pkg.", Toast.LENGTH_SHORT).show()
                    }
                },
                onExportAudit = {
                    exportAuditLauncher.launch("soul_of_muse_audit.jsonl")
                },
                onClearAudit = { SafetyRuntime.clearAudit() },
                modifier = contentModifier,
            )
        }
    }

    val nextApproval = pendingApprovals.firstOrNull()
    if (nextApproval != null) {
        ApprovalDialog(
            approval = nextApproval,
            onApprove = { SafetyRuntime.approvalGate.decide(nextApproval.id, true) },
            onDeny = { SafetyRuntime.approvalGate.decide(nextApproval.id, false) },
        )
    }
}
