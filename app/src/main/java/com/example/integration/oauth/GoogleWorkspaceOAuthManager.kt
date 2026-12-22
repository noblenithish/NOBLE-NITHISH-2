package com.example.integration.oauth

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.core.firebase.FirebaseDiagnostics
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class WorkspaceService(
    val displayName: String,
    val description: String,
    val scopes: List<String>
) {
    GMAIL(
        displayName = "Gmail",
        description = "Read inbox threads, create drafts, and send confirmed emails.",
        scopes = listOf(
            "https://www.googleapis.com/auth/gmail.readonly",
            "https://www.googleapis.com/auth/gmail.compose",
            "https://www.googleapis.com/auth/gmail.send"
        )
    ),
    CALENDAR(
        displayName = "Google Calendar",
        description = "View upcoming agenda and create confirmed calendar events.",
        scopes = listOf(
            "https://www.googleapis.com/auth/calendar.readonly",
            "https://www.googleapis.com/auth/calendar.events"
        )
    ),
    DRIVE(
        displayName = "Google Drive",
        description = "Search and inspect metadata for your Drive files.",
        scopes = listOf(
            "https://www.googleapis.com/auth/drive.readonly"
        )
    ),
    CONTACTS(
        displayName = "Google Contacts",
        description = "Look up contact names, email addresses, and phone numbers.",
        scopes = listOf(
            "https://www.googleapis.com/auth/contacts.readonly"
        )
    ),
    DOCS(
        displayName = "Google Docs",
        description = "Read Google Docs content by document ID or link.",
        scopes = listOf(
            "https://www.googleapis.com/auth/documents.readonly"
        )
    ),
    SHEETS(
        displayName = "Google Sheets",
        description = "Read cell ranges and summaries from Google Sheets.",
        scopes = listOf(
            "https://www.googleapis.com/auth/spreadsheets.readonly"
        )
    )
}

enum class WorkspaceConnectionStatus {
    DISCONNECTED,
    CONNECTED,
    ERROR
}

data class WorkspaceConnectionState(
    val service: WorkspaceService,
    val status: WorkspaceConnectionStatus = WorkspaceConnectionStatus.DISCONNECTED,
    val lastSyncedSummary: String = "",
    val errorMessage: String? = null
)

sealed class OAuthAuthorizeOutcome {
    data class Authorized(val accessToken: String) : OAuthAuthorizeOutcome()
    data class NeedsResolution(val pendingIntent: PendingIntent) : OAuthAuthorizeOutcome()
}

/**
 * Manages incremental Google Workspace OAuth 2.0 authorization via Jetpack/GMS AuthorizationClient.
 * Access tokens are held strictly in memory and never persisted to disk or logged.
 */
class GoogleWorkspaceOAuthManager {

    private val inMemoryTokens = mutableMapOf<WorkspaceService, String>()
    private var pendingServices: List<WorkspaceService> = emptyList()

    private val _states = MutableStateFlow(
        WorkspaceService.entries.associateWith { WorkspaceConnectionState(service = it) }
    )
    val states: StateFlow<Map<WorkspaceService, WorkspaceConnectionState>> = _states.asStateFlow()

    fun setPendingServices(services: List<WorkspaceService>) {
        pendingServices = services
    }

    fun consumePendingServices(): List<WorkspaceService> =
        pendingServices.also { pendingServices = emptyList() }

    fun accessTokenFor(service: WorkspaceService): String? = inMemoryTokens[service]

    fun connectedCount(): Int = _states.value.values.count { it.status == WorkspaceConnectionStatus.CONNECTED }

    fun diagnoseAuthorizationFailure(context: Context, resultCode: Int, data: Intent?): String {
        val intentDetails = if (data != null) {
            runCatching {
                Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
                "Result code $resultCode (no error detail returned)."
            }.exceptionOrNull()?.let { err ->
                if (err is ApiException) {
                    val codeName = CommonStatusCodes.getStatusCodeString(err.statusCode)
                    "Google Play Services returned $codeName (code ${err.statusCode}): ${err.localizedMessage.orEmpty()}"
                } else {
                    err.localizedMessage ?: err::class.java.simpleName
                }
            }
        } else null

        val sha1 = FirebaseDiagnostics.appSigningSha1(context)
        val shaMismatch = sha1 != null && !sha1.equals(FirebaseDiagnostics.REGISTERED_DEBUG_SHA1, ignoreCase = true)

        return buildString {
            if (shaMismatch) {
                append("APK signing SHA-1 mismatch! Installed APK is signed with $sha1, ")
                append("which does not match the registered OAuth client (${FirebaseDiagnostics.REGISTERED_DEBUG_SHA1}). ")
                append("Install the APK built directly from AI Studio instead of an unsigned/re-signed GitHub build.")
            } else {
                append("Google OAuth did not complete (result=$resultCode). ")
                if (!intentDetails.isNullOrBlank()) {
                    append(intentDetails).append(' ')
                }
                append("Ensure your Google account is added as a Test User and Gmail, Calendar, Drive, People, Docs, and Sheets APIs are enabled on project gen-lang-client-0143895942.")
            }
        }
    }

    suspend fun authorizeService(
        context: Context,
        service: WorkspaceService
    ): Result<OAuthAuthorizeOutcome> = runCatching {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(service.scopes.map { Scope(it) })
            .build()
        val result = authorizeAwait(context, request)
        if (result.hasResolution()) {
            val pi = result.pendingIntent
                ?: throw IllegalStateException("Google OAuth requires consent but returned no PendingIntent.")
            OAuthAuthorizeOutcome.NeedsResolution(pi)
        } else {
            val token = result.accessToken
                ?: throw IllegalStateException("Authorization succeeded without an access token.")
            storeAuthorizedToken(service, token)
            OAuthAuthorizeOutcome.Authorized(token)
        }
    }.onFailure { err ->
        markError(service, err.localizedMessage ?: "OAuth authorization failed.")
    }

    suspend fun authorizeAll(context: Context): Result<OAuthAuthorizeOutcome> = runCatching {
        val allScopes = WorkspaceService.entries
            .flatMap { it.scopes }
            .distinct()
            .map { Scope(it) }
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(allScopes)
            .build()
        val result = authorizeAwait(context, request)
        if (result.hasResolution()) {
            val pi = result.pendingIntent
                ?: throw IllegalStateException("Consent dialog PendingIntent missing.")
            OAuthAuthorizeOutcome.NeedsResolution(pi)
        } else {
            val token = result.accessToken
                ?: throw IllegalStateException("Authorization succeeded without an access token.")
            WorkspaceService.entries.forEach { storeAuthorizedToken(it, token) }
            OAuthAuthorizeOutcome.Authorized(token)
        }
    }

    fun handleResolutionIntent(
        context: Context,
        targetServices: List<WorkspaceService>,
        data: Intent?
    ): Result<String> = runCatching {
        if (data == null) throw IllegalStateException("Authorization returned no result data.")
        val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        val token = result.accessToken
            ?: throw IllegalStateException("No access token returned from Google consent.")
        targetServices.forEach { storeAuthorizedToken(it, token) }
        token
    }.onFailure { err ->
        val msg = if (err is ApiException) {
            "Google OAuth ${CommonStatusCodes.getStatusCodeString(err.statusCode)} (${err.statusCode}): ${err.localizedMessage.orEmpty()}"
        } else {
            err.localizedMessage ?: "Consent canceled or failed."
        }
        targetServices.forEach { markError(it, msg) }
    }

    suspend fun clearServiceToken(context: Context, service: WorkspaceService) {
        val token = inMemoryTokens.remove(service)
        if (!token.isNullOrBlank()) {
            runCatching {
                clearTokenAwait(context, token)
            }
        }
        _states.update { current ->
            current + (service to WorkspaceConnectionState(service = service))
        }
    }

    suspend fun revokeAll(activity: Activity): Result<Unit> = runCatching {
        val tokens = inMemoryTokens.values.distinct()
        tokens.forEach { token ->
            runCatching { clearTokenAwait(activity, token) }
        }
        val allScopes = WorkspaceService.entries
            .flatMap { it.scopes }
            .distinct()
            .map { Scope(it) }
        runCatching {
            revokeAwait(activity, allScopes)
        }
        inMemoryTokens.clear()
        _states.value = WorkspaceService.entries.associateWith { WorkspaceConnectionState(service = it) }
    }

    fun updateSyncSummary(service: WorkspaceService, summary: String) {
        _states.update { current ->
            val existing = current[service] ?: WorkspaceConnectionState(service = service)
            current + (
                service to existing.copy(
                    status = WorkspaceConnectionStatus.CONNECTED,
                    lastSyncedSummary = summary,
                    errorMessage = null
                )
                )
        }
    }

    private fun storeAuthorizedToken(service: WorkspaceService, token: String) {
        inMemoryTokens[service] = token
        _states.update { current ->
            val existing = current[service] ?: WorkspaceConnectionState(service = service)
            current + (
                service to existing.copy(
                    status = WorkspaceConnectionStatus.CONNECTED,
                    errorMessage = null
                )
                )
        }
    }

    private fun markError(service: WorkspaceService, message: String) {
        _states.update { current ->
            val existing = current[service] ?: WorkspaceConnectionState(service = service)
            current + (
                service to existing.copy(
                    status = WorkspaceConnectionStatus.ERROR,
                    errorMessage = message
                )
                )
        }
    }

    private suspend fun authorizeAwait(
        context: Context,
        request: AuthorizationRequest
    ): AuthorizationResult = suspendCancellableCoroutine { cont ->
        Identity.getAuthorizationClient(context)
            .authorize(request)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            .addOnFailureListener { exc ->
                if (cont.isActive) cont.resumeWithException(exc)
            }
    }

    private suspend fun clearTokenAwait(context: Context, token: String) =
        suspendCancellableCoroutine { cont ->
            val req = ClearTokenRequest.builder().setToken(token).build()
            Identity.getAuthorizationClient(context)
                .clearToken(req)
                .addOnSuccessListener { if (cont.isActive) cont.resume(Unit) }
                .addOnFailureListener { exc -> if (cont.isActive) cont.resumeWithException(exc) }
        }

    private suspend fun revokeAwait(activity: Activity, scopes: List<Scope>) =
        suspendCancellableCoroutine { cont ->
            val req = RevokeAccessRequest.builder().setScopes(scopes).build()
            Identity.getAuthorizationClient(activity)
                .revokeAccess(req)
                .addOnSuccessListener { if (cont.isActive) cont.resume(Unit) }
                .addOnFailureListener { exc -> if (cont.isActive) cont.resumeWithException(exc) }
        }
}
