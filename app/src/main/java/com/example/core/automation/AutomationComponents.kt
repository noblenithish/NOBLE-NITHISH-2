package com.example.core.automation

import android.util.Log
import com.example.core.ai.PlannedActionStep
import com.example.core.database.JarvisLocalRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Validates whether a registered action has the required Android permissions
 * or opt-in system access before execution.
 */
interface PermissionValidator {
    fun validate(action: RegisteredAction): String?
}

class DefaultPermissionValidator : PermissionValidator {
    override fun validate(action: RegisteredAction): String? = action.validatePermission()
}

/**
 * Manages explicit user approval gates for all consequential actions
 * (calls, SMS, emails, shopping, movie searches, or user-flagged steps).
 */
class ConfirmationManager {
    private val _pendingConfirmations = MutableStateFlow<List<PendingConfirmation>>(emptyList())
    val pendingConfirmations: StateFlow<List<PendingConfirmation>> = _pendingConfirmations.asStateFlow()

    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    suspend fun requestConfirmation(
        runId: String,
        step: PlannedActionStep
    ): Boolean {
        val confId = UUID.randomUUID().toString()
        val summary = buildString {
            append(step.title)
            if (step.target.isNotBlank()) append(" — Target: ${step.target}")
            if (step.detail.isNotBlank()) append("\n${step.detail}")
        }
        val deferred = CompletableDeferred<Boolean>()
        waiters[confId] = deferred
        _pendingConfirmations.update { current ->
            current + PendingConfirmation(
                id = confId,
                runId = runId,
                stepTitle = step.title,
                actionId = step.actionId,
                summary = summary
            )
        }
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            waiters.remove(confId)
            _pendingConfirmations.update { list -> list.filterNot { it.id == confId } }
            throw e
        }
    }

    fun approve(confirmationId: String) {
        waiters.remove(confirmationId)?.complete(true)
        _pendingConfirmations.update { list -> list.filterNot { it.id == confirmationId } }
    }

    fun deny(confirmationId: String) {
        waiters.remove(confirmationId)?.complete(false)
        _pendingConfirmations.update { list -> list.filterNot { it.id == confirmationId } }
    }

    fun cancelForRun(runId: String) {
        val matching = _pendingConfirmations.value.filter { it.runId == runId }
        matching.forEach { conf ->
            waiters.remove(conf.id)?.complete(false)
        }
        _pendingConfirmations.update { list -> list.filterNot { it.runId == runId } }
    }
}

/**
 * Tracks active and recent task runs, step state transitions, and cancellations.
 */
class TaskStateTracker(private val maxRetainedRuns: Int = 20) {
    private val _runs = MutableStateFlow<List<TaskRun>>(emptyList())
    val runs: StateFlow<List<TaskRun>> = _runs.asStateFlow()

    private val cancelledRuns = ConcurrentHashMap.newKeySet<String>()

    fun startRun(runId: String, userRequest: String, steps: List<TaskStepUi>) {
        val run = TaskRun(runId = runId, userRequest = userRequest, steps = steps)
        _runs.update { listOf(run) + it.take((maxRetainedRuns - 1).coerceAtLeast(1)) }
    }

    fun updateStep(runId: String, stepId: String, status: StepStatus, detail: String) {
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

    fun markCancelled(runId: String) {
        cancelledRuns.add(runId)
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

    fun isCancelled(runId: String): Boolean = cancelledRuns.contains(runId)

    fun finishRun(runId: String) {
        _runs.update { list ->
            list.map { run -> if (run.runId == runId) run.copy(isActive = false) else run }
        }
        cancelledRuns.remove(runId)
    }
}

/**
 * Executes a single validated action handler and persists the truthful result
 * into the local Room audit log. Never reports success unless the handler returns
 * [ActionResult.Completed].
 */
class ActionExecutor(private val localRepository: JarvisLocalRepository) {

    suspend fun execute(
        runId: String,
        userRequest: String,
        planned: PlannedActionStep,
        action: RegisteredAction,
        requiresConfirmation: Boolean
    ): ActionResult {
        val result = try {
            action.execute(planned)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Action ${planned.actionId} failed", e)
            ActionResult.Failed(e.localizedMessage ?: "Execution error.")
        }

        val (statusLabel, detail) = when (result) {
            is ActionResult.Completed -> StepStatus.COMPLETED.name to result.message
            is ActionResult.NeedsPermission -> StepStatus.NEEDS_PERMISSION.name to result.permissionHint
            is ActionResult.Unavailable -> "UNAVAILABLE" to result.reason
            is ActionResult.Failed -> StepStatus.FAILED.name to result.reason
        }
        localRepository.logStep(
            runId = runId,
            userRequest = userRequest,
            stepTitle = planned.title,
            actionId = planned.actionId,
            status = statusLabel,
            detail = detail,
            requiresConfirmation = requiresConfirmation
        )
        return result
    }

    private companion object {
        const val TAG = "ActionExecutor"
    }
}
