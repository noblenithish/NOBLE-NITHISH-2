package com.example.integration.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.Locale

data class DeviceTelemetry(
    val batteryPercent: Int?,
    val isCharging: Boolean,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val sdkInt: Int
)

interface AndroidDeviceController {
    fun getTelemetry(): DeviceTelemetry
    fun launchApp(appName: String): Result<String>
    fun openWebsite(rawUrl: String): Result<String>
    fun dialOrCall(phoneNumber: String, placeDirectCall: Boolean): Result<String>
    fun prepareSms(recipient: String, messageBody: String): Result<String>
    fun setAlarm(label: String, delayMinutes: Int): Result<String>
    fun openSettingsPage(page: String): Result<String>
    fun getLastKnownLocationSummary(): Result<String>
}

class DefaultAndroidDeviceController(private val context: Context) : AndroidDeviceController {

    override fun getTelemetry(): DeviceTelemetry {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        return DeviceTelemetry(
            batteryPercent = pct,
            isCharging = charging,
            manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase(Locale.getDefault()) },
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    override fun launchApp(appName: String): Result<String> {
        val needle = appName.trim().lowercase(Locale.getDefault())
        if (needle.isBlank()) return Result.failure(IllegalArgumentException("No app name specified."))

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(mainIntent, 0)

        val matched = activities.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase(Locale.getDefault())
            label == needle
        } ?: activities.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase(Locale.getDefault())
            label.contains(needle) || info.activityInfo.packageName.lowercase(Locale.getDefault()).contains(needle)
        }

        if (matched != null) {
            val launch = pm.getLaunchIntentForPackage(matched.activityInfo.packageName)
                ?: return Result.failure(IllegalStateException("App found but cannot be launched."))
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(launch)
                "Launched ${matched.loadLabel(pm)}."
            }
        }

        // Known web fallback for popular apps if not installed
        val fallbackUrl = when {
            needle.contains("youtube") -> "https://www.youtube.com"
            needle.contains("spotify") -> "https://open.spotify.com"
            needle.contains("maps") -> "https://maps.google.com"
            needle.contains("gmail") -> "https://mail.google.com"
            needle.contains("calendar") -> "https://calendar.google.com"
            else -> null
        }
        if (fallbackUrl != null) {
            return openWebsite(fallbackUrl).map { "${appName} isn't installed — opened web version." }
        }
        return Result.failure(IllegalStateException("Could not find an installed app matching \"$appName\"."))
    }

    override fun openWebsite(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        val url = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Opened $url"
        }
    }

    override fun dialOrCall(phoneNumber: String, placeDirectCall: Boolean): Result<String> {
        val cleaned = phoneNumber.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (cleaned.isBlank()) {
            return Result.failure(IllegalArgumentException("No valid phone number provided."))
        }
        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        val useDirect = placeDirectCall && hasCallPerm
        val action = if (useDirect) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:$cleaned")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            if (useDirect) "Calling $cleaned." else "Opened dialer for $cleaned."
        }
    }

    override fun prepareSms(recipient: String, messageBody: String): Result<String> {
        val uri = Uri.parse("smsto:${Uri.encode(recipient.trim())}")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra("sms_body", messageBody)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Opened SMS composer for ${recipient.ifBlank { "contact" }}."
        }
    }

    override fun setAlarm(label: String, delayMinutes: Int): Result<String> {
        val cal = Calendar.getInstance().apply {
            add(Calendar.MINUTE, delayMinutes.coerceAtLeast(1))
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, cal.get(Calendar.HOUR_OF_DAY))
            putExtra(AlarmClock.EXTRA_MINUTES, cal.get(Calendar.MINUTE))
            putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "JARVIS Alarm" })
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            "Alarm requested for %02d:%02d.".format(
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE)
            )
        }
    }

    override fun openSettingsPage(page: String): Result<String> {
        val key = page.lowercase(Locale.getDefault())
        val action = when {
            key.contains("wifi") || key.contains("wi-fi") -> Settings.ACTION_WIFI_SETTINGS
            key.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS
            key.contains("display") || key.contains("bright") -> Settings.ACTION_DISPLAY_SETTINGS
            key.contains("sound") || key.contains("volume") -> Settings.ACTION_SOUND_SETTINGS
            key.contains("battery") -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            key.contains("notif") -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            key.contains("location") -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            key.contains("app") -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return runCatching {
            context.startActivity(intent)
            "Opened Android ${page.ifBlank { "system" }} settings."
        }
    }

    @SuppressLint("MissingPermission")
    override fun getLastKnownLocationSummary(): Result<String> {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return Result.failure(SecurityException("Location permission has not been granted."))
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return Result.failure(IllegalStateException("Location service unavailable."))

        val loc = lm.getProviders(true).firstNotNullOfOrNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        } ?: return Result.failure(IllegalStateException("No cached location available yet."))

        return Result.success(
            String.format(Locale.US, "Approx. coordinates: %.4f, %.4f (±%.0fm)", loc.latitude, loc.longitude, loc.accuracy)
        )
    }
}
