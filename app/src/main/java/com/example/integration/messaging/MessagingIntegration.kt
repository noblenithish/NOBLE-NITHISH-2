package com.example.integration.messaging

import com.example.integration.android.AndroidDeviceController
import com.example.integration.services.IntegrationStatus
import com.example.integration.services.ServiceIntegrationDescriptor

/**
 * Extensible communication interface for SMS and future supported messaging apps.
 */
interface MessagingIntegration {
    fun prepareMessage(recipient: String, body: String): Result<String>
    fun status(): ServiceIntegrationDescriptor
}

class SmsMessagingIntegration(
    private val deviceController: AndroidDeviceController
) : MessagingIntegration {

    override fun prepareMessage(recipient: String, body: String): Result<String> =
        deviceController.prepareSms(recipient, body)

    override fun status(): ServiceIntegrationDescriptor = ServiceIntegrationDescriptor(
        id = "messaging",
        name = "SMS & Messaging",
        category = "Email & Communication",
        status = IntegrationStatus.DEEP_LINK,
        capabilities = "Prepares SMS drafts via Android's smsto: Intent after explicit confirmation. Additional messaging apps require official SDKs.",
        activationNote = "No silent SMS sending — user always confirms and sends from the messaging app."
    )
}
