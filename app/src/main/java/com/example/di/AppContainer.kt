package com.example.di

import android.content.Context
import com.example.R
import com.example.core.ai.FirebaseGeminiProvider
import com.example.core.ai.FirebaseJarvisAiService
import com.example.core.ai.JarvisAiService
import com.example.core.ai.LlmProvider
import com.example.core.automation.ActionExecutor
import com.example.core.automation.ActionRegistry
import com.example.core.automation.ActionResult
import com.example.core.automation.AutomationEngine
import com.example.core.automation.ConfirmationManager
import com.example.core.automation.DefaultPermissionValidator
import com.example.core.automation.PermissionValidator
import com.example.core.automation.RegisteredAction
import com.example.core.automation.TaskStateTracker
import com.example.core.common.AppDispatchers
import com.example.core.common.DefaultAppDispatchers
import com.example.core.database.JarvisDatabase
import com.example.core.database.JarvisLocalRepository
import com.example.core.network.DefaultNetworkConfigProvider
import com.example.core.network.NetworkConfigProvider
import com.example.core.reminder.ReminderScheduler
import com.example.core.security.PermissionMonitor
import com.example.core.speech.AndroidSpeechInputService
import com.example.core.speech.JarvisSpeechOutputService
import com.example.core.speech.SpeechInputService
import com.example.core.speech.SpeechOutputService
import com.example.core.voice.JarvisVoiceController
import com.example.core.voice.VoiceServiceController
import com.example.data.local.OnboardingPreferences
import com.example.data.model.TaskPriority
import com.example.data.repository.AssistantRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.PreferencesRepository
import com.example.data.repository.UserProfileRepository
import com.example.feature.screenintelligence.ScreenCaptureBridge
import com.example.feature.screenintelligence.ScreenIntelligenceController
import com.example.integration.android.AndroidDeviceController
import com.example.integration.android.DefaultAndroidDeviceController
import com.example.integration.messaging.MessagingIntegration
import com.example.integration.messaging.SmsMessagingIntegration
import com.example.integration.services.AndroidCalendarIntegration
import com.example.integration.services.AndroidGmailIntegration
import com.example.integration.services.BookingIntegration
import com.example.integration.services.CalendarIntegration
import com.example.integration.services.DeepLinkBookingIntegration
import com.example.integration.services.DeepLinkShoppingIntegration
import com.example.integration.services.GmailIntegration
import com.example.integration.services.ServiceIntegrationDescriptor
import com.example.integration.services.ShoppingIntegration
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val databaseId: String = appContext.getString(R.string.firestore_database_id)
    val firestore: FirebaseFirestore by lazy {
        FirebaseFirestore.getInstance(databaseId)
    }

    val dispatchers: AppDispatchers by lazy { DefaultAppDispatchers() }
    val networkConfig: NetworkConfigProvider by lazy { DefaultNetworkConfigProvider() }

    val onboardingPreferences = OnboardingPreferences(appContext)
    val reminderScheduler = ReminderScheduler(appContext).apply { ensureChannel() }
    val permissionMonitor by lazy { PermissionMonitor(appContext) }

    val localDatabase by lazy { JarvisDatabase.getInstance(appContext) }
    val localRepository by lazy { JarvisLocalRepository(localDatabase) }

    val userProfileRepository by lazy { UserProfileRepository(firestore) }
    val preferencesRepository by lazy { PreferencesRepository(firestore) }
    val chatRepository by lazy { ChatRepository(firestore) }
    val assistantRepository by lazy { AssistantRepository(firestore, reminderScheduler) }

    val aiService: JarvisAiService by lazy { FirebaseJarvisAiService() }
    val llmProvider: LlmProvider by lazy { FirebaseGeminiProvider() }
    val speechInput: SpeechInputService by lazy { AndroidSpeechInputService(appContext) }
    val speechOutput: SpeechOutputService by lazy { JarvisSpeechOutputService(appContext, onboardingPreferences) }

    val deviceController: AndroidDeviceController by lazy { DefaultAndroidDeviceController(appContext) }
    val voiceServiceController: VoiceServiceController = JarvisVoiceController
    val screenIntelligenceController: ScreenIntelligenceController = ScreenCaptureBridge

    val gmailIntegration: GmailIntegration by lazy { AndroidGmailIntegration(appContext) }
    val calendarIntegration: CalendarIntegration by lazy { AndroidCalendarIntegration(appContext) }
    val messagingIntegration: MessagingIntegration by lazy { SmsMessagingIntegration(deviceController) }
    val shoppingIntegration: ShoppingIntegration by lazy { DeepLinkShoppingIntegration(appContext) }
    val bookingIntegration: BookingIntegration by lazy { DeepLinkBookingIntegration(appContext) }

    val actionRegistry: ActionRegistry by lazy { buildActionRegistry() }
    val permissionValidator: PermissionValidator by lazy { DefaultPermissionValidator() }
    val confirmationManager: ConfirmationManager by lazy { ConfirmationManager() }
    val taskStateTracker: TaskStateTracker by lazy { TaskStateTracker() }
    val actionExecutor: ActionExecutor by lazy { ActionExecutor(localRepository) }
    val automationEngine: AutomationEngine by lazy {
        AutomationEngine(
            registry = actionRegistry,
            localRepository = localRepository,
            permissionValidator = permissionValidator,
            confirmationManager = confirmationManager,
            taskStateTracker = taskStateTracker,
            actionExecutor = actionExecutor
        )
    }

    fun serviceDescriptors(): List<ServiceIntegrationDescriptor> = listOf(
        gmailIntegration.status(),
        calendarIntegration.status(),
        messagingIntegration.status(),
        shoppingIntegration.status(),
        bookingIntegration.status()
    )

    private fun buildActionRegistry(): ActionRegistry = ActionRegistry().apply {
        register(
            RegisteredAction(
                id = "open_app",
                description = "Launch an installed Android app by name (e.g., YouTube, Chrome, Spotify, Maps)",
                execute = { step ->
                    deviceController.launchApp(step.target)
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "App launch failed.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "open_url",
                description = "Open a website URL or web search in the default browser",
                execute = { step ->
                    deviceController.openWebsite(step.target.ifBlank { step.detail })
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Cannot open URL.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "create_task",
                description = "Save a task to the user's cloud-synced task list",
                execute = { step ->
                    val uid = Firebase.auth.currentUser?.uid
                        ?: return@RegisteredAction ActionResult.Failed("User not signed in.")
                    val priority = TaskPriority.entries.firstOrNull { it.name == step.priority } ?: TaskPriority.MEDIUM
                    assistantRepository.createTask(uid, step.target.ifBlank { step.title }, step.detail, "Assistant", priority)
                        .fold(
                            onSuccess = { ActionResult.Completed("Task added: ${step.target.ifBlank { step.title }}") },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Failed to create task.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "create_reminder",
                description = "Schedule a local notification reminder and save it in Firestore (delayMinutes)",
                execute = { step ->
                    val uid = Firebase.auth.currentUser?.uid
                        ?: return@RegisteredAction ActionResult.Failed("User not signed in.")
                    val delay = step.delayMinutes.takeIf { it > 0 } ?: 15
                    val trigger = System.currentTimeMillis() + delay * 60_000L
                    assistantRepository.createReminder(uid, step.target.ifBlank { step.title }, trigger)
                        .fold(
                            onSuccess = { ActionResult.Completed("Reminder scheduled in $delay min.") },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Failed to schedule reminder.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "set_alarm",
                description = "Open Android Clock app to set an alarm after delayMinutes",
                execute = { step ->
                    deviceController.setAlarm(step.target.ifBlank { step.title }, step.delayMinutes.coerceAtLeast(1))
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Alarm intent failed.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "draft_email",
                description = "Open Gmail / email composer with pre-filled recipient, subject, and body",
                consequentialByDefault = true,
                execute = { step ->
                    gmailIntegration.draftEmail(step.target, step.title, step.detail)
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Email app unavailable.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "prepare_sms",
                description = "Open SMS composer with recipient and message draft",
                consequentialByDefault = true,
                execute = { step ->
                    deviceController.prepareSms(step.target, step.detail)
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "SMS app unavailable.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "dial_phone",
                description = "Open phone dialer or place call with user confirmation",
                consequentialByDefault = true,
                execute = { step ->
                    val direct = permissionMonitor.snapshot().phoneCallGranted
                    deviceController.dialOrCall(step.target, placeDirectCall = direct)
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Call failed.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "calendar_event",
                description = "Open Calendar event composer with title, notes, and start time (delayMinutes)",
                execute = { step ->
                    val startMillis = System.currentTimeMillis() + step.delayMinutes.coerceAtLeast(60) * 60_000L
                    calendarIntegration.insertEventDraft(step.target.ifBlank { step.title }, step.detail, startMillis)
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Calendar app unavailable.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "device_status",
                description = "Read real battery percentage, charging state, and Android device info",
                execute = {
                    val t = deviceController.getTelemetry()
                    val batt = t.batteryPercent?.let { "$it%${if (t.isCharging) " (charging)" else ""}" } ?: "Unknown"
                    ActionResult.Completed("Battery: $batt • ${t.manufacturer} ${t.model} • Android ${t.androidVersion}")
                }
            )
        )
        register(
            RegisteredAction(
                id = "open_settings",
                description = "Open an Android Settings screen (wifi, bluetooth, display, sound, battery, notifications, apps)",
                execute = { step ->
                    deviceController.openSettingsPage(step.target.ifBlank { step.detail })
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Unable to open settings.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "read_notifications",
                description = "Summarize recent notifications captured via opt-in Notification Listener",
                validatePermission = {
                    if (permissionMonitor.isNotificationListenerEnabled()) null
                    else "Enable JARVIS in Permissions & Security > Notification Access first."
                },
                execute = {
                    val notes = localRepository.getLatestNotifications()
                    if (notes.isEmpty()) {
                        ActionResult.Completed("No recent notifications captured yet.")
                    } else {
                        val summary = notes.take(5).joinToString(" | ") { "${it.appLabel}: ${it.title}" }
                        ActionResult.Completed(summary)
                    }
                }
            )
        )
        register(
            RegisteredAction(
                id = "screen_intel",
                description = "Direct user to Screen Intelligence for one-shot authorized screen analysis",
                execute = {
                    ActionResult.Completed("Open Screen Intelligence tab to grant one-shot screen capture consent.")
                }
            )
        )
        register(
            RegisteredAction(
                id = "search_shopping",
                description = "Search authorized browser shopping results for product comparison (no payment simulated)",
                consequentialByDefault = true,
                execute = { step ->
                    shoppingIntegration.searchProducts(step.target.ifBlank { step.detail })
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Shopping search failed.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "search_movies",
                description = "Search authorized movie showtimes and cinema tickets in browser (no booking simulated)",
                consequentialByDefault = true,
                execute = { step ->
                    bookingIntegration.searchMovies(step.target.ifBlank { step.detail })
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Movie search failed.") }
                        )
                }
            )
        )
        register(
            RegisteredAction(
                id = "get_location",
                description = "Read approximate last-known location when foreground location permission is granted",
                validatePermission = {
                    if (permissionMonitor.snapshot().locationGranted) null
                    else "Grant location permission in Permissions & Security first."
                },
                execute = {
                    deviceController.getLastKnownLocationSummary()
                        .fold(
                            onSuccess = { ActionResult.Completed(it) },
                            onFailure = { ActionResult.Failed(it.localizedMessage ?: "Location unavailable.") }
                        )
                }
            )
        )
    }
}
