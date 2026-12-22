package com.example.feature.services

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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.di.AppContainer
import com.example.feature.common.HudStatusPill
import com.example.integration.services.IntegrationStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectedServicesScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val descriptors = remember { container.serviceDescriptors() }
    var statusMessage by remember { mutableStateOf<String?>(null) }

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
            verticalArrangement = Arrangement.spacedBy(14.dp)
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
                        Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { statusMessage = null }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            descriptors.forEach { svc ->
                val accent = when (svc.status) {
                    IntegrationStatus.ACTIVE -> MaterialTheme.colorScheme.tertiary
                    IntegrationStatus.DEEP_LINK -> MaterialTheme.colorScheme.primary
                    IntegrationStatus.OAUTH_REQUIRED -> MaterialTheme.colorScheme.secondary
                    IntegrationStatus.UNAVAILABLE -> MaterialTheme.colorScheme.error
                }
                val icon = when (svc.id) {
                    "gmail" -> Icons.Rounded.Email
                    "calendar" -> Icons.Rounded.CalendarMonth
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
                                    Text(svc.name, style = MaterialTheme.typography.titleMedium)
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
                        Text(
                            svc.activationNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedButton(
                            onClick = {
                                val res = when (svc.id) {
                                    "gmail" -> container.gmailIntegration.draftEmail("", "Hello from JARVIS", "")
                                    "calendar" -> container.calendarIntegration.insertEventDraft(
                                        "JARVIS Planning Session",
                                        "Created via Connected Services",
                                        System.currentTimeMillis() + 3_600_000L
                                    )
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
                                    "gmail" -> "Test Email Draft Intent"
                                    "calendar" -> "Test Calendar Event Intent"
                                    "messaging" -> "Test SMS Composer Intent"
                                    "shopping" -> "Open Shopping Search"
                                    else -> "Open Movie Showtimes Search"
                                }
                            )
                        }
                    }
                }
            }

            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Messaging Interface", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "SMS preparation uses Android's secure smsto: Intent after explicit confirmation. Additional chat app connectors can register directly into the ActionRegistry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            statusMessage = container.deviceController.prepareSms("", "Hello from JARVIS")
                                .fold(onSuccess = { it }, onFailure = { it.localizedMessage ?: "SMS app unavailable." })
                        },
                        modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                    ) {
                        Text("Open SMS Composer")
                    }
                }
            }
        }
    }
}
