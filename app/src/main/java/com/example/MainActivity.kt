package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.core.firebase.configureAppCheck
import com.example.ui.navigation.JarvisRoot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WakeLaunchRequest(
    val openVoiceHud: Boolean = false,
    val autoListen: Boolean = false,
    val command: String = "",
    val token: Long = 0L
)

class MainActivity : ComponentActivity() {
    private val _wakeLaunch = MutableStateFlow(WakeLaunchRequest())
    private val wakeLaunch: StateFlow<WakeLaunchRequest> = _wakeLaunch.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Mandatory: Configure Firebase App Check with launch intent BEFORE setContent or ViewModels
        configureAppCheck(this, intent)
        handleWakeIntent(intent)

        enableEdgeToEdge()
        val container = (application as JarvisApplication).container
        setContent {
            JarvisRoot(
                container = container,
                wakeLaunchFlow = wakeLaunch,
                onWakeHandled = { _wakeLaunch.value = WakeLaunchRequest() }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    private fun handleWakeIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val isAssistLaunch = action == Intent.ACTION_ASSIST ||
            action == Intent.ACTION_VOICE_COMMAND ||
            action == Intent.ACTION_SEARCH_LONG_PRESS
        val isExplicitWake = intent.getBooleanExtra(EXTRA_OPEN_VOICE_HUD, false)
        if (isAssistLaunch || isExplicitWake) {
            val cmd = intent.getStringExtra(EXTRA_WAKE_COMMAND).orEmpty()
            val autoListen = intent.getBooleanExtra(EXTRA_AUTO_LISTEN, isAssistLaunch)
            _wakeLaunch.value = WakeLaunchRequest(
                openVoiceHud = true,
                autoListen = autoListen,
                command = cmd,
                token = System.currentTimeMillis()
            )
            intent.removeExtra(EXTRA_OPEN_VOICE_HUD)
            intent.removeExtra(EXTRA_AUTO_LISTEN)
            intent.removeExtra(EXTRA_WAKE_COMMAND)
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            (application as JarvisApplication).container.speechOutput.shutdown()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_VOICE_HUD = "extra_open_voice_hud"
        const val EXTRA_AUTO_LISTEN = "extra_auto_listen"
        const val EXTRA_WAKE_COMMAND = "extra_wake_command"
    }
}
