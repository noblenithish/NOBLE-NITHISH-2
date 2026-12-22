package com.example.integration.oauth

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Lightweight HTTPS REST client for Google Workspace APIs using OAuth access tokens.
 */
class GoogleWorkspaceApiClient {

    suspend fun listRecentGmail(accessToken: String, maxResults: Int = 5): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val listJson = getJson(
                    url = "https://gmail.googleapis.com/gmail/v1/users/me/messages?maxResults=$maxResults",
                    token = accessToken
                )
                val messages = listJson.optJSONArray("messages")
                if (messages == null || messages.length() == 0) {
                    return@runCatching "No recent Gmail messages found."
                }
                val summaries = mutableListOf<String>()
                for (i in 0 until messages.length().coerceAtMost(maxResults)) {
                    val id = messages.optJSONObject(i)?.optString("id").orEmpty()
                    if (id.isBlank()) continue
                    val msgJson = getJson(
                        url = "https://gmail.googleapis.com/gmail/v1/users/me/messages/$id?format=metadata&metadataHeaders=Subject&metadataHeaders=From",
                        token = accessToken
                    )
                    val headers = msgJson.optJSONObject("payload")?.optJSONArray("headers")
                    var subject = "(No subject)"
                    var from = ""
                    if (headers != null) {
                        for (h in 0 until headers.length()) {
                            val header = headers.optJSONObject(h) ?: continue
                            when (header.optString("name")) {
                                "Subject" -> subject = header.optString("value").ifBlank { "(No subject)" }
                                "From" -> from = header.optString("value").substringBefore("<").trim()
                            }
                        }
                    }
                    summaries += if (from.isNotBlank()) "$subject — $from" else subject
                }
                if (summaries.isEmpty()) "Inbox checked: no readable headers."
                else summaries.joinToString("\n• ", prefix = "• ")
            }
        }

    suspend fun sendGmail(
        accessToken: String,
        to: String,
        subject: String,
        body: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val recipient = to.trim()
            require(recipient.contains("@")) { "A valid recipient email address is required." }
            val rfc822 = buildString {
                append("To: ").append(recipient).append("\r\n")
                append("Subject: ").append(subject.ifBlank { "Message from JARVIS" }).append("\r\n")
                append("Content-Type: text/plain; charset=utf-8\r\n")
                append("\r\n")
                append(body)
            }
            val encoded = Base64.encodeToString(
                rfc822.toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val payload = JSONObject().put("raw", encoded)
            postJson(
                url = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send",
                token = accessToken,
                body = payload
            )
            "Email sent via Gmail to $recipient."
        }
    }

    suspend fun listUpcomingCalendarEvents(accessToken: String, maxResults: Int = 5): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val iso = isoFormat().format(Date())
                val encodedTime = URLEncoder.encode(iso, "UTF-8")
                val json = getJson(
                    url = "https://www.googleapis.com/calendar/v3/calendars/primary/events" +
                        "?timeMin=$encodedTime&singleEvents=true&orderBy=startTime&maxResults=$maxResults",
                    token = accessToken
                )
                val items = json.optJSONArray("items")
                if (items == null || items.length() == 0) {
                    return@runCatching "No upcoming calendar events."
                }
                val lines = mutableListOf<String>()
                for (i in 0 until items.length()) {
                    val event = items.optJSONObject(i) ?: continue
                    val summary = event.optString("summary").ifBlank { "Untitled event" }
                    val startObj = event.optJSONObject("start")
                    val start = startObj?.optString("dateTime")
                        ?.takeIf { it.isNotBlank() }
                        ?: startObj?.optString("date").orEmpty()
                    lines += "$summary ($start)"
                }
                lines.joinToString("\n• ", prefix = "• ")
            }
        }

    suspend fun createCalendarEvent(
        accessToken: String,
        title: String,
        notes: String,
        startMillis: Long,
        durationMinutes: Int = 60
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val fmt = isoFormat()
            val startIso = fmt.format(Date(startMillis))
            val endIso = fmt.format(Date(startMillis + durationMinutes * 60_000L))
            val body = JSONObject()
                .put("summary", title.ifBlank { "JARVIS Event" })
                .put("description", notes)
                .put("start", JSONObject().put("dateTime", startIso))
                .put("end", JSONObject().put("dateTime", endIso))
            postJson(
                url = "https://www.googleapis.com/calendar/v3/calendars/primary/events",
                token = accessToken,
                body = body
            )
            "Calendar event created: ${title.ifBlank { "JARVIS Event" }}."
        }
    }

    suspend fun searchDriveFiles(accessToken: String, query: String = ""): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeQuery = query.trim().replace("'", "\\'")
                val qParam = if (safeQuery.isNotBlank()) {
                    "&q=" + URLEncoder.encode("name contains '$safeQuery' and trashed = false", "UTF-8")
                } else {
                    "&q=" + URLEncoder.encode("trashed = false", "UTF-8")
                }
                val json = getJson(
                    url = "https://www.googleapis.com/drive/v3/files?pageSize=6&fields=files(id,name,mimeType)$qParam",
                    token = accessToken
                )
                val files = json.optJSONArray("files")
                if (files == null || files.length() == 0) {
                    return@runCatching if (query.isBlank()) "No Drive files found." else "No Drive files matching \"$query\"."
                }
                val lines = mutableListOf<String>()
                for (i in 0 until files.length()) {
                    val f = files.optJSONObject(i) ?: continue
                    val name = f.optString("name")
                    val id = f.optString("id")
                    lines += "$name [$id]"
                }
                lines.joinToString("\n• ", prefix = "• ")
            }
        }

    suspend fun searchContacts(accessToken: String, query: String = ""): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = query.trim()
                val url = if (trimmed.isNotBlank()) {
                    "https://people.googleapis.com/v1/people:searchContacts?query=" +
                        URLEncoder.encode(trimmed, "UTF-8") +
                        "&readMask=names,emailAddresses,phoneNumbers&pageSize=5"
                } else {
                    "https://people.googleapis.com/v1/people/me/connections?personFields=names,emailAddresses,phoneNumbers&pageSize=5"
                }
                val json = getJson(url = url, token = accessToken)
                val arr = if (trimmed.isNotBlank()) json.optJSONArray("results") else json.optJSONArray("connections")
                if (arr == null || arr.length() == 0) {
                    return@runCatching if (trimmed.isBlank()) "No contacts found." else "No contacts matching \"$trimmed\"."
                }
                val lines = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val entry = arr.optJSONObject(i) ?: continue
                    val person = if (trimmed.isNotBlank()) entry.optJSONObject("person") ?: entry else entry
                    val name = person.optJSONArray("names")?.optJSONObject(0)?.optString("displayName") ?: "Contact"
                    val email = person.optJSONArray("emailAddresses")?.optJSONObject(0)?.optString("value").orEmpty()
                    val phone = person.optJSONArray("phoneNumbers")?.optJSONObject(0)?.optString("value").orEmpty()
                    val detail = listOf(email, phone).filter { it.isNotBlank() }.joinToString(", ")
                    lines += if (detail.isNotBlank()) "$name ($detail)" else name
                }
                lines.joinToString("\n• ", prefix = "• ")
            }
        }

    suspend fun readGoogleDoc(accessToken: String, documentIdOrUrl: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = extractDocumentId(documentIdOrUrl)
                require(id.isNotBlank()) { "Provide a valid Google Doc ID or link." }
                val json = getJson(
                    url = "https://docs.googleapis.com/v1/documents/$id",
                    token = accessToken
                )
                val title = json.optString("title", "Untitled Doc")
                val contentArr = json.optJSONObject("body")?.optJSONArray("content")
                val text = StringBuilder()
                if (contentArr != null) {
                    for (i in 0 until contentArr.length()) {
                        val el = contentArr.optJSONObject(i) ?: continue
                        val elements = el.optJSONObject("paragraph")?.optJSONArray("elements") ?: continue
                        for (j in 0 until elements.length()) {
                            val run = elements.optJSONObject(j)?.optJSONObject("textRun") ?: continue
                            text.append(run.optString("content"))
                            if (text.length > 1000) break
                        }
                        if (text.length > 1000) break
                    }
                }
                "$title:\n${text.toString().trim().take(1000).ifBlank { "(Empty document)" }}"
            }
        }

    suspend fun readGoogleSheet(
        accessToken: String,
        spreadsheetIdOrUrl: String,
        range: String = "A1:F15"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val id = extractSpreadsheetId(spreadsheetIdOrUrl)
            require(id.isNotBlank()) { "Provide a valid Google Sheet ID or link." }
            val encRange = URLEncoder.encode(range, "UTF-8")
            val json = getJson(
                url = "https://sheets.googleapis.com/v4/spreadsheets/$id/values/$encRange",
                token = accessToken
            )
            val rows = json.optJSONArray("values")
            if (rows == null || rows.length() == 0) {
                return@runCatching "Sheet range $range is empty."
            }
            val lines = mutableListOf<String>()
            for (r in 0 until rows.length().coerceAtMost(10)) {
                val row = rows.optJSONArray(r) ?: continue
                val cells = buildList {
                    for (c in 0 until row.length()) add(row.optString(c))
                }
                lines += cells.joinToString(" | ")
            }
            lines.joinToString("\n")
        }
    }

    private fun extractDocumentId(input: String): String {
        val trimmed = input.trim()
        val match = Regex("""/document/d/([a-zA-Z0-9_-]+)""").find(trimmed)
        return match?.groupValues?.getOrNull(1) ?: trimmed
    }

    private fun extractSpreadsheetId(input: String): String {
        val trimmed = input.trim()
        val match = Regex("""/spreadsheets/d/([a-zA-Z0-9_-]+)""").find(trimmed)
        return match?.groupValues?.getOrNull(1) ?: trimmed
    }

    private fun isoFormat(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    private fun getJson(url: String, token: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        return readResponse(conn)
    }

    private fun postJson(url: String, token: String, body: JSONObject): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
        return readResponse(conn)
    }

    private fun readResponse(conn: HttpURLConnection): JSONObject {
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use(BufferedReader::readText) }
                .orEmpty()
            if (code !in 200..299) {
                val msg = runCatching {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty()
                throw IllegalStateException("Google API HTTP $code: ${msg.ifBlank { "Request failed." }}")
            }
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
