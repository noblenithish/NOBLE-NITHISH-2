package com.example.ui.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.accessibility.JarvisAccessibilityBridge
import com.example.core.ai.LlmProvider
import com.example.core.ai.LocalDeviceCommandRouter
import com.example.core.ai.PlannerRequestContext
import com.example.core.automation.AutomationEngine
import com.example.core.database.JarvisLocalRepository
import com.example.core.speech.SpeechOutputService
import com.example.data.local.OnboardingPreferences
import com.example.data.model.AiModelOption
import com.example.data.model.AssistantPreferences
import com.example.data.model.ChatMessage
import com.example.data.model.MessageSender
import com.example.data.model.MessageSource
import com.example.data.model.PersonalityPreset
import com.example.data.repository.AssistantRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.PreferencesRepository
import com.example.data.repository.UserProfileRepository
import com.example.integration.android.AndroidDeviceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class ChatUiState(
    val activeConversationId: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val streamingReply: String? = null,
    val assistantName: String = "JARVIS",
    val presetLabel: String = PersonalityPreset.CLASSIC_JARVIS.displayName,
    val modelLabel: String = AiModelOption.GEMINI_FLASH.label,
    val isThinking: Boolean = false,
    val lastExecutionNotice: String? = null,
    val error: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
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
    private val speechOutput: SpeechOutputService
) : ViewModel() {

    private val activeConvId = MutableStateFlow<String?>(null)
    private val isThinking = MutableStateFlow(false)
    private val streamingText = MutableStateFlow<String?>(null)
    private val lastExecutionNotice = MutableStateFlow<String?>(null)
    private val error = MutableStateFlow<String?>(null)

    private val openTaskCount = assistantRepository.observeTasks(userId)
        .map { list -> list.count { !it.isCompleted } }
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val activeReminderCount = assistantRepository.observeReminders(userId)
        .map { list -> list.count { !it.isDone } }
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val messagesFlow = activeConvId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList())
        else chatRepository.observeMessages(userId, id)
            .catch { err ->
                Log.w(TAG, "Error observing chat messages", err)
                error.value = err.message ?: "Failed to load messages."
                emit(emptyList())
            }
    }

    private val preferencesFlow = preferencesRepository.observePreferences(userId)
        .catch { emit(AssistantPreferences(userId = userId)) }

    val uiState: StateFlow<ChatUiState> = combine(
        activeConvId,
        messagesFlow,
        preferencesFlow,
        streamingText,
        isThinking,
        lastExecutionNotice,
        error
    ) { values ->
        val convId = values[0] as String?
        @Suppress("UNCHECKED_CAST")
        val msgs = values[1] as List<ChatMessage>
        val prefs = values[2] as AssistantPreferences
        val stream = values[3] as String?
        val thinking = values[4] as Boolean
        val notice = values[5] as String?
        val err = values[6] as String?

        ChatUiState(
            activeConversationId = convId,
            messages = msgs,
            streamingReply = stream,
            assistantName = prefs.assistantName,
            presetLabel = prefs.resolvedPreset().displayName,
            modelLabel = prefs.resolvedModel().label,
            isThinking = thinking,
            lastExecutionNotice = notice,
            error = err
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    fun selectConversation(conversationId: String) {
        activeConvId.value = conversationId
        streamingText.value = null
        lastExecutionNotice.value = null
        error.value = null
    }

    fun startNewConversation() {
        activeConvId.value = null
        streamingText.value = null
        lastExecutionNotice.value = null
        error.value = null
    }

    fun clearError() {
        error.value = null
    }

    fun clearExecutionNotice() {
        lastExecutionNotice.value = null
    }

    fun speakMessage(text: String) {
        viewModelScope.launch {
            val prefs = preferencesRepository.getPreferencesOrDefault(userId)
            speechOutput.speak(text, prefs.voicePitch.toFloat(), prefs.voiceRate.toFloat())
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isBlank() || isThinking.value) return

        viewModelScope.launch {
            error.value = null
            streamingText.value = null
            lastExecutionNotice.value = null
            isThinking.value = true

            try {
                val localSettings = onboardingPreferences.localSettings.first()
                if (localSettings.privacyKillSwitch) {
                    error.value = "Privacy Kill-Switch is active. Disable it in Permissions & Security to resume."
                    isThinking.value = false
                    return@launch
                }

                val convId = activeConvId.value ?: run {
                    val created = chatRepository.createConversation(userId, text.take(48))
                    created.getOrThrow().also { activeConvId.value = it }
                }

                chatRepository.appendMessage(
                    userId = userId,
                    conversationId = convId,
                    sender = MessageSender.USER,
                    content = text,
                    source = MessageSource.TEXT
                ).getOrThrow()

                val prefs = preferencesRepository.getPreferencesOrDefault(userId)
                val fastPlan = LocalDeviceCommandRouter.tryFastRoute(text)
                if (fastPlan != null) {
                    chatRepository.appendMessage(
                        userId = userId,
                        conversationId = convId,
                        sender = MessageSender.ASSISTANT,
                        content = fastPlan.spokenReply,
                        source = MessageSource.TEXT,
                        actionBadge = "Instant on-device action"
                    )
                    if (fastPlan.steps.isNotEmpty()) {
                        launch {
                            val outcomes = automationEngine.executePlan(text, fastPlan.steps)
                            if (outcomes.isNotEmpty()) {
                                lastExecutionNotice.value = outcomes.joinToString(" • ")
                            }
                        }
                    }
                    return@launch
                }

                val profile = userProfileRepository.observeProfile(userId).catch { emit(null) }.firstOrNull()
                val history = chatRepository.getRecentMessages(userId, convId, limit = 10).dropLast(1)
                val memories = if (localSettings.useLongTermMemory) {
                    localRepository.getEnabledMemories()
                } else emptyList()
                val screenSummary = if (JarvisAccessibilityBridge.connected.value) {
                    JarvisAccessibilityBridge.captureSnapshot(privacyKillSwitchActive = false)?.summaryText.orEmpty()
                } else ""

                val plan = llmProvider.planAndRespond(
                    prompt = text,
                    context = PlannerRequestContext(
                        userName = profile?.displayName ?: "User",
                        preferences = prefs,
                        recentHistory = history,
                        memories = memories,
                        openTaskCount = openTaskCount.value,
                        upcomingReminderCount = activeReminderCount.value,
                        batteryPercent = deviceController.getTelemetry().batteryPercent,
                        availableActionsCatalog = automationEngine.catalogText(),
                        screenContextSummary = screenSummary
                    )
                )

                if (localSettings.useLongTermMemory &&
                    !plan.memorySuggestionLabel.isNullOrBlank() &&
                    !plan.memorySuggestionValue.isNullOrBlank()
                ) {
                    localRepository.addOrUpdateMemory(
                        label = plan.memorySuggestionLabel,
                        value = plan.memorySuggestionValue,
                        category = "Learned",
                        source = "CHAT"
                    )
                }

                val badge = if (plan.steps.isNotEmpty()) {
                    "${plan.steps.size} action step(s) planned"
                } else null

                chatRepository.appendMessage(
                    userId = userId,
                    conversationId = convId,
                    sender = MessageSender.ASSISTANT,
                    content = plan.assistantReply,
                    source = MessageSource.TEXT,
                    actionBadge = badge
                ).getOrThrow()

                if (plan.steps.isNotEmpty()) {
                    launch {
                        val outcomes = automationEngine.executePlan(text, plan.steps)
                        if (outcomes.isNotEmpty()) {
                            lastExecutionNotice.value = outcomes.joinToString(" • ")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Chat planning failed", e)
                streamingText.value = null
                error.value = e.localizedMessage ?: "Unable to reach JARVIS AI right now."
            } finally {
                isThinking.value = false
            }
        }
    }

    private companion object {
        const val TAG = "ChatViewModel"
    }
}
