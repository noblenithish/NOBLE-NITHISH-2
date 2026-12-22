package com.example.core.ai

import android.util.Log
import com.example.data.model.AssistantPreferences
import com.example.data.model.ChatMessage
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val PRIMARY_MODEL_ID = "gemini-3.8-flash"
internal const val FALLBACK_MODEL_ID = "gemini-3.5-flash-lite"
internal const val PRIMARY_TIMEOUT_MS = 25_000L
internal const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

internal fun isTransientAiFailure(e: Exception): Boolean {
    if (e is RequestTimeoutException || e is QuotaExceededException) {
        return true
    }
    if (e is ServerException) {
        val message = e.message.orEmpty().lowercase()
        if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
            return false
        }
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }
    return false
}

data class AiRequestContext(
    val userName: String,
    val preferences: AssistantPreferences,
    val recentHistory: List<ChatMessage>,
    val openTaskCount: Int,
    val upcomingReminderCount: Int
)

sealed interface AiStreamEvent {
    data class Partial(val accumulatedText: String) : AiStreamEvent
    data class Complete(val fullText: String) : AiStreamEvent
}

interface JarvisAiService {
    fun streamReply(prompt: String, context: AiRequestContext): Flow<AiStreamEvent>
}

class FirebaseJarvisAiService : JarvisAiService {

    private var cachedKey: Pair<String, String>? = null
    private var cachedModel: GenerativeModel? = null
    private var cachedFallbackKey: Pair<String, String>? = null
    private var cachedFallbackModel: GenerativeModel? = null

    private fun buildModel(modelName: String, systemPrompt: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = if (modelName == FALLBACK_MODEL_ID) {
                        ThinkingLevel.MINIMAL
                    } else {
                        ThinkingLevel.LOW
                    }
                }
            },
            systemInstruction = content { text(systemPrompt) }
        )

    private fun getOrCreateModel(modelName: String, systemPrompt: String): GenerativeModel {
        val key = modelName to systemPrompt
        val existing = cachedModel
        if (existing != null && cachedKey == key) return existing
        return buildModel(modelName, systemPrompt).also {
            cachedKey = key
            cachedModel = it
        }
    }

    private fun getOrCreateFallbackModel(primaryModelId: String, systemPrompt: String): GenerativeModel {
        val fallbackId = if (primaryModelId == FALLBACK_MODEL_ID) PRIMARY_MODEL_ID else FALLBACK_MODEL_ID
        val key = fallbackId to systemPrompt
        val existing = cachedFallbackModel
        if (existing != null && cachedFallbackKey == key) return existing
        return buildModel(fallbackId, systemPrompt).also {
            cachedFallbackKey = key
            cachedFallbackModel = it
        }
    }

    override fun streamReply(prompt: String, context: AiRequestContext): Flow<AiStreamEvent> = flow {
        val prefs = context.preferences
        val systemPrompt = buildSystemPrompt(context)
        val modelName = prefs.resolvedModel().modelId
        val primary = getOrCreateModel(modelName, systemPrompt)
        val fallback = getOrCreateFallbackModel(modelName, systemPrompt)

        val historyContent: List<Content> = context.recentHistory
            .filter { it.content.isNotBlank() }
            .map { msg ->
                val role = if (msg.isUser()) "user" else "model"
                content(role) { text(msg.content) }
            }

        suspend fun streamWithModel(model: GenerativeModel, timeoutMs: Long): String {
            val chat = model.startChat(history = historyContent)
            val accumulated = StringBuilder()
            withTimeout(timeoutMs) {
                chat.sendMessageStream(prompt).collect { chunk ->
                    val piece = chunk.text.orEmpty()
                    if (piece.isNotEmpty()) {
                        accumulated.append(piece)
                        emit(AiStreamEvent.Partial(accumulated.toString()))
                    }
                }
            }
            return accumulated.toString().trim()
        }

        try {
            val finalText = try {
                streamWithModel(primary, PRIMARY_TIMEOUT_MS)
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Primary chat model timed out; falling back", e)
                streamWithModel(fallback, FALLBACK_TIMEOUT_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) throw e
                Log.w(TAG, "Primary chat model hit transient error (${e.message}); falling back", e)
                streamWithModel(fallback, FALLBACK_TIMEOUT_MS)
            }

            if (finalText.isBlank()) {
                throw IllegalStateException("AI model returned an empty response.")
            }
            emit(AiStreamEvent.Complete(finalText))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI generation timed out after fallback attempt", e)
            throw IllegalStateException("Response timed out. Please try again.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase AI generation failed", e)
            if (isTransientAiFailure(e)) {
                throw IllegalStateException("Gemini AI is temporarily overloaded. Please wait a moment and try again.", e)
            }
            throw e
        }
    }

    private fun buildSystemPrompt(ctx: AiRequestContext): String {
        val prefs = ctx.preferences
        val preset = prefs.resolvedPreset()
        val now = SimpleDateFormat("EEE, MMM d, yyyy h:mm a", Locale.getDefault()).format(Date())
        return buildString {
            appendLine("Assistant Name: ${prefs.assistantName}")
            appendLine(preset.systemDirective)
            appendLine("User Name: ${ctx.userName}")
            appendLine("Current Local Time: $now")
            appendLine("Active Personal Assistant Context: ${ctx.openTaskCount} open task(s), ${ctx.upcomingReminderCount} active reminder(s).")
            appendLine(
                "Tone Calibration — Warmth: ${(prefs.warmth * 100).toInt()}%, " +
                    "Conciseness: ${(prefs.conciseness * 100).toInt()}%, " +
                    "Wit/Humor: ${(prefs.humor * 100).toInt()}%."
            )
            if (prefs.customInstructions.isNotBlank()) {
                appendLine("Custom User Instructions: ${prefs.customInstructions}")
            }
        }
    }

    private companion object {
        const val TAG = "JarvisAiService"
    }
}
