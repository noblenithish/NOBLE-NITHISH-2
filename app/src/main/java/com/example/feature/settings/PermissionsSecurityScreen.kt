package com.example.feature.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.accessibility.JarvisAccessibilityBridge
import com.example.core.automation.AutomationEngine
import com.example.core.database.JarvisLocalRepository
import com.example.core.security.PermissionMonitor
import com.example.core.voice.JarvisVoiceController
import com.example.core.voice.WakeWordServiceStatus
import com.example.data.local.JarvisLocalSettings
import com.example.data.local.OnboardingPreferences
import com.example.feature.common.HudStatusPill
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsSecurityScreen(
    permissionMonitor: PermissionMonitor,
    onboardingPreferences: OnboardingPreferences,
    localRepository: JarvisLocalRepository,
    automationEngine: AutomationEngine,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var snapshot by remember { mutableStateOf(permissionMonitor.snapshot()) }
    val localSettings by onboardingPreferences.localSettings.collectAsStateWithLifecycle(
        initialValue = JarvisLocalSettings()
    )
    val wakeStatus by JarvisVoiceController.status.collectAsStateWithLifecycle()
    val memories by localRepository.memories.collectAsStateWithLifecycle(initialValue = emptyList())
    val logs by localRepository.executionLogs.collectAsStateWithLifecycle(initialValue = emptyList())
    val notifications by localRepository.capturedNotifications.collectAsStateWithLifecycle(initialValue = emptyList())
    var notice by remember { mutableStateOf<String?>(null) }
    var showAccessibilityDisclosure by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                snapshot = permissionMonitor.snapshot()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        snapshot = permissionMonitor.snapshot()
    }

    if (showAccessibilityDisclosure) {
        AlertDialog(
            onDismissRequest = { showAccessibilityDisclosure = false },
            icon = { Icon(Icons.Rounded.AccessibilityNew, contentDescription = null) },
            title = { Text("Accessibility Screen Agent Disclosure") },
            text = {
                Text(
                    "Enabling JARVIS Screen Agent allows JARVIS to inspect visible UI labels on demand " +
                        "(password fields are always masked) and perform taps, scrolls, or text entry for your spoken commands. " +
                        "Payments, orders, bookings, sends, and deletes always pause for explicit confirmation."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAccessibilityDisclosure = false
                        permissionMonitor.openAccessibilitySettings()
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) { Text("Open Accessibility Settings") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAccessibilityDisclosure = false },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.security_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("security_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            notice?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { notice = null }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            // Global Kill Switch
            ElevatedCard(
                colors = CardDefaults.elevatedCardColors(
                    containerColor = if (localSettings.privacyKillSwitch) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surface
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Privacy Listening Kill-Switch", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Stops background wake-word listening and blocks AI voice/command execution immediately.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = localSettings.privacyKillSwitch,
                        onCheckedChange = { locked ->
                            scope.launch {
                                onboardingPreferences.setPrivacyKillSwitch(locked)
                                if (locked) {
                                    JarvisVoiceController.stopService(context)
                                    automationEngine.cancelAll()
                                    JarvisAccessibilityBridge.clearSnapshot()
                                    notice = "Kill-Switch engaged: voice, screen reading, and active runs stopped."
                                }
                            }
                        },
                        modifier = Modifier.testTag("privacy_kill_switch")
                    )
                }
            }

            Text("PERMISSION STATUS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)

            PermissionRow(
                title = "Microphone (RECORD_AUDIO)",
                subtitle = "Required for voice mode and wake-word service",
                granted = snapshot.microphoneGranted,
                actionLabel = if (snapshot.microphoneGranted) "Settings" else "Grant",
                onAction = {
                    if (snapshot.microphoneGranted) permissionMonitor.openAppDetailsSettings()
                    else permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                }
            )
            PermissionRow(
                title = "Notifications (POST_NOTIFICATIONS)",
                subtitle = "Required for reminders and foreground listening bar",
                granted = snapshot.notificationsGranted,
                actionLabel = if (snapshot.notificationsGranted) "Settings" else "Grant",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !snapshot.notificationsGranted) {
                        permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    } else {
                        permissionMonitor.openNotificationSettings()
                    }
                }
            )
            PermissionRow(
                title = "Coarse Location",
                subtitle = "Optional foreground-only location queries",
                granted = snapshot.locationGranted,
                actionLabel = if (snapshot.locationGranted) "Settings" else "Grant",
                onAction = {
                    if (snapshot.locationGranted) permissionMonitor.openAppDetailsSettings()
                    else permLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            )
            PermissionRow(
                title = "Phone Call (CALL_PHONE)",
                subtitle = "Optional direct calls after confirmation (otherwise dialer opens)",
                granted = snapshot.phoneCallGranted,
                actionLabel = if (snapshot.phoneCallGranted) "Settings" else "Grant",
                onAction = {
                    if (snapshot.phoneCallGranted) permissionMonitor.openAppDetailsSettings()
                    else permLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE))
                }
            )
            PermissionRow(
                title = "Accessibility Screen Agent",
                subtitle = "Opt-in UI reading & automation (pauses before pay/send/delete)",
                granted = snapshot.accessibilityEnabled,
                actionLabel = if (snapshot.accessibilityEnabled) "Settings" else "Enable",
                onAction = {
                    if (snapshot.accessibilityEnabled) permissionMonitor.openAccessibilitySettings()
                    else showAccessibilityDisclosure = true
                }
            )
            PermissionRow(
                title = "Notification Listener Access",
                subtitle = "Opt-in to let JARVIS summarize recent notifications",
                granted = snapshot.notificationListenerEnabled,
                actionLabel = "Open Settings",
                onAction = { permissionMonitor.openNotificationListenerSettings() }
            )

            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Foreground Listening Service", style = MaterialTheme.typography.titleSmall)
                        Text(
                            when (val s = wakeStatus) {
                                is WakeWordServiceStatus.Listening -> "Running for \"${s.wakeWord}\""
                                is WakeWordServiceStatus.Triggered -> "Triggered"
                                is WakeWordServiceStatus.Error -> s.message
                                WakeWordServiceStatus.Stopped -> "Stopped"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HudStatusPill(
                        label = if (wakeStatus is WakeWordServiceStatus.Listening) "Active" else "Stopped",
                        accentColor = if (wakeStatus is WakeWordServiceStatus.Listening)
                            MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider()
            Text("LOCAL PRIVACY CONTROLS (ROOM)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)

            OutlinedButton(
                onClick = {
                    scope.launch {
                        localRepository.clearAllMemories()
                        notice = "Deleted all local long-term memory entries."
                    }
                },
                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
            ) {
                Text("Delete Long-Term Memory (${memories.size})")
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        localRepository.clearExecutionLogs()
                        notice = "Cleared local task execution audit logs."
                    }
                },
                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
            ) {
                Text("Clear Execution Logs (${logs.size})")
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        localRepository.clearCapturedNotifications()
                        notice = "Cleared captured notification summaries."
                    }
                },
                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
            ) {
                Text("Clear Captured Notifications (${notifications.size})")
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.VerifiedUser else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (granted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = onAction,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text(actionLabel)
            }
        }
    }
}
