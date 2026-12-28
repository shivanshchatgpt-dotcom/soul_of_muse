package dev.hydra.soulofmuse

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.hydra.soulofmuse.accessibility.PreviewStateHolder
import dev.hydra.soulofmuse.ui.SetupScreen
import dev.hydra.soulofmuse.ui.TreePreviewScreen
import dev.hydra.soulofmuse.ui.theme.SoulOfMuseTheme
import dev.hydra.soulofmuse.util.SystemSettingsHelper

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SoulOfMuseTheme {
                SoulOfMuseApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoulOfMuseApp() {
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

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsEnabled = granted && SystemSettingsHelper.isNotificationPermissionGranted(context)
    }

    // Re-check system permission toggles whenever the owner returns from Settings.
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (isPreviewEnabled) "Soul of Muse · ON (offline)" else "Soul of Muse",
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isPreviewEnabled) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.background
                    },
                    titleContentColor = if (isPreviewEnabled) {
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
                        androidx.compose.material3.Icon(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_tab_setup),
                            contentDescription = "Setup",
                        )
                    },
                    label = { Text("Setup") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        androidx.compose.material3.Icon(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_tab_tree),
                            contentDescription = "UI Tree",
                        )
                    },
                    label = { Text("UI Tree") },
                )
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding)
        when (selectedTab) {
            0 -> SetupScreen(
                accessibilityEnabled = accessibilityEnabled || isServiceConnected,
                notificationsEnabled = notificationsEnabled,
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
                onStopImmediately = { PreviewStateHolder.stopImmediately() },
                onOpenAccessibilitySettings = {
                    SystemSettingsHelper.openAccessibilitySettings(context)
                },
                modifier = contentModifier,
            )
        }
    }
}
