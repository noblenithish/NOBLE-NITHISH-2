package com.example.feature.screenintelligence

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface CaptureState {
    data object Idle : CaptureState
    data object Capturing : CaptureState
    data class Captured(val bitmap: Bitmap, val capturedAt: Long = System.currentTimeMillis()) : CaptureState
    data class Error(val message: String) : CaptureState
}

interface ScreenIntelligenceController {
    val state: StateFlow<CaptureState>
    fun requestSingleCapture(context: Context, resultCode: Int, data: Intent)
    fun clearCapture()
}

object ScreenCaptureBridge : ScreenIntelligenceController {
    const val EXTRA_RESULT_CODE = "extra_result_code"
    const val EXTRA_RESULT_DATA = "extra_result_data"

    private val _state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    override val state: StateFlow<CaptureState> = _state.asStateFlow()

    internal fun updateState(next: CaptureState) {
        _state.value = next
    }

    override fun clearCapture() {
        _state.value = CaptureState.Idle
    }

    override fun requestSingleCapture(context: Context, resultCode: Int, data: Intent) {
        if (resultCode != Activity.RESULT_OK) {
            _state.value = CaptureState.Error("Screen-sharing permission was cancelled.")
            return
        }
        val intent = Intent(context, ScreenCaptureService::class.java).apply {
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
        }
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure { e ->
            Log.e("ScreenCaptureBridge", "Failed to start ScreenCaptureService", e)
            _state.value = CaptureState.Error(e.localizedMessage ?: "Unable to start screen capture service.")
        }
    }
}

class ScreenCaptureService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var frameDelivered = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType)
        } catch (e: Exception) {
            ScreenCaptureBridge.updateState(CaptureState.Error(e.localizedMessage ?: "Cannot start screen capture."))
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(ScreenCaptureBridge.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(ScreenCaptureBridge.EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(ScreenCaptureBridge.EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || data == null) {
            ScreenCaptureBridge.updateState(CaptureState.Error("Screen capture consent data missing."))
            stopSelf()
            return START_NOT_STICKY
        }

        ScreenCaptureBridge.updateState(CaptureState.Capturing)
        frameDelivered = false
        captureSingleFrame(resultCode, data)
        return START_NOT_STICKY
    }

    private fun captureSingleFrame(resultCode: Int, data: Intent) {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            failAndStop("MediaProjection service unavailable.")
            return
        }

        val projection = try {
            manager.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            failAndStop(e.localizedMessage ?: "Screen projection authorization failed.")
            return
        }
        if (projection == null) {
            failAndStop("Could not obtain MediaProjection session.")
            return
        }
        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                cleanupResources()
            }
        }, mainHandler)

        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val rawWidth = metrics.widthPixels.coerceAtLeast(360)
        val rawHeight = metrics.heightPixels.coerceAtLeast(640)
        val scale = (1080f / maxOf(rawWidth, rawHeight)).coerceAtMost(1f)
        val width = (rawWidth * scale).toInt().coerceAtLeast(2)
        val height = (rawHeight * scale).toInt().coerceAtLeast(2)
        val density = metrics.densityDpi

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "JarvisScreenIntel",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )

        reader.setOnImageAvailableListener({ ir ->
            if (frameDelivered) return@setOnImageAvailableListener
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width
                val paddedBitmap = Bitmap.createBitmap(
                    width + rowPadding / pixelStride,
                    height,
                    Bitmap.Config.ARGB_8888
                )
                paddedBitmap.copyPixelsFromBuffer(buffer)
                val cropped = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
                if (paddedBitmap !== cropped) paddedBitmap.recycle()
                frameDelivered = true
                ScreenCaptureBridge.updateState(CaptureState.Captured(cropped))
                cleanupResources()
                stopSelf()
            } catch (e: Exception) {
                failAndStop(e.localizedMessage ?: "Failed to read captured frame.")
            } finally {
                image.close()
            }
        }, mainHandler)

        // Safety timeout so foreground service never stays open indefinitely
        mainHandler.postDelayed({
            if (!frameDelivered) {
                failAndStop("Timed out waiting for screen frame.")
            }
        }, 6_000L)
    }

    private fun failAndStop(message: String) {
        if (!frameDelivered) {
            ScreenCaptureBridge.updateState(CaptureState.Error(message))
        }
        cleanupResources()
        stopSelf()
    }

    private fun cleanupResources() {
        mainHandler.removeCallbacksAndMessages(null)
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
    }

    override fun onDestroy() {
        cleanupResources()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.screen_capture_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("JARVIS Screen Intelligence")
            .setContentText("Capturing a single frame for your request...")
            .setOngoing(true)
            .build()

    private companion object {
        const val CHANNEL_ID = "jarvis_screen_capture"
        const val NOTIFICATION_ID = 4102
    }
}
