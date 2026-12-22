package com.example.core.automation

import android.util.Log
import com.example.core.ai.PlannedActionStep
import com.example.core.database.JarvisLocalRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class StepStatus {
    PENDING,
    AWAITING_CONFIRMATION,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
    NEEDS_PERMISSION
}

sealed interface ActionResult {
    data class Completed(val message: String) : ActionResult
    data class Failed(val reason: String) : ActionResult
    data class NeedsPermission(val permissionHint: String) : ActionResult
    data class Unavailable(val reason: String) : ActionResult
}

data class RegisteredAction(
    val id: String,
    val description: String,
    val consequentialByDefault: Boolean = false,
    val validatePermission: () -> String? = { null },
    val execute: suspend (PlannedActionStep) -> ActionResult
)

data class TaskStepUi(
    val id: String,
    val title: String,
    val actionId: String,
    val target: String,
    val status: StepStatus,
    val detail: String,
    val requiresConfirmation: Boolean
)

data class TaskRun(
    val runId: String,
    val userRequest: String,
    val createdAt: Long = System.currentTimeMillis(),
    val isActive: Boolean = true,
    val isCancelled: Boolean = false,
    val steps: List<TaskStepUi> = emptyList()
)

data class PendingConfirmation(
    val id: String,
    val runId: String,
    val stepTitle: String,
    val actionId: String,
    val summary: String
)

class ActionRegistry {
    private val actions = linkedMapOf<String, RegisteredAction>()

    fun register(action: RegisteredAction) {
        actions[action.id] = action
    }

    fun get(id: String): RegisteredAction? = actions[id]

    fun catalogText(): String = actions.values.joinToString("\n") { action ->
        val gate = if (action.consequentialByDefault) " [confirm required]" else ""
        "- ${action.id}: ${action.description}$gate"
    }
}

class AutomationEngine(
    private val registry: ActionRegistry,
    private val localRepository: JarvisLocalRepository,
    private val permissionValidator: PermissionValidator = DefaultPermissionValidator(),
    private val confirmationManager: ConfirmationManager = ConfirmationManager(),
    private val taskStateTracker: TaskStateTracker = TaskStateTracker(),
    private val actionExecutor: ActionExecutor = ActionExecutor(localRepository)
) {
    val runs: StateFlow<List<TaskRun>> = taskStateTracker.runs
    val pendingConfirmations: StateFlow<List<PendingConfirmation>> = confirmationManager.pendingConfirmations

    fun catalogText(): String = registry.catalogText()

    fun approveConfirmation(confirmationId: String) {
        confirmationManager.approve(confirmationId)
    }

    fun denyConfirmation(confirmationId: String) {
        confirmationManager.deny(confirmationId)
    }

    fun cancelRun(runId: String) {
        taskStateTracker.markCancelled(runId)
        confirmationManager.cancelForRun(runId)
    }

    fun cancelAll() {
        taskStateTracker.runs.value
            .filter { it.isActive }
            .forEach { run -> cancelRun(run.runId) }
    }

    suspend fun executePlan(
        userRequest: String,
        plannedSteps: List<PlannedActionStep>
    ): List<String> {
        if (plannedSteps.isEmpty()) return emptyList()
        val runId = UUID.randomUUID().toString()
        val initialSteps = plannedSteps.mapIndexed { index, step ->
            TaskStepUi(
                id = "${runId}_$index",
                title = step.title,
                actionId = step.actionId,
                target = step.target,
                status = StepStatus.PENDING,
                detail = step.detail,
                requiresConfirmation = step.requiresConfirmation
            )
        }
        taskStateTracker.startRun(runId, userRequest, initialSteps)

        val outcomes = mutableListOf<String>()

        for ((index, planned) in plannedSteps.withIndex()) {
            val stepId = initialSteps[index].id
            if (taskStateTracker.isCancelled(runId)) {
                taskStateTracker.updateStep(runId, stepId, StepStatus.CANCELLED, "Cancelled by user.")
                localRepository.logStep(runId, userRequest, planned.title, planned.actionId, StepStatus.CANCELLED.name, "Cancelled by user.")
                outcomes.add("${planned.title}: cancelled")
                continue
            }

            val action = registry.get(planned.actionId)
            if (action == null) {
                val msg = "Action '${planned.actionId}' is not registered."
                taskStateTracker.updateStep(runId, stepId, StepStatus.FAILED, msg)
                localRepository.logStep(runId, userRequest, planned.title, planned.actionId, StepStatus.FAILED.name, msg)
                outcomes.add("${planned.title}: unavailable")
                continue
            }

            // 1. Permission validation
            val missingPerm = permissionValidator.validate(action)
            if (missingPerm != null) {
                taskStateTracker.updateStep(runId, stepId, StepStatus.NEEDS_PERMISSION, missingPerm)
                localRepository.logStep(runId, userRequest, planned.title, planned.actionId, StepStatus.NEEDS_PERMISSION.name, missingPerm)
                outcomes.add("${planned.title}: requires permission ($missingPerm)")
                continue
            }

            // 2. Explicit user confirmation gate for consequential actions
            val mustConfirm = planned.requiresConfirmation || action.consequentialByDefault
            if (mustConfirm) {
                taskStateTracker.updateStep(runId, stepId, StepStatus.AWAITING_CONFIRMATION, "Waiting for your approval...")
                val approved = confirmationManager.requestConfirmation(runId, planned)
                if (!approved || taskStateTracker.isCancelled(runId)) {
                    val reason = "Declined or cancelled before execution."
                    taskStateTracker.updateStep(runId, stepId, StepStatus.CANCELLED, reason)
                    localRepository.logStep(
                        runId, userRequest, planned.title, planned.actionId, StepStatus.CANCELLED.name, reason, requiresConfirmation = true
                    )
                    outcomes.add("${planned.title}: declined")
                    continue
                }
            }

            // 3. Execute verified handler and log truthful outcome
            taskStateTracker.updateStep(runId, stepId, StepStatus.RUNNING, "Executing...")
            var effectiveResult = actionExecutor.execute(
                runId = runId,
                userRequest = userRequest,
                planned = planned,
                action = action,
                requiresConfirmation = mustConfirm
            )
            if (effectiveResult is ActionResult.Failed &&
                effectiveResult.reason.startsWith(com.example.core.accessibility.JarvisAccessibilityBridge.SENSITIVE_PREFIX) &&
                !mustConfirm
            ) {
                val promptMsg = effectiveResult.reason.removePrefix(
                    com.example.core.accessibility.JarvisAccessibilityBridge.SENSITIVE_PREFIX
                ).trim()
                taskStateTracker.updateStep(runId, stepId, StepStatus.AWAITING_CONFIRMATION, promptMsg)
                val approved = confirmationManager.requestConfirmation(
                    runId,
                    planned.copy(detail = promptMsg, requiresConfirmation = true)
                )
                if (!approved || taskStateTracker.isCancelled(runId)) {
                    val reason = "Paused & declined before sensitive tap."
                    taskStateTracker.updateStep(runId, stepId, StepStatus.CANCELLED, reason)
                    localRepository.logStep(
                        runId, userRequest, planned.title, planned.actionId, StepStatus.CANCELLED.name, reason, requiresConfirmation = true
                    )
                    outcomes.add("${planned.title}: declined")
                    continue
                }
                taskStateTracker.updateStep(runId, stepId, StepStatus.RUNNING, "Confirmed — executing...")
                effectiveResult = actionExecutor.execute(
                    runId = runId,
                    userRequest = userRequest,
                    planned = planned.copy(requiresConfirmation = true),
                    action = action,
                    requiresConfirmation = true
                )
            }
            val result = effectiveResult

            when (result) {
                is ActionResult.Completed -> {
                    taskStateTracker.updateStep(runId, stepId, StepStatus.COMPLETED, result.message)
                    outcomes.add("${planned.title}: ${result.message}")
                }
                is ActionResult.NeedsPermission -> {
                    taskStateTracker.updateStep(runId, stepId, StepStatus.NEEDS_PERMISSION, result.permissionHint)
                    outcomes.add("${planned.title}: ${result.permissionHint}")
                }
                is ActionResult.Unavailable -> {
                    taskStateTracker.updateStep(runId, stepId, StepStatus.FAILED, result.reason)
                    outcomes.add("${planned.title}: ${result.reason}")
                }
                is ActionResult.Failed -> {
                    taskStateTracker.updateStep(runId, stepId, StepStatus.FAILED, result.reason)
                    outcomes.add("${planned.title}: ${result.reason}")
                }
            }
        }

        taskStateTracker.finishRun(runId)
        return outcomes
    }
}
