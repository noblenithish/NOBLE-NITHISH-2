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
    private val localRepository: JarvisLocalRepository
) {
    private val _runs = MutableStateFlow<List<TaskRun>>(emptyList())
    val runs: StateFlow<List<TaskRun>> = _runs.asStateFlow()

    private val _pendingConfirmations = MutableStateFlow<List<PendingConfirmation>>(emptyList())
    val pendingConfirmations: StateFlow<List<PendingConfirmation>> = _pendingConfirmations.asStateFlow()

    private val confirmationWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val cancelledRuns = ConcurrentHashMap.newKeySet<String>()

    fun catalogText(): String = registry.catalogText()

    fun approveConfirmation(confirmationId: String) {
        confirmationWaiters.remove(confirmationId)?.complete(true)
        _pendingConfirmations.update { list -> list.filterNot { it.id == confirmationId } }
    }

    fun denyConfirmation(confirmationId: String) {
        confirmationWaiters.remove(confirmationId)?.complete(false)
        _pendingConfirmations.update { list -> list.filterNot { it.id == confirmationId } }
    }

    fun cancelRun(runId: String) {
        cancelledRuns.add(runId)
        val toCancel = _pendingConfirmations.value.filter { it.runId == runId }
        toCancel.forEach { conf ->
            confirmationWaiters.remove(conf.id)?.complete(false)
        }
        _pendingConfirmations.update { list -> list.filterNot { it.runId == runId } }
        _runs.update { list ->
            list.map { run ->
                if (run.runId == runId) {
                    run.copy(
                        isActive = false,
                        isCancelled = true,
                        steps = run.steps.map { step ->
                            if (step.status == StepStatus.PENDING || step.status == StepStatus.AWAITING_CONFIRMATION) {
                                step.copy(status = StepStatus.CANCELLED, detail = "Cancelled by user.")
                            } else step
                        }
                    )
                } else run
            }
        }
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
        val run = TaskRun(runId = runId, userRequest = userRequest, steps = initialSteps)
        _runs.update { listOf(run) + it.take(19) }

        val outcomes = mutableListOf<String>()

        for ((index, planned) in plannedSteps.withIndex()) {
            val stepId = initialSteps[index].id
            if (cancelledRuns.contains(runId)) {
                updateStep(runId, stepId, StepStatus.CANCELLED, "Cancelled by user.")
                localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "CANCELLED", "Cancelled by user.")
                outcomes.add("${planned.title}: cancelled")
                continue
            }

            val action = registry.get(planned.actionId)
            if (action == null) {
                val msg = "Action '${planned.actionId}' is not registered."
                updateStep(runId, stepId, StepStatus.FAILED, msg)
                localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "FAILED", msg)
                outcomes.add("${planned.title}: unavailable")
                continue
            }

            // 1. Permission validation
            val missingPerm = action.validatePermission()
            if (missingPerm != null) {
                updateStep(runId, stepId, StepStatus.NEEDS_PERMISSION, missingPerm)
                localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "NEEDS_PERMISSION", missingPerm)
                outcomes.add("${planned.title}: requires permission ($missingPerm)")
                continue
            }

            // 2. Explicit user confirmation gate for consequential actions
            val mustConfirm = planned.requiresConfirmation || action.consequentialByDefault
            if (mustConfirm) {
                val confId = UUID.randomUUID().toString()
                val summary = buildString {
                    append(planned.title)
                    if (planned.target.isNotBlank()) append(" — Target: ${planned.target}")
                    if (planned.detail.isNotBlank()) append("\n${planned.detail}")
                }
                val waiter = CompletableDeferred<Boolean>()
                confirmationWaiters[confId] = waiter
                _pendingConfirmations.update {
                    it + PendingConfirmation(
                        id = confId,
                        runId = runId,
                        stepTitle = planned.title,
                        actionId = planned.actionId,
                        summary = summary
                    )
                }
                updateStep(runId, stepId, StepStatus.AWAITING_CONFIRMATION, "Waiting for your approval...")
                val approved = waiter.await()
                if (!approved || cancelledRuns.contains(runId)) {
                    val reason = "Declined or cancelled before execution."
                    updateStep(runId, stepId, StepStatus.CANCELLED, reason)
                    localRepository.logStep(
                        runId, userRequest, planned.title, planned.actionId, "CANCELLED", reason, requiresConfirmation = true
                    )
                    outcomes.add("${planned.title}: declined")
                    continue
                }
            }

            // 3. Execute verified handler
            updateStep(runId, stepId, StepStatus.RUNNING, "Executing...")
            val result = try {
                action.execute(planned)
            } catch (e: Exception) {
                Log.e(TAG, "Action ${planned.actionId} failed", e)
                ActionResult.Failed(e.localizedMessage ?: "Execution error.")
            }

            when (result) {
                is ActionResult.Completed -> {
                    updateStep(runId, stepId, StepStatus.COMPLETED, result.message)
                    localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "COMPLETED", result.message, mustConfirm)
                    outcomes.add("${planned.title}: ${result.message}")
                }
                is ActionResult.NeedsPermission -> {
                    updateStep(runId, stepId, StepStatus.NEEDS_PERMISSION, result.permissionHint)
                    localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "NEEDS_PERMISSION", result.permissionHint, mustConfirm)
                    outcomes.add("${planned.title}: ${result.permissionHint}")
                }
                is ActionResult.Unavailable -> {
                    updateStep(runId, stepId, StepStatus.FAILED, result.reason)
                    localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "UNAVAILABLE", result.reason, mustConfirm)
                    outcomes.add("${planned.title}: ${result.reason}")
                }
                is ActionResult.Failed -> {
                    updateStep(runId, stepId, StepStatus.FAILED, result.reason)
                    localRepository.logStep(runId, userRequest, planned.title, planned.actionId, "FAILED", result.reason, mustConfirm)
                    outcomes.add("${planned.title}: ${result.reason}")
                }
            }
        }

        _runs.update { list ->
            list.map { r -> if (r.runId == runId) r.copy(isActive = false) else r }
        }
        cancelledRuns.remove(runId)
        return outcomes
    }

    private fun updateStep(runId: String, stepId: String, status: StepStatus, detail: String) {
        _runs.update { list ->
            list.map { run ->
                if (run.runId != runId) run
                else run.copy(
                    steps = run.steps.map { step ->
                        if (step.id == stepId) step.copy(status = status, detail = detail) else step
                    }
                )
            }
        }
    }

    private companion object {
        const val TAG = "AutomationEngine"
    }
}
