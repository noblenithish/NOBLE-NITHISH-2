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

    /**
     * Low-latency on-device matcher executed before calling Gemini.
     * Returns null when the command is conversational, complex, or needs cloud reasoning.
     */
    fun tryFastRoute(rawInput: String): LocalCommandPlan? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase(Locale.US)
            .removePrefix("hey jarvis")
            .removePrefix("ok jarvis")
            .removePrefix("jarvis")
            .trim(' ', ',', '.', '!', '?')

        return when {
            lower == "scroll down" || lower == "scroll forward" || lower == "page down" -> {
                LocalCommandPlan(
                    spokenReply = "Scrolling down.",
                    steps = listOf(PlannedActionStep("Scroll down", "scroll_screen", target = "down"))
                )
            }

            lower == "scroll up" || lower == "scroll back" || lower == "page up" -> {
                LocalCommandPlan(
                    spokenReply = "Scrolling up.",
                    steps = listOf(PlannedActionStep("Scroll up", "scroll_screen", target = "up"))
                )
            }

            lower == "go back" || lower == "back" || lower == "navigate back" -> {
                LocalCommandPlan(
                    spokenReply = "Going back.",
                    steps = listOf(PlannedActionStep("Go back", "global_action", target = "back"))
                )
            }

            lower == "go home" || lower == "home screen" || lower == "home" -> {
                LocalCommandPlan(
                    spokenReply = "Returning home.",
                    steps = listOf(PlannedActionStep("Go home", "global_action", target = "home"))
                )
            }

            lower == "open recents" || lower == "recent apps" || lower == "recents" || lower == "show recent apps" -> {
                LocalCommandPlan(
                    spokenReply = "Opening recent apps.",
                    steps = listOf(PlannedActionStep("Open recent apps", "global_action", target = "recents"))
                )
            }

            lower == "read screen" || lower == "what's on my screen" || lower == "whats on my screen" ||
                lower == "scan screen" -> {
                LocalCommandPlan(
                    spokenReply = "Reading your active screen.",
                    steps = listOf(PlannedActionStep("Read screen", "read_screen"))
                )
            }

            lower.startsWith("tap ") || lower.startsWith("click ") || lower.startsWith("press ") -> {
                val target = trimmed.substringAfter(" ", "").trim(' ', '.', '!', '?')
                if (target.isBlank()) return null
                LocalCommandPlan(
                    spokenReply = "Attempting to tap $target.",
                    steps = listOf(PlannedActionStep("Tap $target", "tap_node", target = target))
                )
            }

            lower.startsWith("type ") -> {
                val content = trimmed.substringAfter(" ", "").trim()
                if (content.isBlank()) return null
                LocalCommandPlan(
                    spokenReply = "Typing into the active input field.",
                    steps = listOf(PlannedActionStep("Type text", "type_text", target = "", detail = content))
                )
            }

            lower.startsWith("order food") || lower.startsWith("order ") && lower.contains("food") -> {
                val query = lower.removePrefix("order food").removePrefix("for").trim()
                    .ifBlank { "popular restaurants near me" }
                LocalCommandPlan(
                    spokenReply = "Opening food search for $query. I will pause before checkout.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Search food: $query",
                            actionId = "order_food",
                            target = query,
                            requiresConfirmation = true
                        )
                    )
                )
            }

            lower.startsWith("book movie") || lower.startsWith("movie tickets") ||
                lower.contains("book ticket") && lower.contains("movie") -> {
                val query = lower
                    .removePrefix("book movie tickets for")
                    .removePrefix("book movie tickets")
                    .removePrefix("book movie ticket")
                    .removePrefix("book movie")
                    .removePrefix("movie tickets for")
                    .removePrefix("movie tickets")
                    .trim()
                    .ifBlank { "movies near me" }
                LocalCommandPlan(
                    spokenReply = "Opening movie showtimes for $query. I will pause before checkout.",
                    steps = listOf(
                        PlannedActionStep(
                            title = "Search movies: $query",
                            actionId = "search_movies",
                            target = query,
                            requiresConfirmation = true
                        )
                    )
                )
            }

            lower.contains("battery status") || lower == "battery" || lower.contains("device status") ||
                lower.contains("phone status") -> {
                LocalCommandPlan(
                    spokenReply = "Checking your live Android device status.",
                    steps = listOf(PlannedActionStep("Read device status", "device_status"))
                )
            }

            lower == "read notifications" || lower == "check notifications" || lower == "my notifications" -> {
                LocalCommandPlan(
                    spokenReply = "Checking recent notifications captured by your notification listener.",
                    steps = listOf(PlannedActionStep("Read recent notifications", "read_notifications"))
                )
            }

            lower == "where am i" || lower == "my location" || lower == "check location" -> {
                LocalCommandPlan(
                    spokenReply = "Checking your approximate location.",
                    steps = listOf(PlannedActionStep("Get approximate location", "get_location"))
                )
            }

            lower.contains("set alarm") || lower.contains("set an alarm") -> {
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

            lower in setOf(
                "open wifi settings", "open wi-fi settings", "wifi settings", "wi-fi settings",
                "open bluetooth settings", "bluetooth settings",
                "open display settings", "display settings",
                "open sound settings", "sound settings",
                "open battery settings", "battery settings",
                "open settings"
            ) -> {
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
                    steps = listOf(PlannedActionStep("Open $page settings", "open_settings", target = page))
                )
            }

            lower.startsWith("open ") || lower.startsWith("launch ") -> {
                val target = lower
                    .removePrefix("open ")
                    .removePrefix("launch ")
                    .trim(' ', '.', '!', '?')
                if (target.isBlank() || target.split(" ").size > 3) return null
                val isUrl = target.startsWith("http://") || target.startsWith("https://") ||
                    (target.contains('.') && !target.contains(' '))
                if (isUrl) {
                    LocalCommandPlan(
                        spokenReply = "Opening $target in your browser.",
                        steps = listOf(PlannedActionStep("Open $target", "open_url", target = target))
                    )
                } else {
                    LocalCommandPlan(
                        spokenReply = "Launching $target.",
                        steps = listOf(PlannedActionStep("Open $target", "open_app", target = target))
                    )
                }
            }

            else -> null
        }
    }

    fun route(rawInput: String): LocalCommandPlan {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) {
            return LocalCommandPlan("Please say or type a command, sir.")
        }
        tryFastRoute(trimmed)?.let { return it }

        val lower = trimmed.lowercase(Locale.US)
            .removePrefix("hey jarvis")
            .removePrefix("ok jarvis")
            .removePrefix("jarvis")
            .trim(' ', ',', '.', '!', '?')

        return when {
            lower.contains("notification") -> LocalCommandPlan(
                spokenReply = "Checking recent notifications captured by your notification listener.",
                steps = listOf(PlannedActionStep("Read recent notifications", "read_notifications"))
            )

            lower.contains("alarm") -> {
                val minutes = ALARM_MINUTES_REGEX.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 5
                LocalCommandPlan(
                    spokenReply = "Opening your clock app to set an alarm in $minutes minutes.",
                    steps = listOf(PlannedActionStep("Set alarm in $minutes min", "set_alarm", target = "JARVIS Alarm", delayMinutes = minutes))
                )
            }

            lower.startsWith("call ") -> {
                val target = trimmed.substringAfter(" ", "").trim()
                LocalCommandPlan(
                    spokenReply = "Please confirm before dialing $target.",
                    steps = listOf(PlannedActionStep("Dial $target", "dial_phone", target = target, requiresConfirmation = true))
                )
            }

            lower.startsWith("search ") || lower.startsWith("google ") -> {
                val query = lower.substringAfter(" ", "").trim()
                LocalCommandPlan(
                    spokenReply = "Searching for $query in your browser.",
                    steps = listOf(PlannedActionStep("Search web for $query", "open_url", target = query))
                )
            }

            else -> LocalCommandPlan(
                spokenReply = "Cloud Gemini AI is offline in this build because app/google-services.json is not bundled. " +
                    "You can still use on-device commands like \"open YouTube\", \"scroll down\", \"go back\", " +
                    "\"battery status\", \"set alarm in 10 minutes\", \"order food\", or \"book movie tickets\"."
            )
        }
    }
}
