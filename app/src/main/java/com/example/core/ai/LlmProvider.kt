package com.example.core.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.core.database.MemoryEntryEntity
import com.example.data.model.AssistantPreferences
import com.example.data.model.ChatMessage
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PlannerRequestContext(
    val userName: String,
    val preferences: AssistantPreferences,
    val recentHistory: List<ChatMessage>,
    val memories: List<MemoryEntryEntity>,
    val openTaskCount: Int,
    val upcomingReminderCount: Int,
    val batteryPercent: Int?,
    val availableActionsCatalog: String
)

data class PlannedActionStep(
    val title: String,
    val actionId: String,
    val target: String = "",
    val detail: String = "",
    val delayMinutes: Int = 0,
    val priority: String = "MEDIUM",
    val requiresConfirmation: Boolean = false
)

data class LlmPlanResult(
    val assistantReply: String,
    val steps: List<PlannedActionStep>,
    val memorySuggestionLabel: String? = null,
    val memorySuggestionValue: String? = null
)

data class ScreenAnalysisResult(
    val summary: String,
    val extractedText: String,
    val uiElements: List<String>,
    val suggestedActions: List<String>
)

interface LlmProvider {
    val providerName: String
    fun streamChat(prompt: String, context: AiRequestContext): Flow<AiStreamEvent>
    suspend fun planAndRespond(prompt: String, context: PlannerRequestContext): LlmPlanResult
    suspend fun analyzeScreen(bitmap: Bitmap, userQuestion: String, modelId: String): ScreenAnalysisResult
}

class FirebaseGeminiProvider : LlmProvider {
    override val providerName: String = "Firebase AI Logic (Gemini)"

    private val chatService = FirebaseJarvisAiService()

    private val planSchema = Schema.obj(
        properties = mapOf(
            "assistantReply" to Schema.string("Concise, helpful spoken-friendly response in the assistant's persona."),
            "steps" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "title" to Schema.string("Short human-readable step title"),
                        "actionId" to Schema.string(
                            "One of: open_app, open_url, create_task, create_reminder, set_alarm, " +
                                "draft_email, prepare_sms, dial_phone, calendar_event, device_status, " +
                                "open_settings, read_notifications, screen_intel, search_shopping, " +
                                "search_movies, get_location"
                        ),
                        "target" to Schema.string("App name, URL, phone number, email recipient, event title, or search query"),
                        "detail" to Schema.string("Extra context such as email body, SMS text, notes, or time hint"),
                        "delayMinutes" to Schema.integer("Minutes from now for reminders or alarms (0 if unused)"),
                        "priority" to Schema.string("LOW, MEDIUM, or HIGH"),
                        "requiresConfirmation" to Schema.boolean("True for calls, emails, SMS, shopping, bookings, or sensitive changes")
                    ),
                    optionalProperties = listOf("target", "detail", "delayMinutes", "priority", "requiresConfirmation")
                ),
                description = "Executable steps required to fulfill the user request. Empty list for pure Q&A."
            ),
            "memoryLabel" to Schema.string("Optional short fact key if the user shared a durable preference", nullable = true),
            "memoryValue" to Schema.string("Optional fact value to remember", nullable = true)
        ),
        optionalProperties = listOf("steps", "memoryLabel", "memoryValue")
    )

    private val screenSchema = Schema.obj(
        properties = mapOf(
            "summary" to Schema.string("Clear explanation of what is currently visible on the screen"),
            "extractedText" to Schema.string("Key readable text extracted from the screen"),
            "uiElements" to Schema.array(Schema.string(), description = "Notable buttons, tabs, menus, or fields visible"),
            "suggestedActions" to Schema.array(Schema.string(), description = "2-4 practical next actions the user can take")
        )
    )

    private var cachedPlannerKey: Pair<String, String>? = null
    private var cachedPlannerModel: GenerativeModel? = null

    private fun getOrCreatePlannerModel(modelId: String, systemPrompt: String): GenerativeModel {
        val key = modelId to systemPrompt
        val existing = cachedPlannerModel
        if (existing != null && cachedPlannerKey == key) return existing
        val created = Firebase.ai.generativeModel(
            modelName = modelId,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = planSchema
            },
            systemInstruction = content { text(systemPrompt) }
        )
        cachedPlannerKey = key
        cachedPlannerModel = created
        return created
    }

    override fun streamChat(prompt: String, context: AiRequestContext): Flow<AiStreamEvent> =
        chatService.streamReply(prompt, context)

    override suspend fun planAndRespond(prompt: String, context: PlannerRequestContext): LlmPlanResult {
        val modelId = context.preferences.resolvedModel().modelId
        val systemPrompt = buildPlannerPrompt(context)
        val model = getOrCreatePlannerModel(modelId, systemPrompt)

        val history: List<Content> = context.recentHistory
            .filter { it.content.isNotBlank() }
            .takeLast(8)
            .map { msg -> content(if (msg.isUser()) "user" else "model") { text(msg.content) } }

        val chat = model.startChat(history = history)
        return try {
            val response = withTimeout(60_000L) {
                chat.sendMessage(prompt)
            }
            val raw = response.text ?: throw IllegalStateException("Planner returned empty response.")
            parsePlanJson(raw)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Planner timed out", e)
            throw IllegalStateException("AI planning timed out after 60 seconds. Please try again.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Structured planning failed", e)
            throw e
        }
    }

    override suspend fun analyzeScreen(
        bitmap: Bitmap,
        userQuestion: String,
        modelId: String
    ): ScreenAnalysisResult {
        val model = Firebase.ai.generativeModel(
            modelName = modelId,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = screenSchema
            },
            systemInstruction = content {
                text(
                    "You are JARVIS Screen Intelligence. Carefully inspect the user-shared Android screenshot. " +
                        "Extract visible text accurately, list interactive UI elements, explain the screen clearly, " +
                        "and suggest safe next actions. Never fabricate unseen content."
                )
            }
        )

        return try {
            val response = withTimeout(60_000L) {
                model.generateContent(
                    content {
                        image(bitmap)
                        text(userQuestion.ifBlank { "Explain what is on my screen, extract the key text, and suggest next actions." })
                    }
                )
            }
            val raw = response.text ?: throw IllegalStateException("Screen analysis returned empty response.")
            val json = JSONObject(raw)
            val uiArray = json.optJSONArray("uiElements")
            val uiList = buildList {
                if (uiArray != null) {
                    for (i in 0 until uiArray.length()) add(uiArray.optString(i))
                }
            }.filter { it.isNotBlank() }
            val actionArray = json.optJSONArray("suggestedActions")
            val actionList = buildList {
                if (actionArray != null) {
                    for (i in 0 until actionArray.length()) add(actionArray.optString(i))
                }
            }.filter { it.isNotBlank() }

            ScreenAnalysisResult(
                summary = json.optString("summary", "Unable to summarize screen."),
                extractedText = json.optString("extractedText", ""),
                uiElements = uiList,
                suggestedActions = actionList
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Screen analysis timed out", e)
            throw IllegalStateException("Screen analysis timed out after 60 seconds.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Screen analysis failed", e)
            throw e
        }
    }

    private fun buildPlannerPrompt(ctx: PlannerRequestContext): String {
        val prefs = ctx.preferences
        val now = SimpleDateFormat("EEE, MMM d, yyyy h:mm a", Locale.getDefault()).format(Date())
        return buildString {
            appendLine("Assistant Name: ${prefs.assistantName}")
            appendLine(prefs.resolvedPreset().systemDirective)
            appendLine("User Name: ${ctx.userName}")
            appendLine("Current Time: $now")
            appendLine("Device Context: ${ctx.openTaskCount} open tasks, ${ctx.upcomingReminderCount} active reminders, battery=${ctx.batteryPercent?.let { "$it%" } ?: "unknown"}.")
            if (ctx.memories.isNotEmpty()) {
                appendLine("Long-Term User Memory:")
                ctx.memories.forEach { m -> appendLine("- ${m.label}: ${m.value}") }
            }
            if (prefs.customInstructions.isNotBlank()) {
                appendLine("User Instructions: ${prefs.customInstructions}")
            }
            appendLine()
            appendLine("Available Android & Service Actions:")
            appendLine(ctx.availableActionsCatalog)
            appendLine()
            appendLine("Rules:")
            appendLine("1. Return ONLY valid JSON matching the schema.")
            appendLine("2. Never claim an external order, payment, email send, or phone call already succeeded in assistantReply — state that you are preparing it or requesting confirmation.")
            appendLine("3. For consequential actions (dial_phone, prepare_sms, draft_email, search_shopping, search_movies), set requiresConfirmation = true.")
            appendLine("4. If the user asks a general question or brainstorming request, return an empty steps array.")
        }
    }

    private fun parsePlanJson(raw: String): LlmPlanResult {
        val json = JSONObject(raw)
        val reply = json.optString("assistantReply").ifBlank { "Understood. Let me handle that." }
        val stepsArr = json.optJSONArray("steps")
        val steps = buildList {
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val obj = stepsArr.optJSONObject(i) ?: continue
                    val actionId = obj.optString("actionId").trim()
                    if (actionId.isBlank()) continue
                    add(
                        PlannedActionStep(
                            title = obj.optString("title", actionId),
                            actionId = actionId,
                            target = obj.optString("target", ""),
                            detail = obj.optString("detail", ""),
                            delayMinutes = obj.optInt("delayMinutes", 0).coerceAtLeast(0),
                            priority = obj.optString("priority", "MEDIUM").uppercase(),
                            requiresConfirmation = obj.optBoolean("requiresConfirmation", false)
                        )
                    )
                }
            }
        }
        val memLabel = json.optString("memoryLabel", "").takeIf { it.isNotBlank() && it != "null" }
        val memValue = json.optString("memoryValue", "").takeIf { it.isNotBlank() && it != "null" }
        return LlmPlanResult(
            assistantReply = reply,
            steps = steps,
            memorySuggestionLabel = memLabel,
            memorySuggestionValue = memValue
        )
    }

    private companion object {
        const val TAG = "FirebaseGeminiProvider"
    }
}
