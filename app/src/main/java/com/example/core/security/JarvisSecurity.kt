package com.example.core.security

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.core.accessibility.JarvisAccessibilityBridge
import com.example.core.accessibility.JarvisAccessibilityService
import com.example.integration.android.JarvisNotificationListenerService

data class PermissionSnapshot(
    val microphoneGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
    val locationGranted: Boolean = false,
    val phoneCallGranted: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val canStartMicrophoneFgs: Boolean = false
)

class PermissionMonitor(private val context: Context) {

    fun snapshot(): PermissionSnapshot {
        val mic = hasPermission(Manifest.permission.RECORD_AUDIO)
        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val location = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val phoneCall = hasPermission(Manifest.permission.CALL_PHONE)
        val notifListener = isNotificationListenerEnabled()
        val accessibility = isAccessibilityServiceEnabled()
        return PermissionSnapshot(
            microphoneGranted = mic,
            notificationsGranted = notifications,
            locationGranted = location,
            phoneCallGranted = phoneCall,
            notificationListenerEnabled = notifListener,
            accessibilityEnabled = accessibility,
            canStartMicrophoneFgs = mic && notifications
        )
    }

    fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun isNotificationListenerEnabled(): Boolean {
        val expected = ComponentName(context, JarvisNotificationListenerService::class.java)
            .flattenToString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun isAccessibilityServiceEnabled(): Boolean {
        if (JarvisAccessibilityBridge.connected.value) return true
        val expected = ComponentName(context, JarvisAccessibilityService::class.java)
            .flattenToString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun openAppDetailsSettings(): Boolean = startSettingsIntent(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    )

    fun openNotificationListenerSettings(): Boolean = startSettingsIntent(
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    )

    fun openAccessibilitySettings(): Boolean = startSettingsIntent(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    )

    fun openNotificationSettings(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startSettingsIntent(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            )
        } else {
            openAppDetailsSettings()
        }

    private fun startSettingsIntent(intent: Intent): Boolean = runCatching {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
