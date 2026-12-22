package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class JarvisVoiceProfile(
    val voiceName: String,
    val displayName: String,
    val description: String,
    val languageCode: String = "en-GB",
    val styleNotes: String
) {
    CLASSIC_JARVIS(
        voiceName = "Charon",
        displayName = "Classic JARVIS",
        description = "Calm, articulate British AI butler (HD Gemini Voice)",
        styleNotes = "a composed, crisp British Received Pronunciation accent, subtle dry poise, and steady measured clarity"
    ),
    POISED_EXECUTIVE(
        voiceName = "Algieba",
        displayName = "Poised Executive",
        description = "Warm, smooth British cadence (HD Gemini Voice)",
        styleNotes = "a warm, smooth British accent with calm executive polish and effortless clarity"
    ),
    CRISP_TACTICAL(
        voiceName = "Orus",
        displayName = "Tactical Precision",
        description = "Firm, crisp & authoritative (HD Gemini Voice)",
        styleNotes = "a firm, crisp British accent, decisive pacing, and mission-briefing authority"
    ),
    ANALYTICAL(
        voiceName = "Sadaltager",
        displayName = "Analytical Advisor",
        description = "Knowledgeable, measured tone (HD Gemini Voice)",
        styleNotes = "a thoughtful, knowledgeable British tone with balanced, unhurried precision"
    ),
    OFFLINE_DEVICE(
        voiceName = "",
        displayName = "Device British TTS (Offline)",
        description = "Local Android British voice without network",
        styleNotes = "local device speech"
    );

    companion object {
        fun fromKey(key: String?): JarvisVoiceProfile =
            entries.firstOrNull { it.name == key } ?: CLASSIC_JARVIS
    }
}

enum class LlmProviderOption(
    val label: String,
    val subtitle: String,
    val isAvailableNow: Boolean
) {
    FIREBASE_GEMINI(
        label = "Firebase AI Logic (Gemini)",
        subtitle = "Active • Zero-key App Check protected cloud inference",
        isAvailableNow = true
    ),
    CUSTOM_BACKEND(
        label = "Custom Backend Proxy",
        subtitle = "Interface ready • Configure a server proxy URL to activate",
        isAvailableNow = false
    );

    companion object {
        fun fromKey(key: String?): LlmProviderOption =
            entries.firstOrNull { it.name == key } ?: FIREBASE_GEMINI
    }
}

data class JarvisLocalSettings(
    val onboardingDone: Boolean = false,
    val voiceProfile: JarvisVoiceProfile = JarvisVoiceProfile.CLASSIC_JARVIS,
    val wakeWord: String = "JARVIS",
    val backgroundListeningEnabled: Boolean = false,
    val handsFreeMode: Boolean = true,
    val useLongTermMemory: Boolean = true,
    val privacyKillSwitch: Boolean = false,
    val llmProvider: LlmProviderOption = LlmProviderOption.FIREBASE_GEMINI
)

private val Context.jarvisDataStore by preferencesDataStore(name = "jarvis_onboarding_prefs")

class OnboardingPreferences(private val context: Context) {
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_done")
    private val keyVoiceProfile = stringPreferencesKey("voice_profile")
    private val keyWakeWord = stringPreferencesKey("wake_word")
    private val keyBackgroundListening = booleanPreferencesKey("background_listening_enabled")
    private val keyHandsFreeMode = booleanPreferencesKey("hands_free_mode")
    private val keyUseMemory = booleanPreferencesKey("use_long_term_memory")
    private val keyPrivacyKillSwitch = booleanPreferencesKey("privacy_kill_switch")
    private val keyLlmProvider = stringPreferencesKey("llm_provider")

    val onboardingDone: Flow<Boolean> = context.jarvisDataStore.data.map { prefs ->
        prefs[keyOnboardingDone] ?: false
    }

    val voiceProfile: Flow<JarvisVoiceProfile> = context.jarvisDataStore.data.map { prefs ->
        JarvisVoiceProfile.fromKey(prefs[keyVoiceProfile])
    }

    val localSettings: Flow<JarvisLocalSettings> = context.jarvisDataStore.data.map { prefs ->
        JarvisLocalSettings(
            onboardingDone = prefs[keyOnboardingDone] ?: false,
            voiceProfile = JarvisVoiceProfile.fromKey(prefs[keyVoiceProfile]),
            wakeWord = prefs[keyWakeWord].orEmpty().ifBlank { "JARVIS" },
            backgroundListeningEnabled = prefs[keyBackgroundListening] ?: false,
            handsFreeMode = prefs[keyHandsFreeMode] ?: true,
            useLongTermMemory = prefs[keyUseMemory] ?: true,
            privacyKillSwitch = prefs[keyPrivacyKillSwitch] ?: false,
            llmProvider = LlmProviderOption.fromKey(prefs[keyLlmProvider])
        )
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.jarvisDataStore.edit { prefs -> prefs[keyOnboardingDone] = done }
    }

    suspend fun setVoiceProfile(profile: JarvisVoiceProfile) {
        context.jarvisDataStore.edit { prefs -> prefs[keyVoiceProfile] = profile.name }
    }

    suspend fun setWakeWord(word: String) {
        val cleaned = word.trim().uppercase().take(20).ifBlank { "JARVIS" }
        context.jarvisDataStore.edit { prefs -> prefs[keyWakeWord] = cleaned }
    }

    suspend fun setBackgroundListeningEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs -> prefs[keyBackgroundListening] = enabled }
    }

    suspend fun setHandsFreeMode(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs -> prefs[keyHandsFreeMode] = enabled }
    }

    suspend fun setUseLongTermMemory(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs -> prefs[keyUseMemory] = enabled }
    }

    suspend fun setPrivacyKillSwitch(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs -> prefs[keyPrivacyKillSwitch] = enabled }
    }

    suspend fun setLlmProvider(provider: LlmProviderOption) {
        context.jarvisDataStore.edit { prefs -> prefs[keyLlmProvider] = provider.name }
    }
}
