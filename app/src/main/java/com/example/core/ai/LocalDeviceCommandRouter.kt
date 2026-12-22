package com.example.core.ai

import java.util.Locale

data class LocalCommandPlan(
    val spokenReply: String,
    val steps: List<PlannedActionStep> = emptyList()
)

/**
 * Deterministic on-device command parser used when Firebase AI Logic is unavailable
 * (for example, an APK built without app/google-services.json). Never fabricates AI answers.
 */
object LocalDeviceCommandRouter {

    private val ALARM_MINUTES_REGEX = Regex("""(\d{1,3})\s*(?:min|mins|minute|minutes)""")

    fun route(rawInput: String): LocalCommandPlan {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) {
            return LocalCommandPlan("Please say or type a command, sir.")
        }
        val lower = trimmed.lowercase(Locale.US)
            .removePrefix("hey jarvis")
            .removePrefix("ok jarvis")
            .removePrefix("jarvis")
            .trim(' ', ',', '.', '!', '?')

        return when {
            lower.contains("battery") || lower.contains("device status") || lower.contains("phone status") -> {
                LocalCommandPlan(
                    spokenReply = "Checking your live Android device status.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Read device status",
                            actionId = "device_status"
                        )
                    )
                )
            }

            lower.contains("notification") -> {
                LocalCommandPlan(
                    spokenReply = "Checking recent notifications captured by your notification listener.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Read recent notifications",
                            actionId = "read_notifications"
                        )
                    )
                )
            }

            lower.contains("location") || lower.contains("where am i") -> {
                LocalCommandPlan(
                    spokenReply = "Checking your approximate location.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Get approximate location",
                            actionId = "get_location"
                        )
                    )
                )
            }

            lower.contains("alarm") -> {
                val minutes = ALARM_MINUTES_REGEX.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 5
                LocalCommandPlan(
                    spokenReply = "Opening your clock app to set an alarm in $minutes minutes.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Set alarm in $minutes min",
                            actionId = "set_alarm",
                            target = "JARVIS Alarm",
                            delayMinutes = minutes
                        )
                    )
                )
            }

            lower.contains("wifi") || lower.contains("wi-fi") || lower.contains("bluetooth") ||
                lower.contains("display settings") || lower.contains("sound settings") ||
                lower.contains("battery settings") || lower.contains("open settings") -> {
                val page = when {
                    lower.contains("wifi") || lower.contains("wi-fi") -> "wifi"
                    lower.contains("bluetooth") -> "bluetooth"
                    lower.contains("display") -> "display"
                    lower.contains("sound") -> "sound"
                    lower.contains("battery") -> "battery"
                    else -> "system"
                }
                LocalCommandPlan(
                    spokenReply = "Opening Android $page settings.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Open $page settings",
                            actionId = "open_settings",
                            target = page
                        )
                    )
                )
            }

            lower.startsWith("call ") -> {
                val target = trimmed.substringAfter(" ", "").trim()
                LocalCommandPlan(
                    spokenReply = "Please confirm before dialing $target.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Dial $target",
                            actionId = "dial_phone",
                            target = target,
                            requiresConfirmation = true
                        )
                    )
                )
            }

            lower.startsWith("search ") || lower.startsWith("google ") -> {
                val query = lower.substringAfter(" ", "").trim()
                LocalCommandPlan(
                    spokenReply = "Searching for $query in your browser.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Search web for $query",
                            actionId = "open_url",
                            target = query
                        )
                    )
                )
            }

            lower.startsWith("open ") || lower.startsWith("launch ") -> {
                val target = lower
                    .removePrefix("open ")
                    .removePrefix("launch ")
                    .trim(' ', '.', '!', '?')
                val isUrl = target.startsWith("http://") || target.startsWith("https://") ||
                    (target.contains('.') && !target.contains(' '))
                if (isUrl) {
                    LocalCommandPlan(
                        spokenReply = "Opening $target in your browser.",
                        steps = listOf(
                            PlannedActionStep(
                                title = "Open $target",
                                actionId = "open_url",
                                target = target
                            )
                        )
                    )
                } else {
                    LocalCommandPlan(
                        spokenReply = "Launching $target.",
                        steps = listOf(
                            PlannedActionStep(
                                title = "Open $target",
                                actionId = "open_app",
                                target = target
                            )
                        )
                    )
                }
            }

            else -> LocalCommandPlan(
                spokenReply = "Cloud Gemini AI is offline in this build because app/google-services.json is not bundled. " +
                    "You can still use on-device commands like \"open YouTube\", \"battery status\", " +
                    "\"set alarm in 10 minutes\", \"open Wi-Fi settings\", \"search weather\", or \"read notifications\"."
            )
        }
    }
}
