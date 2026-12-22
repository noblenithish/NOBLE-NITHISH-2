package com.example.core.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as AndroidTtsVoice
import android.util.Log
import com.example.data.local.JarvisVoiceProfile
import com.example.data.local.OnboardingPreferences
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

sealed interface SpeechListenState {
    data object Idle : SpeechListenState
    data object Listening : SpeechListenState
    data class Error(val message: String) : SpeechListenState
}

interface SpeechInputService {
    val state: StateFlow<SpeechListenState>
    val partialText: StateFlow<String>
    val rmsLevel: StateFlow<Float>
    fun isAvailable(): Boolean
    fun startListening(onFinalResult: (String) -> Unit)
    fun stopListening()
}

interface SpeechOutputService {
    val isSpeaking: StateFlow<Boolean>
    fun speak(text: String, pitch: Float = 1.0f, rate: Float = 1.0f, onComplete: (() -> Unit)? = null)
    fun stop()
    fun shutdown()
}

class AndroidSpeechInputService(private val context: Context) : SpeechInputService {

    private var recognizer: SpeechRecognizer? = null
    private val toneMuter = RecognitionToneMuter(context.applicationContext)

    private val _state = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
    override val state: StateFlow<SpeechListenState> = _state.asStateFlow()

    private val _partialText = MutableStateFlow("")
    override val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    override val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    override fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    override fun startListening(onFinalResult: (String) -> Unit) {
        if (!isAvailable()) {
            _state.value = SpeechListenState.Error("Speech recognition service is unavailable on this device.")
            return
        }
        stopListening()
        _partialText.value = ""
        _state.value = SpeechListenState.Listening
        toneMuter.muteTemporarily(timeoutMs = 1_500L)

        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value = SpeechListenState.Listening
                    toneMuter.restoreSoon(delayMs = 260L)
                }

                override fun onBeginningOfSpeech() {
                    toneMuter.restore()
                }

                override fun onRmsChanged(rmsdB: Float) {
                    _rmsLevel.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    toneMuter.muteTemporarily(timeoutMs = 900L)
                }

                override fun onError(error: Int) {
                    toneMuter.restoreSoon(delayMs = 280L)
                    _rmsLevel.value = 0f
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Tap the orb to try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                        else -> "Voice recognition interrupted (code $error)."
                    }
                    _state.value = SpeechListenState.Error(msg)
                }

                override fun onResults(results: Bundle?) {
                    toneMuter.restoreSoon(delayMs = 280L)
                    _rmsLevel.value = 0f
                    _state.value = SpeechListenState.Idle
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (text.isNotBlank()) {
                        onFinalResult(text)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        _partialText.value = partial
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }
            startListening(intent)
        }
    }

    override fun stopListening() {
        _rmsLevel.value = 0f
        if (recognizer != null) {
            toneMuter.muteTemporarily(timeoutMs = 700L)
        }
        recognizer?.runCatching {
            stopListening()
            destroy()
        }
        recognizer = null
        toneMuter.restoreSoon(delayMs = 260L)
        if (_state.value is SpeechListenState.Listening) {
            _state.value = SpeechListenState.Idle
        }
    }
}

class JarvisSpeechOutputService(
    context: Context,
    private val onboardingPreferences: OnboardingPreferences
) : SpeechOutputService {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val generationCounter = AtomicLong(0L)

    private var activeSpeakJob: Job? = null
    private var activeAudioTrack: AudioTrack? = null
    private val trackLock = Any()

    private var tts: TextToSpeech? = null
    private var isLocalTtsReady = false
    private var cachedTtsKey: Pair<String, String>? = null
    private var cachedTtsModel: GenerativeModel? = null

    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    init {
        tts = runCatching {
            TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    configureJarvisFallbackVoice()
                    isLocalTtsReady = true
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Local TextToSpeech unavailable", e)
        }.getOrNull()
    }

    override fun speak(text: String, pitch: Float, rate: Float, onComplete: (() -> Unit)?) {
        val clean = sanitizeForSpeech(text)
        if (clean.isBlank()) {
            onComplete?.invoke()
            return
        }

        val myGeneration = generationCounter.incrementAndGet()
        cancelPlaybackOnly()

        activeSpeakJob = scope.launch {
            _isSpeaking.value = true
            var completedNaturally = false
            try {
                val profile = onboardingPreferences.voiceProfile.first()
                val firebaseReady = com.google.firebase.FirebaseApp.getApps(appContext).isNotEmpty()
                if (firebaseReady && profile != JarvisVoiceProfile.OFFLINE_DEVICE) {
                    val aiSucceeded = tryGeminiSpeechWithRetry(
                        cleanText = clean,
                        profile = profile,
                        pitch = pitch,
                        rate = rate,
                        generation = myGeneration
                    )
                    if (aiSucceeded) {
                        completedNaturally = true
                        return@launch
                    }
                }

                if (isActive && generationCounter.get() == myGeneration) {
                    speakWithLocalBritishTts(
                        cleanText = clean,
                        pitch = pitch,
                        rate = rate,
                        generation = myGeneration,
                        onDone = {
                            if (generationCounter.get() == myGeneration) {
                                _isSpeaking.value = false
                                onComplete?.invoke()
                            }
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Speech synthesis failed", e)
                if (generationCounter.get() == myGeneration) {
                    _isSpeaking.value = false
                    onComplete?.invoke()
                }
            } finally {
                if (completedNaturally && generationCounter.get() == myGeneration) {
                    _isSpeaking.value = false
                    onComplete?.invoke()
                }
            }
        }
    }

    override fun stop() {
        generationCounter.incrementAndGet()
        cancelPlaybackOnly()
        _isSpeaking.value = false
    }

    override fun shutdown() {
        generationCounter.incrementAndGet()
        cancelPlaybackOnly()
        _isSpeaking.value = false
        scope.cancel()
        tts?.runCatching {
            stop()
            shutdown()
        }
        tts = null
    }

    private fun cancelPlaybackOnly() {
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        synchronized(trackLock) {
            activeAudioTrack?.runCatching {
                pause()
                flush()
                stop()
                release()
            }
            activeAudioTrack = null
        }
        tts?.runCatching { stop() }
    }

    @OptIn(PublicPreviewAPI::class)
    private fun getOrCreateTtsModel(profile: JarvisVoiceProfile): GenerativeModel {
        val key = profile.voiceName to profile.languageCode
        val existing = cachedTtsModel
        if (existing != null && cachedTtsKey == key) {
            return existing
        }
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.AUDIO)
            speechConfig = SpeechConfig(
                voice = Voice(profile.voiceName),
                languageCode = profile.languageCode
            )
        }
        val created = Firebase.ai(backend = GenerativeBackend.googleAI())
            .generativeModel(
                modelName = TTS_MODEL_ID,
                generationConfig = config
            )
        cachedTtsKey = key
        cachedTtsModel = created
        return created
    }

    private suspend fun tryGeminiSpeechWithRetry(
        cleanText: String,
        profile: JarvisVoiceProfile,
        pitch: Float,
        rate: Float,
        generation: Long
    ): Boolean {
        val chunks = splitIntoSpeechChunks(cleanText, maxChunkChars = 550)
        for (attempt in 1..2) {
            if (generationCounter.get() != generation) return false
            val ok = withContext(Dispatchers.IO) {
                synthesizeAndPlayPcmChunks(
                    chunks = chunks,
                    profile = profile,
                    pitch = pitch,
                    rate = rate,
                    generation = generation
                )
            }
            if (ok) return true
            if (attempt == 1 && generationCounter.get() == generation) {
                Log.w(TAG, "Gemini TTS attempt $attempt produced no audio; retrying once.")
                delay(200L)
            }
        }
        return false
    }

    private suspend fun synthesizeAndPlayPcmChunks(
        chunks: List<String>,
        profile: JarvisVoiceProfile,
        pitch: Float,
        rate: Float,
        generation: Long
    ): Boolean {
        var audioTrack: AudioTrack? = null
        var totalFramesWritten = 0L

        return try {
            val model = getOrCreateTtsModel(profile)
            val paceDirective = when {
                rate >= 1.15f -> "a brisk, efficient pace"
                rate <= 0.88f -> "a deliberate, unhurried pace"
                else -> "a steady, poised conversational pace"
            }

            for (chunkText in chunks) {
                if (generationCounter.get() != generation) return false

                val prompt = buildString {
                    appendLine("[Audio Profile: A calm, articulate, sophisticated British AI butler]")
                    appendLine("[Director's Notes: Speak with ${profile.styleNotes} and $paceDirective]")
                    appendLine()
                    append(chunkText)
                }

                var chunkHadAudio = false
                withTimeout(25_000L) {
                    model.generateContentStream(prompt).collect { response ->
                        if (generationCounter.get() != generation) return@collect
                        val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
                        for (part in parts) {
                            if (part is InlineDataPart && part.inlineData.isNotEmpty()) {
                                val pcmBytes = part.inlineData
                                val track = audioTrack ?: createAndStartAudioTrack(pitch, rate).also {
                                    audioTrack = it
                                    synchronized(trackLock) {
                                        if (generationCounter.get() == generation) {
                                            activeAudioTrack = it
                                        }
                                    }
                                }
                                if (generationCounter.get() != generation) return@collect
                                writeAllBytes(track, pcmBytes, generation)
                                totalFramesWritten += (pcmBytes.size / BYTES_PER_FRAME)
                                chunkHadAudio = true
                            }
                        }
                    }
                }

                if (!chunkHadAudio) {
                    return false
                }
            }

            val track = audioTrack ?: return false
            awaitTrackDrain(track, totalFramesWritten, generation)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Gemini TTS synthesis/playback fell back to device voice: ${e.message}")
            false
        } finally {
            synchronized(trackLock) {
                if (activeAudioTrack === audioTrack) {
                    activeAudioTrack = null
                }
            }
            audioTrack?.runCatching {
                stop()
                release()
            }
        }
    }

    private fun createAndStartAudioTrack(pitch: Float, rate: Float): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            PCM_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(PCM_SAMPLE_RATE_HZ / 2)

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(PCM_SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .apply {
                if (kotlin.math.abs(pitch - 1.0f) > 0.03f || kotlin.math.abs(rate - 1.0f) > 0.03f) {
                    runCatching {
                        playbackParams = PlaybackParams()
                            .setPitch(pitch.coerceIn(0.75f, 1.3f))
                            .setSpeed(rate.coerceIn(0.75f, 1.4f))
                    }
                }
                play()
            }
    }

    private fun writeAllBytes(track: AudioTrack, data: ByteArray, generation: Long) {
        var offset = 0
        while (offset < data.size && generationCounter.get() == generation) {
            val written = track.write(data, offset, data.size - offset, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) break
            offset += written
        }
    }

    private suspend fun awaitTrackDrain(
        track: AudioTrack,
        totalFramesWritten: Long,
        generation: Long
    ) {
        if (totalFramesWritten <= 0L) return
        val maxWaitMs = ((totalFramesWritten * 1000L) / PCM_SAMPLE_RATE_HZ) + 1_500L
        val start = System.currentTimeMillis()
        while (generationCounter.get() == generation) {
            val played = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            if (played >= totalFramesWritten) break
            if (System.currentTimeMillis() - start > maxWaitMs) break
            delay(40L)
        }
    }

    private fun configureJarvisFallbackVoice() {
        val engine = tts ?: return
        val bestVoice = selectJarvisSystemVoice(engine)
        if (bestVoice != null) {
            engine.voice = bestVoice
            Log.d(TAG, "Selected fallback TTS voice: ${bestVoice.name} (${bestVoice.locale})")
        } else {
            val res = engine.setLanguage(Locale.UK)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale.getDefault()
            }
        }
    }

    private fun selectJarvisSystemVoice(engine: TextToSpeech): AndroidTtsVoice? {
        val voices = engine.runCatching { voices }.getOrNull().orEmpty()
        if (voices.isEmpty()) return null

        return voices
            .filter { it.locale.language == "en" }
            .maxByOrNull { voice ->
                var score = 0
                val name = voice.name.lowercase(Locale.US)
                if (voice.locale.country == "GB") score += 100
                else if (voice.locale.country == "AU") score += 40
                else if (voice.locale.country == "US") score += 20

                if (voice.quality >= AndroidTtsVoice.QUALITY_VERY_HIGH) score += 35
                else if (voice.quality >= AndroidTtsVoice.QUALITY_HIGH) score += 25

                // Common British male Google / Samsung TTS voice identifiers
                val maleHints = listOf("gbd", "rjs", "gba", "male", "daniel", "arthur", "oliver", "george", "ryan")
                val femaleHints = listOf("gbb", "gbc", "female", "serena", "kate", "martha", "libby", "sonia")
                if (maleHints.any { name.contains(it) }) score += 50
                if (femaleHints.any { name.contains(it) }) score -= 30
                if (name.contains("neural") || name.contains("network")) score += 15
                score
            }
    }

    private fun speakWithLocalBritishTts(
        cleanText: String,
        pitch: Float,
        rate: Float,
        generation: Long,
        onDone: () -> Unit
    ) {
        val engine = tts
        if (!isLocalTtsReady || engine == null) {
            onDone()
            return
        }
        // Subtle pitch lowering gives system TTS a calmer, deeper butler timbre
        val adjustedPitch = (pitch * 0.90f).coerceIn(0.65f, 1.35f)
        val adjustedRate = rate.coerceIn(0.65f, 1.5f)
        engine.setPitch(adjustedPitch)
        engine.setSpeechRate(adjustedRate)

        val expectedUtteranceId = UUID.randomUUID().toString()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (generationCounter.get() == generation) {
                    _isSpeaking.value = true
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == expectedUtteranceId) {
                    scope.launch { onDone() }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == expectedUtteranceId) {
                    scope.launch { onDone() }
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == expectedUtteranceId) {
                    scope.launch { onDone() }
                }
            }
        })
        engine.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, expectedUtteranceId)
    }

    private fun sanitizeForSpeech(raw: String): String =
        raw
            .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
            .replace("```", " ")
            .replace("`", "")
            .replace("**", "")
            .replace("*", "")
            .replace("•", ",")
            .replace(Regex("""#+\s*"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun splitIntoSpeechChunks(text: String, maxChunkChars: Int): List<String> {
        if (text.length <= maxChunkChars) return listOf(text)
        val sentences = text.split(Regex("""(?<=[.!?])\s+"""))
        val result = mutableListOf<String>()
        val current = StringBuilder()
        for (sentence in sentences) {
            if (current.isNotEmpty() && current.length + sentence.length + 1 > maxChunkChars) {
                result.add(current.toString().trim())
                current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        if (current.isNotEmpty()) {
            result.add(current.toString().trim())
        }
        return result.ifEmpty { listOf(text) }
    }

    private companion object {
        const val TAG = "JarvisSpeechOutput"
        const val TTS_MODEL_ID = "gemini-3.1-flash-tts-preview"
        const val PCM_SAMPLE_RATE_HZ = 24_000
        const val BYTES_PER_FRAME = 2 // 16-bit mono PCM
    }
}
