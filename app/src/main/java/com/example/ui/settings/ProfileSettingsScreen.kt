package com.example.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.database.JarvisLocalRepository
import com.example.data.local.JarvisLocalSettings
import com.example.data.local.LlmProviderOption
import com.example.data.local.OnboardingPreferences
import com.example.data.model.AiModelOption
import com.example.data.model.AppThemeMode
import com.example.ui.auth.signOut
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSettingsScreen(
    viewModel: SettingsViewModel,
    onboardingPreferences: OnboardingPreferences,
    localRepository: JarvisLocalRepository,
    onOpenPersonality: () -> Unit,
    onOpenServices: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenHistory: () -> Unit,
    onSignedOut: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs = state.preferences
    val localSettings by onboardingPreferences.localSettings.collectAsStateWithLifecycle(
        initialValue = JarvisLocalSettings()
    )
    val memories by localRepository.memories.collectAsStateWithLifecycle(initialValue = emptyList())

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var wakeWordDraft by remember(localSettings.wakeWord) { mutableStateOf(localSettings.wakeWord) }
    var showEditNameDialog by remember { mutableStateOf(false) }
    var showAddMemoryDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var localNotice by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.settings_title)) })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(id = R.drawable.img_jarvis_avatar),
                            contentDescription = stringResource(R.string.cd_jarvis_avatar),
                            modifier = Modifier.size(52.dp).clip(CircleShape)
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.profile?.displayName?.ifBlank { "JARVIS User" } ?: "JARVIS User",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = state.profile?.email.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { showEditNameDialog = true },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("edit_name_button")
                        ) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Edit display name")
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onOpenPersonality,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("open_personality_button")
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Customize Personality & Voice (${prefs.resolvedPreset().displayName})")
                    }
                }
            }

            // Quick navigation to system screens
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenServices,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("settings_services_button")
                ) {
                    Icon(Icons.Rounded.Hub, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Services")
                }
                OutlinedButton(
                    onClick = onOpenSecurity,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("settings_security_button")
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Security")
                }
                OutlinedButton(
                    onClick = onOpenHistory,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("settings_history_button")
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("History")
                }
            }

            (localNotice ?: state.statusMessage)?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        IconButton(
                            onClick = {
                                localNotice = null
                                viewModel.clearStatus()
                            },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            state.error?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        IconButton(
                            onClick = viewModel::clearStatus,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            // Wake-word customization
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Wake-Word Activation", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Phrase recognized by the foreground microphone service (default: JARVIS).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = wakeWordDraft,
                            onValueChange = { wakeWordDraft = it },
                            label = { Text("Wake Word") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("wake_word_input")
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    onboardingPreferences.setWakeWord(wakeWordDraft)
                                    localNotice = "Wake word updated to \"${wakeWordDraft.trim().uppercase().ifBlank { "JARVIS" }}\"."
                                }
                            },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("save_wake_word_button")
                        ) {
                            Text("Save")
                        }
                    }
                }
            }

            // LLM Provider Abstraction
            Text("LLM Provider", style = MaterialTheme.typography.titleMedium)
            LlmProviderOption.entries.forEach { provider ->
                val selected = localSettings.llmProvider == provider
                Card(
                    onClick = {
                        if (provider.isAvailableNow) {
                            scope.launch { onboardingPreferences.setLlmProvider(provider) }
                        } else {
                            localNotice = "Custom backend proxy requires a hosted server URL before activation."
                        }
                    },
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selected,
                            enabled = provider.isAvailableNow,
                            onClick = {
                                if (provider.isAvailableNow) {
                                    scope.launch { onboardingPreferences.setLlmProvider(provider) }
                                }
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(provider.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                provider.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Text("Gemini AI Model", style = MaterialTheme.typography.titleMedium)
            AiModelOption.entries.forEach { option ->
                val selected = prefs.resolvedModel() == option
                Card(
                    onClick = { viewModel.updatePreferences { it.copy(aiModel = option.modelId) } },
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = { viewModel.updatePreferences { it.copy(aiModel = option.modelId) } }
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(option.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                option.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Long-term memory controls (Room)
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Long-Term Memory (Local)", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Stored on-device in Room and included in AI planning when enabled.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = localSettings.useLongTermMemory,
                            onCheckedChange = { enabled ->
                                scope.launch { onboardingPreferences.setUseLongTermMemory(enabled) }
                            },
                            modifier = Modifier.testTag("memory_enabled_switch")
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { showAddMemoryDialog = true },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("add_memory_button")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add Memory")
                        }
                        if (memories.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        localRepository.clearAllMemories()
                                        localNotice = "All local memory entries cleared."
                                    }
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Clear All")
                            }
                        }
                    }

                    if (memories.isEmpty()) {
                        Text(
                            "No saved memory entries yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        memories.forEach { entry ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = entry.enabled,
                                        onCheckedChange = { checked ->
                                            scope.launch { localRepository.setMemoryEnabled(entry.id, checked) }
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.label, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "${entry.value} • ${entry.category}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { scope.launch { localRepository.deleteMemory(entry.id) } },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete memory")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                AppThemeMode.entries.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = prefs.resolvedThemeMode() == mode,
                        onClick = { viewModel.updatePreferences { it.copy(themeMode = mode.name) } },
                        shape = SegmentedButtonDefaults.itemShape(idx, AppThemeMode.entries.size)
                    ) {
                        Text(mode.label)
                    }
                }
            }

            HorizontalDivider()
            OutlinedButton(
                onClick = { showClearConfirmDialog = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("clear_history_button")
            ) {
                Icon(Icons.Rounded.DeleteSweep, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Clear Conversation History")
            }

            Button(
                onClick = {
                    signOut(
                        credentialManager = credentialManager,
                        scope = scope,
                        onSignOutComplete = onSignedOut
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("sign_out_button")
            ) {
                Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Sign Out")
            }
        }
    }

    if (showEditNameDialog) {
        var nameDraft by remember { mutableStateOf(state.profile?.displayName.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showEditNameDialog = false },
            title = { Text("Update Display Name") },
            text = {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text("Your Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateDisplayName(nameDraft)
                        showEditNameDialog = false
                    },
                    enabled = nameDraft.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditNameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showAddMemoryDialog) {
        var labelDraft by remember { mutableStateOf("") }
        var valueDraft by remember { mutableStateOf("") }
        var categoryDraft by remember { mutableStateOf("Preference") }
        AlertDialog(
            onDismissRequest = { showAddMemoryDialog = false },
            title = { Text("Add Long-Term Memory") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = labelDraft,
                        onValueChange = { labelDraft = it },
                        label = { Text("Label (e.g., Favorite Cinema)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = valueDraft,
                        onValueChange = { valueDraft = it },
                        label = { Text("Value") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = categoryDraft,
                        onValueChange = { categoryDraft = it },
                        label = { Text("Category") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            localRepository.addOrUpdateMemory(labelDraft, valueDraft, categoryDraft, source = "USER")
                        }
                        showAddMemoryDialog = false
                    },
                    enabled = labelDraft.isNotBlank() && valueDraft.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddMemoryDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("Clear Conversation History?") },
            text = { Text("This permanently deletes all saved chat and voice transcripts from your cloud workspace.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearConversationHistory()
                        showClearConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Clear All") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) { Text("Cancel") }
            }
        )
    }
}

