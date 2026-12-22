package com.example.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.feature.common.HudStatusPill
import com.example.feature.common.JarvisOrb
import com.example.feature.common.OrbVisualMode

@Composable
fun VoiceModeScreen(
    viewModel: VoiceViewModel,
    onOpenTaskExecution: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var commandDraft by remember { mutableStateOf("") }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            viewModel.onOrbTap()
        }
    }

    val orbMode = when {
        state.error != null && state.phase == VoiceOrbPhase.IDLE -> OrbVisualMode.ERROR
        state.phase == VoiceOrbPhase.LISTENING -> OrbVisualMode.LISTENING
        state.phase == VoiceOrbPhase.THINKING -> OrbVisualMode.THINKING
        state.phase == VoiceOrbPhase.SPEAKING -> OrbVisualMode.SPEAKING
        else -> OrbVisualMode.IDLE
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(stringResource(R.string.voice_title), style = MaterialTheme.typography.headlineMedium)
                Text(
                    "${state.assistantName.uppercase()} • WAKE: \"${state.wakeWord}\"",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.phase != VoiceOrbPhase.IDLE) {
                    FilledTonalIconButton(
                        onClick = viewModel::stopAllVoice,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("voice_stop_button")
                    ) {
                        Icon(Icons.Rounded.VolumeOff, contentDescription = "Stop voice")
                    }
                }
                FilterChip(
                    selected = state.handsFreeLoop,
                    onClick = viewModel::toggleHandsFree,
                    label = { Text(stringResource(R.string.voice_hands_free)) },
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.AllInclusive,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("voice_hands_free_chip")
                )
            }
        }

        HudStatusPill(
            label = when (state.phase) {
                VoiceOrbPhase.IDLE -> if (hasMicPermission) "STANDBY • TAP ORB TO SPEAK" else "MIC PERMISSION REQUIRED"
                VoiceOrbPhase.LISTENING -> "LISTENING..."
                VoiceOrbPhase.THINKING -> "SYNTHESIZING PLAN..."
                VoiceOrbPhase.SPEAKING -> "SPEAKING • TAP TO INTERRUPT"
            },
            accentColor = when (orbMode) {
                OrbVisualMode.ERROR -> MaterialTheme.colorScheme.error
                OrbVisualMode.LISTENING -> MaterialTheme.colorScheme.tertiary
                OrbVisualMode.SPEAKING -> MaterialTheme.colorScheme.secondary
                else -> MaterialTheme.colorScheme.primary
            },
            icon = if (state.phase == VoiceOrbPhase.LISTENING) Icons.Rounded.GraphicEq else Icons.Rounded.Mic
        )

        JarvisOrb(
            mode = orbMode,
            rmsLevel = state.rmsLevel,
            size = 248.dp,
            icon = if (state.phase == VoiceOrbPhase.LISTENING) Icons.Rounded.Stop else Icons.Rounded.Mic,
            contentDescriptionText = "Toggle Voice Interaction",
            onClick = {
                if (hasMicPermission || state.phase == VoiceOrbPhase.SPEAKING) {
                    viewModel.onOrbTap()
                } else {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            modifier = Modifier.testTag("voice_orb_button")
        )

        if (state.liveTranscript.isNotBlank()) {
            Text(
                text = "\"${state.liveTranscript}\"",
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 460.dp)
            )
        }

        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = state.lastAssistantReply,
                    style = MaterialTheme.typography.bodyLarge
                )
                state.error?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        AnimatedVisibility(visible = !state.lastActionSummary.isNullOrBlank()) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Action Status",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.lastActionSummary.orEmpty(),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = onOpenTaskExecution,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("voice_open_tasks_button")
                    ) {
                        Text("Open Task Execution & Approvals")
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .imePadding(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = commandDraft,
                onValueChange = { commandDraft = it },
                placeholder = { Text("Type a voice command...") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("voice_command_input")
            )
            FilledIconButton(
                onClick = {
                    val toSend = commandDraft
                    commandDraft = ""
                    viewModel.submitTypedOrWakeCommand(toSend)
                },
                enabled = commandDraft.isNotBlank() && state.phase != VoiceOrbPhase.THINKING,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("voice_command_send_button")
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Submit voice command")
            }
        }
    }
}

