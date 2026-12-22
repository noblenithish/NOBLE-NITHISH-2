package com.example.core.speech

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Safely mutes Android's SpeechRecognizer start/stop chime streams for a brief window
 * and guarantees idempotent restoration on ready/end/results/error/stop/timeout so
 * device volume is never left muted.
 */
class RecognitionToneMuter(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val savedVolumes = mutableMapOf<Int, Int>()
    private var isMuted = false

    private val safetyRestoreRunnable = Runnable { restore() }

    private val targetStreams = intArrayOf(
        AudioManager.STREAM_SYSTEM,
        AudioManager.STREAM_NOTIFICATION
    )

    @Synchronized
    fun muteTemporarily(timeoutMs: Long = 1_400L) {
        val am = audioManager ?: return
        if (am.isVolumeFixed) return
        mainHandler.removeCallbacks(safetyRestoreRunnable)
        if (!isMuted) {
            savedVolumes.clear()
            for (stream in targetStreams) {
                runCatching {
                    val current = am.getStreamVolume(stream)
                    savedVolumes[stream] = current
                    if (current > 0) {
                        am.setStreamVolume(stream, 0, 0)
                    }
                }.onFailure { e ->
                    Log.d(TAG, "Cannot mute stream $stream (likely DND restriction): ${e.message}")
                }
            }
            isMuted = true
        }
        mainHandler.postDelayed(safetyRestoreRunnable, timeoutMs)
    }

    @Synchronized
    fun restoreSoon(delayMs: Long = 220L) {
        if (!isMuted) return
        mainHandler.removeCallbacks(safetyRestoreRunnable)
        mainHandler.postDelayed(safetyRestoreRunnable, delayMs)
    }

    @Synchronized
    fun restore() {
        mainHandler.removeCallbacks(safetyRestoreRunnable)
        if (!isMuted) return
        val am = audioManager
        if (am != null && !am.isVolumeFixed) {
            for ((stream, vol) in savedVolumes) {
                runCatching {
                    am.setStreamVolume(stream, vol, 0)
                }.onFailure { e ->
                    Log.d(TAG, "Cannot restore stream $stream: ${e.message}")
                }
            }
        }
        savedVolumes.clear()
        isMuted = false
    }

    private companion object {
        const val TAG = "RecognitionToneMuter"
    }
}
