package com.example.feature.dashboard

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.automation.AutomationEngine
import com.example.core.voice.JarvisVoiceController
import com.example.core.voice.WakeWordServiceStatus
import com.example.data.local.OnboardingPreferences
import com.example.feature.common.HudStatusPill
import com.example.feature.common.JarvisOrb
import com.example.feature.common.OrbVisualMode
import com.example.integration.android.AndroidDeviceController
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisDashboardScreen(
    deviceController: AndroidDeviceController,
    automationEngine: AutomationEngine,
    onboardingPreferences: OnboardingPreferences,
    onOpenVoice: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenScreenIntel: () -> Unit,
    onOpenServices: () -> Unit,
    onOpenSecurity: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localSettings by onboardingPreferences.localSettings.collectAsStateWithLifecycle(
        initialValue = com.example.data.local.JarvisLocalSettings()
    )
    val wakeStatus by JarvisVoiceController.status.collectAsStateWithLifecycle()
    val wakeRms by JarvisVoiceController.rmsLevel.collectAsStateWithLifecycle()
    val pendingConfirmations by automationEngine.pendingConfirmations.collectAsStateWithLifecycle()
    val activeRuns by automationEngine.runs.collectAsStateWithLifecycle()
    val telemetry = remember { deviceController.getTelemetry() }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted && !localSettings.privacyKillSwitch) {
            val started = JarvisVoiceController.startService(context, localSettings.wakeWord)
            scope.launch { onboardingPreferences.setBackgroundListeningEnabled(started) }
        }
    }

    val isWakeListening = wakeStatus is WakeWordServiceStatus.Listening || wakeStatus is WakeWordServiceStatus.Triggered
    val orbMode = when {
        localSettings.privacyKillSwitch -> OrbVisualMode.ERROR
        wakeStatus is WakeWordServiceStatus.Listening -> OrbVisualMode.LISTENING
        wakeStatus is WakeWordServiceStatus.Triggered -> OrbVisualMode.THINKING
        wakeStatus is WakeWordServiceStatus.Error -> OrbVisualMode.ERROR
        else -> OrbVisualMode.IDLE
    }

    val statusText = when {
        localSettings.privacyKillSwitch -> "PRIVACY LOCK ACTIVE"
        wakeStatus is WakeWordServiceStatus.Listening -> "LISTENING FOR \"${localSettings.wakeWord}\""
        wakeStatus is WakeWordServiceStatus.Triggered -> "WAKE DETECTED"
        wakeStatus is WakeWordServiceStatus.Error -> "MIC SERVICE STOPPED"
        else -> "STANDBY • TAP TO ACTIVATE"
    }

    val statusColor = when {
        localSettings.privacyKillSwitch || wakeStatus is WakeWordServiceStatus.Error -> MaterialTheme.colorScheme.error
        isWakeListening -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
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
                icon = if (isWakeListening) Icons.Rounded.GraphicEq else Icons.Rounded.MicOff
            )

            JarvisOrb(
                mode = orbMode,
                rmsLevel = wakeRms,
                size = 216.dp,
                icon = Icons.Rounded.Mic,
                contentDescriptionText = "Open Voice HUD",
                onClick = onOpenVoice,
                modifier = Modifier.testTag("dashboard_orb_button")
            )

            // Truthful foreground wake-word toggle
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background Wake-Word (\"${localSettings.wakeWord}\")",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = when (val s = wakeStatus) {
                                is WakeWordServiceStatus.Listening -> "Microphone foreground service running with active notification."
                                is WakeWordServiceStatus.Error -> s.message
                                is WakeWordServiceStatus.Triggered -> "Last command: \"${s.command}\""
                                WakeWordServiceStatus.Stopped -> "Stopped — Android requires foreground notification while listening."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = isWakeListening,
                        enabled = !localSettings.privacyKillSwitch,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                JarvisVoiceController.stopService(context)
                                scope.launch { onboardingPreferences.setBackgroundListeningEnabled(false) }
                            } else {
                                val perms = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                    PackageManager.PERMISSION_GRANTED
                                if (micOk) {
                                    val started = JarvisVoiceController.startService(context, localSettings.wakeWord)
                                    scope.launch { onboardingPreferences.setBackgroundListeningEnabled(started) }
                                } else {
                                    permissionLauncher.launch(perms)
                                }
                            }
                        },
                        modifier = Modifier.testTag("wake_word_service_switch")
                    )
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

            // Command Deck Grid (6 real destinations covering the 9-screen architecture)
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
                    subtitle = "Continuous talk",
                    icon = Icons.Rounded.GraphicEq,
                    onClick = onOpenVoice,
                    modifier = Modifier.weight(1f).testTag("tile_voice")
                )
                DashboardTile(
                    title = "Screen Intel",
                    subtitle = "One-shot OCR & AI",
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
                    subtitle = "Gmail, Cal, Shop",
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
                    subtitle = "Perms & privacy",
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
