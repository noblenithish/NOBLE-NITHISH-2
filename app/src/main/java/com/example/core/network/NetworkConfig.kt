package com.example.core.network

/**
 * Network configuration scaffold for future authorized REST integrations
 * (e.g., Gmail OAuth API, Google Calendar API, or a custom LLM backend proxy).
 *
 * No API keys or secrets are stored here. Cloud AI currently routes through
 * Firebase AI Logic with App Check attestation.
 */
enum class NetworkEnvironment {
    FIREBASE_AI_LOGIC_ONLY,
    CUSTOM_PROXY_UNCONFIGURED
}

data class NetworkEndpointConfig(
    val environment: NetworkEnvironment = NetworkEnvironment.FIREBASE_AI_LOGIC_ONLY,
    val baseUrl: String? = null,
    val connectTimeoutSeconds: Long = 20L,
    val readTimeoutSeconds: Long = 40L,
    val isProxyConfigured: Boolean = false
)

interface NetworkConfigProvider {
    fun currentConfig(): NetworkEndpointConfig
    fun statusSummary(): String
}

class DefaultNetworkConfigProvider : NetworkConfigProvider {
    override fun currentConfig(): NetworkEndpointConfig = NetworkEndpointConfig()

    override fun statusSummary(): String =
        "Cloud AI uses Firebase AI Logic (App Check protected). " +
            "Retrofit/OkHttp dependencies are intentionally kept disabled until OAuth REST APIs are provisioned."
}
