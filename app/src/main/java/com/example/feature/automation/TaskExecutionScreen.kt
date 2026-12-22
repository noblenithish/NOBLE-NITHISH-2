package com.example.feature.automation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.automation.AutomationEngine
import com.example.core.automation.StepStatus
import com.example.core.database.JarvisLocalRepository
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskExecutionScreen(
    automationEngine: AutomationEngine,
    localRepository: JarvisLocalRepository,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val runs by automationEngine.runs.collectAsStateWithLifecycle()
    val confirmations by automationEngine.pendingConfirmations.collectAsStateWithLifecycle()
    val logs by localRepository.executionLogs.collectAsStateWithLifecycle(initialValue = emptyList())
    val timeFormat = remember { SimpleDateFormat("MMM d • HH:mm:ss", Locale.getDefault()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tasks_execution_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("tasks_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (logs.isNotEmpty()) {
                        IconButton(
                            onClick = { scope.launch { localRepository.clearExecutionLogs() } },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("clear_logs_button")
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear execution logs")
                        }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (confirmations.isNotEmpty()) {
                item {
                    Text(
                        "PENDING CONFIRMATIONS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                items(confirmations, key = { it.id }) { conf ->
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                conf.stepTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                conf.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { automationEngine.approveConfirmation(conf.id) },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("approve_${conf.id}")
                                ) { Text("Approve") }
                                OutlinedButton(
                                    onClick = { automationEngine.denyConfirmation(conf.id) },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("deny_${conf.id}")
                                ) { Text("Deny") }
                            }
                        }
                    }
                }
            }

            if (runs.isNotEmpty()) {
                item {
                    Text(
                        "SESSION TASK RUNS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                items(runs, key = { it.runId }) { run ->
                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    run.userRequest,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                if (run.isActive) {
                                    TextButton(
                                        onClick = { automationEngine.cancelRun(run.runId) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) { Text("Cancel") }
                                }
                            }
                            run.steps.forEach { step ->
                                val statusColor = when (step.status) {
                                    StepStatus.COMPLETED -> MaterialTheme.colorScheme.tertiary
                                    StepStatus.FAILED, StepStatus.NEEDS_PERMISSION -> MaterialTheme.colorScheme.error
                                    StepStatus.AWAITING_CONFIRMATION -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.primary
                                }
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(
                                        imageVector = when (step.status) {
                                            StepStatus.COMPLETED -> Icons.Rounded.CheckCircle
                                            StepStatus.FAILED, StepStatus.NEEDS_PERMISSION -> Icons.Rounded.ErrorOutline
                                            StepStatus.AWAITING_CONFIRMATION -> Icons.Rounded.HourglassTop
                                            StepStatus.CANCELLED -> Icons.Rounded.Cancel
                                            else -> Icons.Rounded.RadioButtonChecked
                                        },
                                        contentDescription = step.status.name,
                                        tint = statusColor,
                                        modifier = Modifier.size(18.dp).padding(top = 2.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            "${step.title} (${step.status.name})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = statusColor
                                        )
                                        if (step.detail.isNotBlank()) {
                                            Text(
                                                step.detail,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    "PERSISTED EXECUTION AUDIT LOG (ROOM)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (logs.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Rounded.AccountTree,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text("No executed actions yet", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Ask JARVIS to \"Open YouTube\", \"Check battery\", \"Remind me in 15 min\", or \"Plan my evening\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(logs, key = { it.id }) { log ->
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(log.stepTitle, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    log.status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (log.status == "COMPLETED") MaterialTheme.colorScheme.tertiary
                                    else MaterialTheme.colorScheme.secondary
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                log.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${log.actionId} • ${timeFormat.format(Date(log.timestamp))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}
