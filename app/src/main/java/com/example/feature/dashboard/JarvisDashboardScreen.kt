package com.example.feature.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.accessibility.JarvisAccessibilityBridge
import com.example.core.automation.AutomationEngine
import com.example.core.security.PermissionMonitor
import com.example.core.voice.AssistActivationHelper
import com.example.core.voice.JarvisVoiceController
import com.example.data.local.JarvisLocalSettings
import com.example.data.local.OnboardingPreferences
import com.example.feature.common.HudStatusPill
import com.example.feature.common.JarvisOrb
import com.example.feature.common.OrbVisualMode
import com.example.integration.android.AndroidDeviceController
import com.example.integration.oauth.GoogleWorkspaceOAuthManager
import com.example.integration.oauth.WorkspaceConnectionStatus
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisDashboardScreen(
    deviceController: AndroidDeviceController,
    automationEngine: AutomationEngine,
    onboardingPreferences: OnboardingPreferences,
    permissionMonitor: PermissionMonitor,
    googleWorkspaceOAuth: GoogleWorkspaceOAuthManager,
    onOpenVoice: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenScreenIntel: () -> Unit,
    onOpenServices: () -> Unit,
    onOpenSecurity: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val localSettings by onboardingPreferences.localSettings.collectAsStateWithLifecycle(
        initialValue = JarvisLocalSettings()
    )
    val accessibilityConnected by JarvisAccessibilityBridge.connected.collectAsStateWithLifecycle()
    val oauthStates by googleWorkspaceOAuth.states.collectAsStateWithLifecycle()
    val pendingConfirmations by automationEngine.pendingConfirmations.collectAsStateWithLifecycle()
    val activeRuns by automationEngine.runs.collectAsStateWithLifecycle()
    val telemetry = remember { deviceController.getTelemetry() }
    val geminiOnline = remember(context) { FirebaseApp.getApps(context).isNotEmpty() }

    var accessibilityEnabled by remember { mutableStateOf(permissionMonitor.isAccessibilityServiceEnabled()) }
    var activationNotice by remember { mutableStateOf<String?>(null) }
    var showAccessibilityDisclosure by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessibilityEnabled = permissionMonitor.isAccessibilityServiceEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isAgentReady = accessibilityConnected || accessibilityEnabled
    val connectedWorkspaceCount = oauthStates.values.count { it.status == WorkspaceConnectionStatus.CONNECTED }

    val orbMode = when {
        localSettings.privacyKillSwitch -> OrbVisualMode.ERROR
        pendingConfirmations.isNotEmpty() -> OrbVisualMode.THINKING
        else -> OrbVisualMode.IDLE
    }

    val statusText = when {
        localSettings.privacyKillSwitch -> "PRIVACY LOCK ACTIVE"
        pendingConfirmations.isNotEmpty() -> "AWAITING CONFIRMATION"
        geminiOnline -> "GEMINI ONLINE • READY"
        else -> "ON-DEVICE MODE"
    }

    val statusColor = when {
        localSettings.privacyKillSwitch -> MaterialTheme.colorScheme.error
        pendingConfirmations.isNotEmpty() -> MaterialTheme.colorScheme.secondary
        geminiOnline -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    if (showAccessibilityDisclosure) {
        AlertDialog(
            onDismissRequest = { showAccessibilityDisclosure = false },
            icon = { Icon(Icons.Rounded.AccessibilityNew, contentDescription = null) },
            title = { Text("Enable Accessibility Agent") },
            text = {
                Text(
                    "JARVIS uses Android's Accessibility Service only when you trigger a command to read visible screen labels " +
                        "(password fields are always masked) and perform taps, scrolls, or typing. " +
                        "JARVIS automatically pauses before payments, checkout, bookings, sending emails, or deleting data."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAccessibilityDisclosure = false
                        val opened = permissionMonitor.openAccessibilitySettings()
                        activationNotice = if (opened) {
                            "Toggle \"JARVIS Screen Agent\" on in Accessibility settings."
                        } else {
                            "Unable to open Accessibility settings on this device."
                        }
                    },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("accessibility_disclosure_confirm")
                ) { Text("Continue to Settings") }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAccessibilityDisclosure = false },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) { Text("Cancel") }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                        MaterialTheme.colorScheme.background
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("J.A.R.V.I.S.", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "${telemetry.manufacturer} ${telemetry.model} • Android ${telemetry.androidVersion}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (telemetry.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                            contentDescription = "Battery status",
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = telemetry.batteryPercent?.let { "$it%" } ?: "--",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            HudStatusPill(
                label = statusText,
                accentColor = statusColor,
                icon = if (geminiOnline) Icons.Rounded.AutoAwesome else Icons.Rounded.OfflineBolt
            )

            // Live capability pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            ) {
                AssistChip(
                    onClick = { if (!isAgentReady) showAccessibilityDisclosure = true else onOpenSecurity() },
                    label = { Text(if (isAgentReady) "Agent On" else "Agent Off") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AccessibilityNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (isAgentReady) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("dashboard_agent_chip")
                )
                AssistChip(
                    onClick = onOpenServices,
                    label = { Text("Workspace $connectedWorkspaceCount/6") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.CloudDone,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (connectedWorkspaceCount > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("dashboard_workspace_chip")
                )
            }

            JarvisOrb(
                mode = orbMode,
                rmsLevel = 0f,
                size = 200.dp,
                icon = Icons.Rounded.Mic,
                contentDescriptionText = "Open silent Voice HUD",
                onClick = onOpenVoice,
                modifier = Modifier.testTag("dashboard_orb_button")
            )

            activationNotice?.let { notice ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { activationNotice = null },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            // Instant Activation Card (replaces buggy always-on mic looping)
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Instant Wake Activation", style = MaterialTheme.typography.titleSmall)
                    }
                    Text(
                        "Wake JARVIS instantly without buggy background mic looping or recognition beeps. " +
                            "Set JARVIS as your Digital Assistant or add the Quick Settings tile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val opened = AssistActivationHelper.openDefaultAssistantSettings(context)
                                activationNotice = if (opened) {
                                    "Choose JARVIS as your default digital assistant app."
                                } else {
                                    "Open Settings > Apps > Default apps > Digital assistant app."
                                }
                            },
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("set_default_assistant_button")
                        ) {
                            Text("Assistant", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                AssistActivationHelper.requestAddQuickSettingsTile(context) { msg ->
                                    activationNotice = msg
                                }
                            },
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("add_qs_tile_button")
                        ) {
                            Text("Quick Tile", maxLines = 1)
                        }
                    }
                    if (!isAgentReady) {
                        OutlinedButton(
                            onClick = { showAccessibilityDisclosure = true },
                            modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("enable_accessibility_button")
                        ) {
                            Icon(Icons.Rounded.AccessibilityNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Enable Accessibility Screen Agent")
                        }
                    }
                }
            }

            // Pending confirmation banner if automation is awaiting user approval
            if (pendingConfirmations.isNotEmpty()) {
                val first = pendingConfirmations.first()
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Action Awaiting Confirmation (${pendingConfirmations.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = first.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { automationEngine.approveConfirmation(first.id) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) { Text("Approve") }
                            OutlinedButton(
                                onClick = { automationEngine.denyConfirmation(first.id) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) { Text("Deny") }
                        }
                    }
                }
            }

            Text(
                text = "COMMAND DECK",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Start)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DashboardTile(
                    title = "Voice HUD",
                    subtitle = "Silent mic start",
                    icon = Icons.Rounded.GraphicEq,
                    onClick = onOpenVoice,
                    modifier = Modifier.weight(1f).testTag("tile_voice")
                )
                DashboardTile(
                    title = "Screen Intel",
                    subtitle = if (isAgentReady) "Tree + Vision" else "One-shot Vision",
                    icon = Icons.Rounded.ScreenshotMonitor,
                    onClick = onOpenScreenIntel,
                    modifier = Modifier.weight(1f).testTag("tile_screen_intel")
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DashboardTile(
                    title = "Task Engine",
                    subtitle = "${activeRuns.size} run(s) logged",
                    icon = Icons.Rounded.AccountTree,
                    onClick = onOpenTasks,
                    modifier = Modifier.weight(1f).testTag("tile_task_engine")
                )
                DashboardTile(
                    title = "Services",
                    subtitle = "Google OAuth ($connectedWorkspaceCount/6)",
                    icon = Icons.Rounded.Hub,
                    onClick = onOpenServices,
                    modifier = Modifier.weight(1f).testTag("tile_services")
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DashboardTile(
                    title = "Security",
                    subtitle = "Agent & privacy",
                    icon = Icons.Rounded.Shield,
                    onClick = onOpenSecurity,
                    modifier = Modifier.weight(1f).testTag("tile_security")
                )
                DashboardTile(
                    title = "Command Chat",
                    subtitle = "Text & tool plan",
                    icon = Icons.Rounded.ChatBubbleOutline,
                    onClick = onOpenChat,
                    modifier = Modifier.weight(1f).testTag("tile_chat")
                )
            }

            if (localSettings.privacyKillSwitch) {
                OutlinedButton(
                    onClick = { scope.launch { onboardingPreferences.setPrivacyKillSwitch(false) } },
                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                ) {
                    Text("Disable Privacy Kill-Switch")
                }
            } else if (activeRuns.any { it.isActive }) {
                OutlinedButton(
                    onClick = {
                        JarvisVoiceController.stopService(context)
                        automationEngine.cancelAll()
                        JarvisAccessibilityBridge.clearSnapshot()
                        activationNotice = "Stopped active automation runs."
                    },
                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Stop Active Automation")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DashboardTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ElevatedCard(
        onClick = onClick,
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
