package com.example.core.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

sealed interface WakeWordServiceStatus {
    data object Stopped : WakeWordServiceStatus
    data class Listening(val wakeWord: String) : WakeWordServiceStatus
    data class Triggered(val command: String) : WakeWordServiceStatus
    data class Error(val message: String) : WakeWordServiceStatus
}

interface WakeWordDetector {
    fun start(wakeWord: String, onWakeDetected: (String) -> Unit, onError: (String) -> Unit)
    fun stop()
}

interface VoiceServiceController {
    val status: StateFlow<WakeWordServiceStatus>
    val wakeCommands: SharedFlow<String>
    val rmsLevel: StateFlow<Float>
    fun startService(context: Context, wakeWord: String): Boolean
    fun stopService(context: Context)
}

object JarvisVoiceController : VoiceServiceController {
    const val EXTRA_WAKE_WORD = "extra_wake_word"
    const val ACTION_START = "com.example.action.VOICE_START"
    const val ACTION_STOP = "com.example.action.VOICE_STOP"

    private val _status = MutableStateFlow<WakeWordServiceStatus>(WakeWordServiceStatus.Stopped)
    override val status: StateFlow<WakeWordServiceStatus> = _status.asStateFlow()

    private val _wakeCommands = MutableSharedFlow<String>(extraBufferCapacity = 4)
    override val wakeCommands: SharedFlow<String> = _wakeCommands.asSharedFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    override val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    internal fun updateStatus(next: WakeWordServiceStatus) {
        _status.value = next
    }

    internal fun updateRms(level: Float) {
        _rmsLevel.value = level.coerceIn(0f, 1f)
    }

    internal fun emitWakeCommand(command: String) {
        _wakeCommands.tryEmit(command)
    }

    override fun startService(context: Context, wakeWord: String): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            _status.value = WakeWordServiceStatus.Error("Microphone permission is required before starting background listening.")
            return false
        }
        val intent = Intent(context, JarvisVoiceService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_WAKE_WORD, wakeWord.ifBlank { "JARVIS" })
        }
        return runCatching {
            ContextCompat.startForegroundService(context, intent)
            true
        }.getOrElse { e ->
            Log.e("JarvisVoiceController", "Failed to start foreground voice service", e)
            _status.value = WakeWordServiceStatus.Error(e.localizedMessage ?: "Unable to start microphone service.")
            false
        }
    }

    override fun stopService(context: Context) {
        runCatching {
            context.stopService(Intent(context, JarvisVoiceService::class.java))
        }
        _rmsLevel.value = 0f
        _status.value = WakeWordServiceStatus.Stopped
    }
}

class SpeechRecognizerWakeWordDetector(private val context: Context) : WakeWordDetector {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var targetWakeWord = "jarvis"
    private var callback: ((String) -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var consecutiveErrors = 0

    override fun start(
        wakeWord: String,
        onWakeDetected: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        targetWakeWord = wakeWord.trim().lowercase(Locale.US).ifBlank { "jarvis" }
        callback = onWakeDetected
        errorCallback = onError
        active = true
        consecutiveErrors = 0
        mainHandler.post { beginCycle() }
    }

    override fun stop() {
        active = false
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            destroyRecognizer()
            JarvisVoiceController.updateRms(0f)
        }
    }

    private fun destroyRecognizer() {
        recognizer?.runCatching {
            cancel()
            destroy()
        }
        recognizer = null
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active) return
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({ beginCycle() }, delayMs)
    }

    private fun beginCycle() {
        if (!active) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            errorCallback?.invoke("Speech recognition service unavailable on this device.")
            active = false
            return
        }
        destroyRecognizer()
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        consecutiveErrors = 0
                    }

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {
                        JarvisVoiceController.updateRms((rmsdB + 2f) / 12f)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        JarvisVoiceController.updateRms(0f)
                    }

                    override fun onError(error: Int) {
                        JarvisVoiceController.updateRms(0f)
                        if (!active) return
                        when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                active = false
                                errorCallback?.invoke("Microphone permission revoked.")
                            }
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleRestart(350L)
                            else -> {
                                consecutiveErrors++
                                val backoff = (consecutiveErrors * 600L).coerceAtMost(4_000L)
                                scheduleRestart(backoff)
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        JarvisVoiceController.updateRms(0f)
                        if (!active) return
                        val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val matched = candidates.firstOrNull { it.lowercase(Locale.US).contains(targetWakeWord) }
                        if (matched != null) {
                            val idx = matched.lowercase(Locale.US).indexOf(targetWakeWord)
                            val remainder = matched.substring(idx + targetWakeWord.length)
                                .trim(' ', ',', '.', ':', '!', '?')
                            callback?.invoke(remainder)
                        }
                        scheduleRestart(450L)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                startListening(intent)
            }
        } catch (e: Exception) {
            Log.w("WakeWordDetector", "Restarting recognizer after exception: ${e.message}")
            scheduleRestart(1_500L)
        }
    }
}

class JarvisVoiceService : Service() {

    private var wakeDetector: WakeWordDetector? = null
    private var currentWakeWord = "JARVIS"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == JarvisVoiceController.ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            JarvisVoiceController.updateStatus(
                WakeWordServiceStatus.Error("Microphone permission is missing.")
            )
            stopSelf()
            return START_NOT_STICKY
        }

        currentWakeWord = intent?.getStringExtra(JarvisVoiceController.EXTRA_WAKE_WORD)
            ?.trim()
            ?.uppercase(Locale.US)
            ?.ifBlank { "JARVIS" }
            ?: "JARVIS"

        ensureNotificationChannel()
        val notification = buildNotification("Listening for \"$currentWakeWord\"...")
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot enter foreground microphone service", e)
            JarvisVoiceController.updateStatus(
                WakeWordServiceStatus.Error(e.localizedMessage ?: "Android blocked background microphone start.")
            )
            stopSelf()
            return START_NOT_STICKY
        }

        JarvisVoiceController.updateStatus(WakeWordServiceStatus.Listening(currentWakeWord))
        wakeDetector?.stop()
        wakeDetector = SpeechRecognizerWakeWordDetector(applicationContext).also { detector ->
            detector.start(
                wakeWord = currentWakeWord,
                onWakeDetected = { command ->
                    JarvisVoiceController.updateStatus(WakeWordServiceStatus.Triggered(command))
                    JarvisVoiceController.emitWakeCommand(command)
                    val openIntent = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_OPEN_VOICE_HUD, true)
                        putExtra(MainActivity.EXTRA_WAKE_COMMAND, command)
                    }
                    runCatching { startActivity(openIntent) }
                },
                onError = { message ->
                    JarvisVoiceController.updateStatus(WakeWordServiceStatus.Error(message))
                    stopSelf()
                }
            )
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeDetector?.stop()
        wakeDetector = null
        JarvisVoiceController.updateRms(0f)
        if (JarvisVoiceController.status.value !is WakeWordServiceStatus.Error) {
            JarvisVoiceController.updateStatus(WakeWordServiceStatus.Stopped)
        }
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.voice_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while JARVIS listens for your wake word."
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openPending = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_OPEN_VOICE_HUD, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this,
            101,
            Intent(this, JarvisVoiceService::class.java).apply {
                action = JarvisVoiceController.ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("JARVIS Voice Active")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.action_stop_listening), stopPending)
            .build()
    }

    private companion object {
        const val TAG = "JarvisVoiceService"
        const val CHANNEL_ID = "jarvis_voice_fgs"
        const val NOTIFICATION_ID = 4101
    }
}
