package com.example.feature.services

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.di.AppContainer
import com.example.feature.common.HudStatusPill
import com.example.integration.oauth.OAuthAuthorizeOutcome
import com.example.integration.oauth.WorkspaceConnectionStatus
import com.example.integration.oauth.WorkspaceService
import com.example.integration.services.IntegrationStatus
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectedServicesScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val oauthManager = container.googleWorkspaceOAuth
    val oauthStates by oauthManager.states.collectAsStateWithLifecycle()
    val descriptors = remember { container.serviceDescriptors() }

    var statusMessage by remember { mutableStateOf<String?>(null) }
    var busyService by remember { mutableStateOf<String?>(null) }
    val hostActivity = remember(context) { context.findHostActivity() }

    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val targets = oauthManager.consumePendingServices()
        val authContext = hostActivity ?: context
        if (activityResult.resultCode == Activity.RESULT_OK && targets.isNotEmpty()) {
            val res = oauthManager.handleResolutionIntent(authContext, targets, activityResult.data)
            statusMessage = res.fold(
                onSuccess = {
                    val names = targets.joinToString(", ") { it.displayName }
                    "Connected Google OAuth for $names."
                },
                onFailure = { it.localizedMessage ?: "Google OAuth consent failed." }
            )
        } else {
            statusMessage = oauthManager.diagnoseAuthorizationFailure(
                context = authContext,
                resultCode = activityResult.resultCode,
                data = activityResult.data
            )
        }
    }

    fun startAuthorize(services: List<WorkspaceService>) {
        val authContext = hostActivity ?: context
        scope.launch {
            busyService = if (services.size > 1) "all" else services.firstOrNull()?.name
            val outcomeResult = if (services.size > 1) {
                oauthManager.authorizeAll(authContext)
            } else {
                oauthManager.authorizeService(authContext, services.first())
            }
            busyService = null
            outcomeResult.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is OAuthAuthorizeOutcome.Authorized -> {
                            statusMessage = "Connected ${services.joinToString(", ") { it.displayName }}."
                        }
                        is OAuthAuthorizeOutcome.NeedsResolution -> {
                            oauthManager.setPendingServices(services)
                            consentLauncher.launch(
                                IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build()
                            )
                        }
                    }
                },
                onFailure = { err ->
                    statusMessage = err.localizedMessage ?: "Unable to start Google OAuth flow."
                }
            )
        }
    }

    fun runLiveSync(service: WorkspaceService) {
        val token = oauthManager.accessTokenFor(service)
        if (token.isNullOrBlank()) {
            startAuthorize(listOf(service))
            return
        }
        scope.launch {
            busyService = "sync_${service.name}"
            val result = when (service) {
                WorkspaceService.GMAIL -> container.workspaceApi.listRecentGmail(token)
                WorkspaceService.CALENDAR -> container.workspaceApi.listUpcomingCalendarEvents(token)
                WorkspaceService.DRIVE -> container.workspaceApi.searchDriveFiles(token, "")
                WorkspaceService.CONTACTS -> container.workspaceApi.searchContacts(token, "")
                WorkspaceService.DOCS -> Result.success("Google Docs OAuth ready. Ask JARVIS to read any Doc ID or link.")
                WorkspaceService.SHEETS -> Result.success("Google Sheets OAuth ready. Ask JARVIS to read any Sheet ID or link.")
            }
            busyService = null
            result.fold(
                onSuccess = { summary ->
                    oauthManager.updateSyncSummary(service, summary)
                    statusMessage = "${service.displayName}:\n$summary"
                },
                onFailure = { err ->
                    statusMessage = "${service.displayName} sync failed: ${err.localizedMessage ?: "Error"}"
                }
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.services_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("services_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            statusMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { statusMessage = null },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            // Google Workspace OAuth Hub
            val diag = remember(context) { com.example.core.firebase.FirebaseDiagnostics.inspect(context) }
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Google Workspace OAuth 2.0", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Tokens are kept in memory only and requested via Google Identity Services consent. " +
                            "Authorize all apps together or connect individually.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = buildString {
                            append("Firebase config: ")
                            append(if (diag.hasGoogleAppId) "bundled (${diag.projectId})" else "MISSING")
                            append(" • Signing match: ")
                            append(
                                when (diag.signingMatchesRegistered) {
                                    true -> "OK"
                                    false -> "MISMATCH"
                                    null -> "unknown"
                                }
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (diag.hasGoogleAppId && diag.signingMatchesRegistered == true) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { startAuthorize(WorkspaceService.entries) },
                            enabled = busyService == null,
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("oauth_connect_all_button")
                        ) {
                            Text(if (busyService == "all") "Opening..." else "Connect All")
                        }
                        OutlinedButton(
                            onClick = {
                                val act = context.findHostActivity()
                                if (act != null) {
                                    scope.launch {
                                        oauthManager.revokeAll(act)
                                        statusMessage = "Revoked Google Workspace access tokens."
                                    }
                                } else {
                                    statusMessage = "Unable to resolve Activity for revocation."
                                }
                            },
                            enabled = busyService == null,
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("oauth_revoke_all_button")
                        ) {
                            Text("Revoke")
                        }
                    }
                }
            }

            Text("GOOGLE APPS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)

            WorkspaceService.entries.forEach { service ->
                val state = oauthStates[service]
                val connected = state?.status == WorkspaceConnectionStatus.CONNECTED
                val accent = when (state?.status) {
                    WorkspaceConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.tertiary
                    WorkspaceConnectionStatus.ERROR -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.secondary
                }
                val badge = when (state?.status) {
                    WorkspaceConnectionStatus.CONNECTED -> "Connected"
                    WorkspaceConnectionStatus.ERROR -> "Error"
                    else -> "Not Connected"
                }
                val icon = when (service) {
                    WorkspaceService.GMAIL -> Icons.Rounded.Email
                    WorkspaceService.CALENDAR -> Icons.Rounded.CalendarMonth
                    WorkspaceService.DRIVE -> Icons.Rounded.FolderOpen
                    WorkspaceService.CONTACTS -> Icons.Rounded.Contacts
                    WorkspaceService.DOCS -> Icons.Rounded.Description
                    WorkspaceService.SHEETS -> Icons.Rounded.TableChart
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(service.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        service.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            HudStatusPill(label = badge, accentColor = accent)
                        }

                        if (!state?.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state!!.errorMessage!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else if (!state?.lastSyncedSummary.isNullOrBlank()) {
                            Text(
                                text = state!!.lastSyncedSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 4
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (connected) {
                                FilledTonalButton(
                                    onClick = { runLiveSync(service) },
                                    enabled = busyService == null,
                                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                                ) {
                                    Text(if (busyService == "sync_${service.name}") "Syncing..." else "Sync / Test")
                                }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            oauthManager.clearServiceToken(context, service)
                                            statusMessage = "Disconnected ${service.displayName} token."
                                        }
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text("Disconnect")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { startAuthorize(listOf(service)) },
                                    enabled = busyService == null,
                                    modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                                        .testTag("oauth_connect_${service.name.lowercase()}")
                                ) {
                                    Text(if (busyService == service.name) "Authorizing..." else "Connect ${service.displayName}")
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text("DEVICE & DEEP-LINK INTEGRATIONS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)

            descriptors.filter { it.id !in setOf("gmail", "calendar") }.forEach { svc ->
                val accent = when (svc.status) {
                    IntegrationStatus.ACTIVE -> MaterialTheme.colorScheme.tertiary
                    IntegrationStatus.DEEP_LINK -> MaterialTheme.colorScheme.primary
                    IntegrationStatus.OAUTH_REQUIRED -> MaterialTheme.colorScheme.secondary
                    IntegrationStatus.UNAVAILABLE -> MaterialTheme.colorScheme.error
                }
                val icon = when (svc.id) {
                    "messaging" -> Icons.Rounded.Sms
                    "shopping" -> Icons.Rounded.ShoppingBag
                    "booking" -> Icons.Rounded.LocalMovies
                    else -> Icons.Rounded.Extension
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(svc.name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        svc.category,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            HudStatusPill(label = svc.status.label, accentColor = accent)
                        }
                        Text(svc.capabilities, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = {
                                val res = when (svc.id) {
                                    "messaging" -> container.messagingIntegration.prepareMessage("", "Hello from JARVIS")
                                    "shopping" -> container.shoppingIntegration.searchProducts("wireless headphones")
                                    else -> container.bookingIntegration.searchMovies("movies tonight")
                                }
                                statusMessage = res.fold(
                                    onSuccess = { it },
                                    onFailure = { it.localizedMessage ?: "Action unavailable on this device." }
                                )
                            },
                            modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                        ) {
                            Text(
                                when (svc.id) {
                                    "messaging" -> "Test SMS Composer Intent"
                                    "shopping" -> "Open Shopping Search"
                                    else -> "Open Movie Showtimes Search"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
