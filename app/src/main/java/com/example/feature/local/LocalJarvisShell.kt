package com.example.feature.local

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.WakeLaunchRequest
import com.example.core.ai.LocalDeviceCommandRouter
import com.example.core.speech.SpeechListenState
import com.example.di.AppContainer
import com.example.feature.automation.TaskExecutionScreen
import com.example.feature.common.HudStatusPill
import com.example.feature.common.JarvisOrb
import com.example.feature.common.OrbVisualMode
import com.example.feature.dashboard.JarvisDashboardScreen
import com.example.feature.services.ConnectedServicesScreen
import com.example.feature.settings.PermissionsSecurityScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private enum class LocalTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    HOME("local_home", "Home", Icons.Rounded.SpaceDashboard),
    COMMAND("local_command", "Voice", Icons.Rounded.GraphicEq),
    TASKS("local_tasks", "Tasks", Icons.Rounded.AccountTree),
    SERVICES("local_services", "Services", Icons.Rounded.Hub),
    SECURITY("local_security", "Security", Icons.Rounded.Shield)
}

private data class LocalLogEntry(
    val sender: String,
    val text: String,
    val detail: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalJarvisShell(
    container: AppContainer,
    wakeLaunchFlow: StateFlow<WakeLaunchRequest>,
    onWakeHandled: () -> Unit,
    diagnostics: com.example.core.firebase.FirebaseDiagnosticReport? = null
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val wakeRequest by wakeLaunchFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    val entries = remember {
        mutableStateListOf(
            LocalLogEntry(
                sender = "JARVIS",
                text = "Running in on-device mode. Tap the orb or type commands like \"open YouTube\", \"battery status\", \"set alarm in 10 minutes\", or \"open Wi-Fi settings\"."
            )
        )
    }
    var lastOutcome by remember { mutableStateOf<String?>(null) }
    var autoListenNonce by remember { mutableStateOf(0L) }

    fun navigateTab(route: String) {
        navController.navigate(route) {
            popUpTo(LocalTab.HOME.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun executeLocalCommand(rawText: String, speakReply: Boolean = true) {
        val clean = rawText.trim()
        if (clean.isBlank()) return
        entries.add(LocalLogEntry(sender = "You", text = clean))
        val plan = LocalDeviceCommandRouter.route(clean)
        entries.add(LocalLogEntry(sender = "JARVIS", text = plan.spokenReply))
        if (speakReply) {
            container.speechOutput.speak(plan.spokenReply, pitch = 0.94f, rate = 1.0f)
        }
        if (plan.steps.isNotEmpty()) {
            scope.launch {
                val results = container.automationEngine.executePlan(clean, plan.steps)
                val summary = results.joinToString(" • ")
                lastOutcome = summary
                entries.add(LocalLogEntry(sender = "System", text = summary))
            }
        }
    }

    LaunchedEffect(wakeRequest.token) {
        if (wakeRequest.openVoiceHud && wakeRequest.token > 0L) {
            navigateTab(LocalTab.COMMAND.route)
            if (wakeRequest.command.isNotBlank()) {
                executeLocalCommand(wakeRequest.command)
            } else if (wakeRequest.autoListen) {
                autoListenNonce = wakeRequest.token
            }
            onWakeHandled()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        LocalTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentRoute == tab.route,
                                onClick = { navigateTab(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.testTag("local_nav_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        LocalTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = currentRoute == tab.route,
                                onClick = { navigateTab(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("local_rail_${tab.route}")
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (showDiagnosticsDialog && diagnostics != null) {
                        AlertDialog(
                            onDismissRequest = { showDiagnosticsDialog = false },
                            icon = { Icon(Icons.Rounded.BugReport, contentDescription = null) },
                            title = { Text("Cloud AI Diagnostics") },
                            text = {
                                Text(
                                    com.example.core.firebase.FirebaseDiagnostics.formatReport(diagnostics),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = { showDiagnosticsDialog = false },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) { Text("Close") }
                            }
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        onClick = { if (diagnostics != null) showDiagnosticsDialog = true },
                        modifier = Modifier.fillMaxWidth().testTag("local_mode_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OfflineBolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = diagnostics?.summaryReason
                                    ?: "On-Device Mode • Add google-services.json to enable Cloud AI & Sign-In",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 2,
                                modifier = Modifier.weight(1f)
                            )
                            if (diagnostics != null) {
                                Text(
                                    text = "Details",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = LocalTab.HOME.route,
                        modifier = Modifier.weight(1f)
                    ) {
                        composable(LocalTab.HOME.route) {
                            JarvisDashboardScreen(
                                deviceController = container.deviceController,
                                automationEngine = container.automationEngine,
                                onboardingPreferences = container.onboardingPreferences,
                                permissionMonitor = container.permissionMonitor,
                                googleWorkspaceOAuth = container.googleWorkspaceOAuth,
                                onOpenVoice = { navigateTab(LocalTab.COMMAND.route) },
                                onOpenChat = { navigateTab(LocalTab.COMMAND.route) },
                                onOpenTasks = { navigateTab(LocalTab.TASKS.route) },
                                onOpenScreenIntel = {
                                    lastOutcome = "Screen Intelligence requires Firebase AI Logic (google-services.json)."
                                    navigateTab(LocalTab.COMMAND.route)
                                },
                                onOpenServices = { navigateTab(LocalTab.SERVICES.route) },
                                onOpenSecurity = { navigateTab(LocalTab.SECURITY.route) }
                            )
                        }
                        composable(LocalTab.COMMAND.route) {
                            LocalVoiceCommandScreen(
                                container = container,
                                entries = entries,
                                lastOutcome = lastOutcome,
                                autoListenNonce = autoListenNonce,
                                onSubmit = { text -> executeLocalCommand(text) },
                                onOpenTasks = { navigateTab(LocalTab.TASKS.route) }
                            )
                        }
                        composable(LocalTab.TASKS.route) {
                            TaskExecutionScreen(
                                automationEngine = container.automationEngine,
                                localRepository = container.localRepository,
                                onBack = { navigateTab(LocalTab.HOME.route) }
                            )
                        }
                        composable(LocalTab.SERVICES.route) {
                            ConnectedServicesScreen(
                                container = container,
                                onBack = { navigateTab(LocalTab.HOME.route) }
                            )
                        }
                        composable(LocalTab.SECURITY.route) {
                            PermissionsSecurityScreen(
                                permissionMonitor = container.permissionMonitor,
                                onboardingPreferences = container.onboardingPreferences,
                                localRepository = container.localRepository,
                                automationEngine = container.automationEngine,
                                onBack = { navigateTab(LocalTab.HOME.route) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalVoiceCommandScreen(
    container: AppContainer,
    entries: List<LocalLogEntry>,
    lastOutcome: String?,
    autoListenNonce: Long,
    onSubmit: (String) -> Unit,
    onOpenTasks: () -> Unit
) {
    val context = LocalContext.current
    val listenState by container.speechInput.state.collectAsStateWithLifecycle()
    val partialText by container.speechInput.partialText.collectAsStateWithLifecycle()
    val rms by container.speechInput.rmsLevel.collectAsStateWithLifecycle()
    val isSpeaking by container.speechOutput.isSpeaking.collectAsStateWithLifecycle()
    var typed by remember { mutableStateOf("") }

    fun startListening() {
        container.speechOutput.stop()
        container.speechInput.startListening(
            onFinalResult = { spoken -> onSubmit(spoken) }
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
    }

    LaunchedEffect(autoListenNonce) {
        if (autoListenNonce > 0L) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                startListening()
            } else {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val orbMode = when {
        isSpeaking -> OrbVisualMode.SPEAKING
        listenState is SpeechListenState.Listening -> OrbVisualMode.LISTENING
        listenState is SpeechListenState.Error -> OrbVisualMode.ERROR
        else -> OrbVisualMode.IDLE
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HudStatusPill(
            label = when (listenState) {
                is SpeechListenState.Listening -> "LISTENING"
                is SpeechListenState.Error -> "MIC ERROR"
                else -> if (isSpeaking) "SPEAKING" else "LOCAL VOICE READY"
            },
            accentColor = when (orbMode) {
                OrbVisualMode.LISTENING -> MaterialTheme.colorScheme.tertiary
                OrbVisualMode.SPEAKING -> MaterialTheme.colorScheme.secondary
                OrbVisualMode.ERROR -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            },
            icon = if (orbMode == OrbVisualMode.LISTENING) Icons.Rounded.GraphicEq else Icons.Rounded.Mic
        )

        JarvisOrb(
            mode = orbMode,
            rmsLevel = rms,
            size = 152.dp,
            icon = if (isSpeaking) Icons.Rounded.VolumeUp else Icons.Rounded.Mic,
            contentDescriptionText = "Tap to speak local command",
            onClick = {
                when {
                    isSpeaking -> container.speechOutput.stop()
                    listenState is SpeechListenState.Listening -> container.speechInput.stopListening()
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED -> startListening()
                    else -> micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            modifier = Modifier.testTag("local_voice_orb")
        )

        if (partialText.isNotBlank()) {
            Text(
                text = partialText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (!lastOutcome.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = lastOutcome,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onOpenTasks,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) { Text("Tasks") }
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(entries.reversed()) { entry ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = when (entry.sender) {
                            "You" -> MaterialTheme.colorScheme.primaryContainer
                            "System" -> MaterialTheme.colorScheme.surfaceVariant
                            else -> MaterialTheme.colorScheme.surface
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = entry.sender,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(text = entry.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                placeholder = { Text("Try \"battery status\" or \"open YouTube\"") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("local_command_input")
            )
            IconButton(
                onClick = {
                    val cmd = typed
                    typed = ""
                    onSubmit(cmd)
                },
                enabled = typed.isNotBlank(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("local_command_send")
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send command")
            }
        }
    }
}
