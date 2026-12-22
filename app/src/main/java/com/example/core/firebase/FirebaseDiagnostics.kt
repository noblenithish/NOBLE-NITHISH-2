package com.example.core.firebase

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.google.firebase.FirebaseApp
import java.security.MessageDigest

data class FirebaseDiagnosticReport(
    val packageName: String,
    val hasGoogleAppId: Boolean,
    val hasGoogleApiKey: Boolean,
    val hasWebClientId: Boolean,
    val projectId: String?,
    val firebaseInitialized: Boolean,
    val authError: String?,
    val apkSha1: String?,
    val signingMatchesRegistered: Boolean?,
    val summaryReason: String
)

object FirebaseDiagnostics {
    const val REGISTERED_DEBUG_SHA1 =
        "58:67:F8:14:B4:44:70:1C:23:D6:1A:68:BD:BD:A3:30:90:FC:29:FC"

    fun appSigningSha1(context: Context): String? = runCatching {
        val pm = context.packageManager
        val pkg = context.packageName
        val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            val sig = if (signingInfo?.hasMultipleSigners() == true) {
                signingInfo.apkContentsSigners.firstOrNull()
            } else {
                signingInfo?.signingCertificateHistory?.firstOrNull()
            }
            sig?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        }
        certBytes?.let { bytes ->
            val digest = MessageDigest.getInstance("SHA-1").digest(bytes)
            digest.joinToString(":") { b -> "%02X".format(b) }
        }
    }.getOrNull()

    fun inspect(
        context: Context,
        initError: String? = null,
        authError: String? = null
    ): FirebaseDiagnosticReport {
        val appCtx = context.applicationContext
        val res = appCtx.resources
        val pkg = appCtx.packageName

        val hasGoogleAppId = res.getIdentifier("google_app_id", "string", pkg) != 0
        val hasGoogleApiKey = res.getIdentifier("google_api_key", "string", pkg) != 0
        val hasWebClientId = res.getIdentifier("default_web_client_id", "string", pkg) != 0
        val projectIdRes = res.getIdentifier("project_id", "string", pkg)
        val projectId = if (projectIdRes != 0) runCatching { appCtx.getString(projectIdRes) }.getOrNull() else null
        val firebaseInit = runCatching { FirebaseApp.getApps(appCtx).isNotEmpty() }.getOrDefault(false)
        val sha1 = appSigningSha1(appCtx)
        val matches = sha1?.equals(REGISTERED_DEBUG_SHA1, ignoreCase = true)

        val reason = when {
            !hasGoogleAppId ->
                "On-Device Mode • This APK was built without app/google-services.json (install the AI Studio APK)."
            !firebaseInit ->
                "On-Device Mode • Firebase failed to initialize${initError?.let { ": $it" } ?: "."}"
            authError != null ->
                "On-Device Mode • Firebase Auth failed: $authError"
            matches == false ->
                "APK SHA-1 mismatch — Google Sign-In & OAuth require the AI Studio debug keystore."
            else ->
                "Firebase ready ($projectId)"
        }

        return FirebaseDiagnosticReport(
            packageName = pkg,
            hasGoogleAppId = hasGoogleAppId,
            hasGoogleApiKey = hasGoogleApiKey,
            hasWebClientId = hasWebClientId,
            projectId = projectId,
            firebaseInitialized = firebaseInit,
            authError = authError,
            apkSha1 = sha1,
            signingMatchesRegistered = matches,
            summaryReason = reason
        )
    }

    fun formatReport(report: FirebaseDiagnosticReport): String = buildString {
        appendLine("Package: ${report.packageName}")
        appendLine("google_app_id bundled: ${if (report.hasGoogleAppId) "YES" else "NO (missing google-services.json)"}")
        appendLine("google_api_key bundled: ${if (report.hasGoogleApiKey) "YES" else "NO"}")
        appendLine("default_web_client_id bundled: ${if (report.hasWebClientId) "YES" else "NO"}")
        appendLine("Project ID: ${report.projectId ?: "(missing)"}")
        appendLine("FirebaseApp initialized: ${if (report.firebaseInitialized) "YES" else "NO"}")
        if (!report.authError.isNullOrBlank()) {
            appendLine("Auth error: ${report.authError}")
        }
        appendLine()
        appendLine("Installed APK SHA-1:")
        appendLine(report.apkSha1 ?: "(unavailable)")
        appendLine("Registered OAuth SHA-1:")
        appendLine(REGISTERED_DEBUG_SHA1)
        when (report.signingMatchesRegistered) {
            true -> appendLine("Signing match: YES")
            false -> appendLine("Signing match: NO (re-install APK built directly from AI Studio)")
            null -> Unit
        }
    }.trim()
}
