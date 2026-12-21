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

private val Context.jarvisDataStore by preferencesDataStore(name = "jarvis_onboarding_prefs")

class OnboardingPreferences(private val context: Context) {
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_done")
    private val keyVoiceProfile = stringPreferencesKey("voice_profile")

    val onboardingDone: Flow<Boolean> = context.jarvisDataStore.data.map { prefs ->
        prefs[keyOnboardingDone] ?: false
    }

    val voiceProfile: Flow<JarvisVoiceProfile> = context.jarvisDataStore.data.map { prefs ->
        JarvisVoiceProfile.fromKey(prefs[keyVoiceProfile])
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[keyOnboardingDone] = done
        }
    }

    suspend fun setVoiceProfile(profile: JarvisVoiceProfile) {
        context.jarvisDataStore.edit { prefs ->
            prefs[keyVoiceProfile] = profile.name
        }
    }
}
