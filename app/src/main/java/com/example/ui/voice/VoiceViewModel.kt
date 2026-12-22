package com.example.ui.voice

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.accessibility.JarvisAccessibilityBridge
import com.example.core.ai.LlmProvider
import com.example.core.ai.LocalDeviceCommandRouter
import com.example.core.ai.PlannerRequestContext
import com.example.core.automation.AutomationEngine
import com.example.core.database.JarvisLocalRepository
import com.example.core.speech.SpeechInputService
import com.example.core.speech.SpeechListenState
import com.example.core.speech.SpeechOutputService
import com.example.data.local.OnboardingPreferences
import com.example.data.model.AssistantPreferences
import com.example.data.model.MessageSender
import com.example.data.model.MessageSource
import com.example.data.repository.AssistantRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.PreferencesRepository
import com.example.data.repository.UserProfileRepository
import com.example.integration.android.AndroidDeviceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class VoiceOrbPhase { IDLE, LISTENING, THINKING, SPEAKING }

data class VoiceUiState(
    val assistantName: String = "JARVIS",
    val wakeWord: String = "JARVIS",
    val phase: VoiceOrbPhase = VoiceOrbPhase.IDLE,
    val liveTranscript: String = "",
    val lastAssistantReply: String = "Tap the orb or say \"JARVIS\" when background listening is active.",
    val lastActionSummary: String? = null,
    val rmsLevel: Float = 0f,
    val handsFreeLoop: Boolean = true,
    val error: String? = null
)

class VoiceViewModel(
    private val userId: String,
    private val userProfileRepository: UserProfileRepository,
    private val preferencesRepository: PreferencesRepository,
    private val chatRepository: ChatRepository,
    private val assistantRepository: AssistantRepository,
    private val llmProvider: LlmProvider,
    private val automationEngine: AutomationEngine,
    private val localRepository: JarvisLocalRepository,
    private val onboardingPreferences: OnboardingPreferences,
    private val deviceController: AndroidDeviceController,
    private val speechInput: SpeechInputService,
    private val speechOutput: SpeechOutputService
) : ViewModel() {

    private var voiceConversationId: String? = null
    private val thinking = MutableStateFlow(false)
    private val handsFree = MutableStateFlow(true)
    private val lastReply = MutableStateFlow("Tap the orb or speak naturally.")
    private val lastActionSummary = MutableStateFlow<String?>(null)
    private val localError = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            onboardingPreferences.localSettings.collect { local ->
                handsFree.value = local.handsFreeMode
            }
        }
    }

    private val preferencesFlow = preferencesRepository.observePreferences(userId)
        .catch { emit(AssistantPreferences(userId = userId)) }

    val uiState: StateFlow<VoiceUiState> = combine(
        speechInput.state,
        speechInput.partialText,
        speechInput.rmsLevel,
        speechOutput.isSpeaking,
        thinking,
        handsFree,
        lastReply,
        lastActionSummary,
        localError,
        preferencesFlow,
        onboardingPreferences.localSettings
    ) { values ->
        val listenState = values[0] as SpeechListenState
        val partial = values[1] as String
        val rms = values[2] as Float
        val speaking = values[3] as Boolean
        val isThinking = values[4] as Boolean
        val loop = values[5] as Boolean
        val reply = values[6] as String
        val actionSummary = values[7] as String?
        val err = values[8] as String?
        val prefs = values[9] as AssistantPreferences
        val local = values[10] as com.example.data.local.JarvisLocalSettings

        val phase = when {
            isThinking -> VoiceOrbPhase.THINKING
            speaking -> VoiceOrbPhase.SPEAKING
            listenState is SpeechListenState.Listening -> VoiceOrbPhase.LISTENING
            else -> VoiceOrbPhase.IDLE
        }

        VoiceUiState(
            assistantName = prefs.assistantName,
            wakeWord = local.wakeWord,
            phase = phase,
            liveTranscript = partial,
            lastAssistantReply = reply,
            lastActionSummary = actionSummary,
            rmsLevel = rms,
            handsFreeLoop = loop,
            error = err ?: (listenState as? SpeechListenState.Error)?.message
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VoiceUiState())

    fun toggleHandsFree() {
        val next = !handsFree.value
        handsFree.value = next
        viewModelScope.launch {
            onboardingPreferences.setHandsFreeMode(next)
        }
    }

    fun onOrbTap() {
        when (uiState.value.phase) {
            VoiceOrbPhase.LISTENING -> speechInput.stopListening()
            VoiceOrbPhase.SPEAKING -> {
                speechOutput.stop()
                startListening()
            }
            VoiceOrbPhase.IDLE -> startListening()
            VoiceOrbPhase.THINKING -> Unit
        }
    }

    fun stopAllVoice() {
        speechInput.stopListening()
        speechOutput.stop()
    }

    fun startListening() {
        localError.value = null
        speechOutput.stop()
        speechInput.startListening { spokenText ->
            handleSpokenInput(spokenText)
        }
    }

    fun triggerAutoListen() {
        viewModelScope.launch {
            val localSettings = onboardingPreferences.localSettings.first()
            if (localSettings.privacyKillSwitch) {
                localError.value = "Privacy Kill-Switch is active. Disable it in Security settings."
                return@launch
            }
            startListening()
        }
    }

    fun submitTypedOrWakeCommand(command: String) {
        val trimmed = command.trim()
        if (trimmed.isBlank()) {
            triggerAutoListen()
            return
        }
        handleSpokenInput(trimmed)
    }

    private fun handleSpokenInput(spokenText: String) {
        viewModelScope.launch {
            thinking.value = true
            localError.value = null
            lastActionSummary.value = null
            try {
                val localSettings = onboardingPreferences.localSettings.first()
                if (localSettings.privacyKillSwitch) {
                    thinking.value = false
                    localError.value = "Privacy Kill-Switch is active. Disable it in Permissions & Security to resume."
                    return@launch
                }

                val convId = voiceConversationId ?: run {
                    chatRepository.createConversation(userId, "Voice Session")
                        .getOrThrow()
                        .also { voiceConversationId = it }
                }

                chatRepository.appendMessage(
                    userId = userId,
                    conversationId = convId,
                    sender = MessageSender.USER,
                    content = spokenText,
                    source = MessageSource.VOICE
                ).getOrThrow()

                val prefs = preferencesRepository.getPreferencesOrDefault(userId)
                val fastPlan = LocalDeviceCommandRouter.tryFastRoute(spokenText)
                if (fastPlan != null) {
                    val replyText = fastPlan.spokenReply
                    lastReply.value = replyText
                    thinking.value = false
                    if (fastPlan.steps.isNotEmpty()) {
                        launch {
                            val outcomes = automationEngine.executePlan(spokenText, fastPlan.steps)
                            if (outcomes.isNotEmpty()) {
                                lastActionSummary.value = outcomes.joinToString("\n")
                            }
                        }
                    }
                    chatRepository.appendMessage(
                        userId = userId,
                        conversationId = convId,
                        sender = MessageSender.ASSISTANT,
                        content = replyText,
                        source = MessageSource.VOICE,
                        actionBadge = "Instant on-device action"
                    )
                    if (prefs.autoSpeakReplies) {
                        speechOutput.speak(
                            text = replyText,
                            pitch = prefs.voicePitch.toFloat(),
                            rate = prefs.voiceRate.toFloat()
                        )
                    }
                    return@launch
                }

                val profile = userProfileRepository.observeProfile(userId).catch { emit(null) }.firstOrNull()
                val openTasks = assistantRepository.observeTasks(userId).catch { emit(emptyList()) }
                    .first().count { !it.isCompleted }
                val activeReminders = assistantRepository.observeReminders(userId).catch { emit(emptyList()) }
                    .first().count { !it.isDone }
                val history = chatRepository.getRecentMessages(userId, convId, limit = 8).dropLast(1)
                val memories = if (localSettings.useLongTermMemory) {
                    localRepository.getEnabledMemories()
                } else emptyList()
                val screenSummary = if (JarvisAccessibilityBridge.connected.value) {
                    JarvisAccessibilityBridge.captureSnapshot(privacyKillSwitchActive = false)?.summaryText.orEmpty()
                } else ""

                val plan = llmProvider.planAndRespond(
                    prompt = spokenText,
                    context = PlannerRequestContext(
                        userName = profile?.displayName ?: "User",
                        preferences = prefs,
                        recentHistory = history,
                        memories = memories,
                        openTaskCount = openTasks,
                        upcomingReminderCount = activeReminders,
                        batteryPercent = deviceController.getTelemetry().batteryPercent,
                        availableActionsCatalog = automationEngine.catalogText(),
                        screenContextSummary = screenSummary
                    )
                )

                // Save memory suggestion if enabled
                if (localSettings.useLongTermMemory &&
                    !plan.memorySuggestionLabel.isNullOrBlank() &&
                    !plan.memorySuggestionValue.isNullOrBlank()
                ) {
                    localRepository.addOrUpdateMemory(
                        label = plan.memorySuggestionLabel,
                        value = plan.memorySuggestionValue,
                        category = "Learned",
                        source = "VOICE"
                    )
                }

                val replyText = plan.assistantReply
                lastReply.value = replyText
                thinking.value = false

                // Execute planned steps via AutomationEngine (confirmation gate pauses automatically)
                var badge: String? = null
                if (plan.steps.isNotEmpty()) {
                    launch {
                        val outcomes = automationEngine.executePlan(spokenText, plan.steps)
                        if (outcomes.isNotEmpty()) {
                            lastActionSummary.value = outcomes.joinToString("\n")
                        }
                    }
                    badge = "${plan.steps.size} action step(s) queued"
                }

                chatRepository.appendMessage(
                    userId = userId,
                    conversationId = convId,
                    sender = MessageSender.ASSISTANT,
                    content = replyText,
                    source = MessageSource.VOICE,
                    actionBadge = badge
                ).getOrThrow()

                if (prefs.autoSpeakReplies) {
                    speechOutput.speak(
                        text = replyText,
                        pitch = prefs.voicePitch.toFloat(),
                        rate = prefs.voiceRate.toFloat()
                    ) {
                        if (handsFree.value) {
                            viewModelScope.launch { startListening() }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Voice turn failed", e)
                localError.value = e.localizedMessage ?: "Voice AI request failed."
                thinking.value = false
            }
        }
    }

    override fun onCleared() {
        speechInput.stopListening()
        speechOutput.stop()
        super.onCleared()
    }

    private companion object {
        const val TAG = "VoiceViewModel"
    }
}
