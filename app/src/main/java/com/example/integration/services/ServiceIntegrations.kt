package com.example.integration.services

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract

enum class IntegrationStatus(val label: String) {
    ACTIVE("Active"),
    DEEP_LINK("Deep-Link Ready"),
    OAUTH_REQUIRED("OAuth Required"),
    UNAVAILABLE("Partner API Required")
}

data class ServiceIntegrationDescriptor(
    val id: String,
    val name: String,
    val category: String,
    val status: IntegrationStatus,
    val capabilities: String,
    val activationNote: String
)

interface GmailIntegration {
    fun draftEmail(recipient: String, subject: String, body: String): Result<String>
    fun status(): ServiceIntegrationDescriptor
}

interface CalendarIntegration {
    fun insertEventDraft(title: String, notes: String, startMillis: Long): Result<String>
    fun status(): ServiceIntegrationDescriptor
}

interface ShoppingIntegration {
    fun searchProducts(query: String): Result<String>
    fun status(): ServiceIntegrationDescriptor
}

interface BookingIntegration {
    fun searchMovies(query: String): Result<String>
    fun status(): ServiceIntegrationDescriptor
}

class AndroidGmailIntegration(private val context: Context) : GmailIntegration {
    override fun draftEmail(recipient: String, subject: String, body: String): Result<String> {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${Uri.encode(recipient.trim())}")
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Opened email draft for ${recipient.ifBlank { "recipient" }}."
        }
    }

    override fun status() = ServiceIntegrationDescriptor(
        id = "gmail",
        name = "Gmail",
        category = "Email & Communication",
        status = IntegrationStatus.OAUTH_REQUIRED,
        capabilities = "Voice email drafting via Android Intent works now. Full inbox summary, search, and reply require Gmail OAuth scope.",
        activationNote = "Provision Google OAuth scope gmail.modify to enable direct inbox reading and confirmed sending."
    )
}

class AndroidCalendarIntegration(private val context: Context) : CalendarIntegration {
    override fun insertEventDraft(title: String, notes: String, startMillis: Long): Result<String> {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.ifBlank { "JARVIS Event" })
            putExtra(CalendarContract.Events.DESCRIPTION, notes)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMillis + 3_600_000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Opened Calendar event editor for \"${title.ifBlank { "JARVIS Event" }}\"."
        }
    }

    override fun status() = ServiceIntegrationDescriptor(
        id = "calendar",
        name = "Google Calendar",
        category = "Productivity",
        status = IntegrationStatus.OAUTH_REQUIRED,
        capabilities = "Voice event creation & reminders work now via Calendar Intent and local alarms. Free-time lookup & rescheduling need OAuth.",
        activationNote = "Provision Google OAuth scope calendar.events to enable reading and rescheduling upcoming events."
    )
}

class DeepLinkShoppingIntegration(private val context: Context) : ShoppingIntegration {
    override fun searchProducts(query: String): Result<String> {
        val q = query.trim().ifBlank { return Result.failure(IllegalArgumentException("No product query.")) }
        val url = "https://www.google.com/search?tbm=shop&q=${Uri.encode(q)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Opened product comparison search for \"$q\" (no order placed)."
        }
    }

    override fun status() = ServiceIntegrationDescriptor(
        id = "shopping",
        name = "Shopping Assistant",
        category = "Commerce",
        status = IntegrationStatus.DEEP_LINK,
        capabilities = "AI comparison plus authorized browser shopping search. Explicit confirmation required before handoff; never simulates checkout.",
        activationNote = "Connect an authorized merchant API (e.g., partner retail SDK) for in-app cart APIs."
    )
}

class DeepLinkBookingIntegration(private val context: Context) : BookingIntegration {
    override fun searchMovies(query: String): Result<String> {
        val q = query.trim().ifBlank { "movies near me tonight" }
        val url = "https://www.google.com/search?q=${Uri.encode("$q showtimes tickets")}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Opened showtimes & ticket search for \"$q\" (no booking placed)."
        }
    }

    override fun status() = ServiceIntegrationDescriptor(
        id = "booking",
        name = "Movies & Bookings",
        category = "Entertainment",
        status = IntegrationStatus.DEEP_LINK,
        capabilities = "Launches authorized movie & cinema showtime search in your browser. Never simulates ticket purchases or payments.",
        activationNote = "Connect a cinema partner API (e.g., ticketing aggregator) for live seat selection."
    )
}
