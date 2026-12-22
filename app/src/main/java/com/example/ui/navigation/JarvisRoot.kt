package com.example.ui.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.*
import com.example.R
import com.example.WakeLaunchRequest
import com.example.data.model.AppThemeMode
import com.example.data.model.AssistantPreferences
import com.example.di.AppContainer
import com.example.feature.automation.TaskExecutionScreen
import com.example.feature.dashboard.JarvisDashboardScreen
import com.example.feature.screenintelligence.ScreenIntelligenceScreen
import com.example.feature.services.ConnectedServicesScreen
import com.example.feature.settings.PermissionsSecurityScreen
import com.example.feature.splash.SplashScreen
import com.example.ui.assistant.AssistantScreen
import com.example.ui.assistant.AssistantViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.attemptAutoSignIn
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.ChatViewModel
import com.example.ui.history.HistoryScreen
import com.example.ui.history.HistoryViewModel
import com.example.ui.onboarding.OnboardingScreen
import com.example.ui.settings.PersonalityScreen
import com.example.ui.settings.ProfileSettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.JarvisTheme
import com.example.ui.voice.VoiceModeScreen
import com.example.ui.voice.VoiceViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private enum class MainTab(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector
) {
    DASHBOARD("dashboard", R.string.nav_dashboard, Icons.Rounded.SpaceDashboard),
    VOICE("voice", R.string.nav_voice, Icons.Rounded.GraphicEq),
    CHAT("chat", R.string.nav_chat, Icons.Rounded.ChatBubbleOutline),
    ASSISTANT("assistant", R.string.nav_assistant, Icons.Rounded.CheckCircleOutline),
    SETTINGS("settings", R.string.nav_settings, Icons.Rounded.PersonOutline)
}

private const val ROUTE_PERSONALITY = "personality"
private const val ROUTE_TASK_EXECUTION = "task_execution"
private const val ROUTE_SCREEN_INTEL = "screen_intel"
private const val ROUTE_SERVICES = "services"
private const val ROUTE_SECURITY = "security"
private const val ROUTE_HISTORY = "history"

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

@Composable
fun JarvisRoot(
    container: AppContainer,
    wakeLaunchFlow: StateFlow<WakeLaunchRequest> = remember { MutableStateFlow(WakeLaunchRequest()) },
    onWakeHandled: () -> Unit = {}
) {
    val context = LocalContext.current
    val authInit = remember(context) {
        val appCtx = context.applicationContext
        var initErr: String? = null
        var authErr: String? = null
        val apps = runCatching {
            val existing = com.google.firebase.FirebaseApp.getApps(appCtx)
            if (existing.isEmpty()) {
                com.google.firebase.FirebaseApp.initializeApp(appCtx)
            }
            com.google.firebase.FirebaseApp.getApps(appCtx)
        }.onFailure { err ->
            initErr = err.localizedMessage ?: err::class.java.simpleName
        }.getOrDefault(emptyList())

        val auth = if (apps.isNotEmpty()) {
            runCatching { Firebase.auth }
                .onFailure { err -> authErr = err.localizedMessage ?: err::class.java.simpleName }
                .getOrNull()
        } else {
            null
        }
        val diagnostics = com.example.core.firebase.FirebaseDiagnostics.inspect(
            context = appCtx,
            initError = initErr,
            authError = authErr
        )
        auth to diagnostics
    }
    val firebaseAuth = authInit.first
    val firebaseDiagnostics = authInit.second

    if (firebaseAuth == null) {
        val localOnboardingFlow = remember(container) {
            container.onboardingPreferences.onboardingDone.catch { emit(false) }
        }
        val localOnboardingDone by localOnboardingFlow.collectAsStateWithLifecycle(initialValue = null)
        val localScope = rememberCoroutineScope()
        var localSplashDone by remember { mutableStateOf(false) }

        JarvisTheme(themeMode = AppThemeMode.DARK) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                when {
                    !localSplashDone -> SplashScreen(onFinished = { localSplashDone = true })
                    localOnboardingDone == null -> Box(Modifier.fillMaxSize())
                    localOnboardingDone == false -> OnboardingScreen(
                        onFinish = {
                            localScope.launch { container.onboardingPreferences.setOnboardingDone(true) }
                        }
                    )
                    else -> com.example.feature.local.LocalJarvisShell(
                        container = container,
                        wakeLaunchFlow = wakeLaunchFlow,
                        onWakeHandled = onWakeHandled,
                        diagnostics = firebaseDiagnostics
                    )
                }
            }
        }
        return
    }

    val onboardingFlow = remember(container) {
        container.onboardingPreferences.onboardingDone.catch { emit(false) }
    }
    val onboardingDone by onboardingFlow.collectAsStateWithLifecycle(initialValue = null)
    val authFlow = remember(firebaseAuth) { firebaseAuth.authStateFlow() }
    val currentUser by authFlow.collectAsStateWithLifecycle(initialValue = firebaseAuth.currentUser)
    val scope = rememberCoroutineScope()

    var splashDone by remember { mutableStateOf(false) }

    var autoSignInAttempted by remember { mutableStateOf(false) }
    LaunchedEffect(onboardingDone, currentUser) {
        if (onboardingDone == true && currentUser == null && !autoSignInAttempted) {
            autoSignInAttempted = true
            runCatching {
                CredentialManager.create(context)
            }.onSuccess { credentialManager ->
                attemptAutoSignIn(
                    context = context,
                    credentialManager = credentialManager,
                    onAuthSuccess = {},
                    onUnauthenticated = {},
                    scope = scope
                )
            }
        }
    }

    val activeUid = currentUser?.uid
    val preferencesFlow = remember(activeUid, container) {
        if (activeUid != null) {
            container.preferencesRepository.observePreferences(activeUid)
                .catch { emit(AssistantPreferences(userId = activeUid)) }
        } else {
            kotlinx.coroutines.flow.flowOf(AssistantPreferences())
        }
    }
    val activePrefs by preferencesFlow.collectAsStateWithLifecycle(
        initialValue = AssistantPreferences(userId = activeUid.orEmpty())
    )
    val themeMode = if (activeUid != null) activePrefs.resolvedThemeMode() else AppThemeMode.DARK

    JarvisTheme(themeMode = themeMode) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            val signedInUser = currentUser
            when {
                !splashDone -> SplashScreen(onFinished = { splashDone = true })
                onboardingDone == null -> Box(Modifier.fillMaxSize())
                onboardingDone == false -> OnboardingScreen(
                    onFinish = {
                        scope.launch { container.onboardingPreferences.setOnboardingDone(true) }
                    }
                )
                signedInUser == null -> AuthScreen(onAuthSuccess = {})
                else -> {
                    LaunchedEffect(signedInUser.uid) {
                        container.userProfileRepository.ensureUserProfile(
                            userId = signedInUser.uid,
                            displayName = signedInUser.displayName ?: "JARVIS User",
                            email = signedInUser.email,
                            photoUrl = signedInUser.photoUrl?.toString()
                        )
                        container.preferencesRepository.getPreferencesOrDefault(signedInUser.uid)
                    }
                    key(signedInUser.uid) {
                        AuthenticatedShell(
                            currentUserId = signedInUser.uid,
                            container = container,
                            wakeLaunchFlow = wakeLaunchFlow,
                            onWakeHandled = onWakeHandled
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthenticatedShell(
    currentUserId: String,
    container: AppContainer,
    wakeLaunchFlow: StateFlow<WakeLaunchRequest>,
    onWakeHandled: () -> Unit
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val wakeRequest by wakeLaunchFlow.collectAsStateWithLifecycle()

    val factory = remember(currentUserId) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
                modelClass.isAssignableFrom(ChatViewModel::class.java) -> ChatViewModel(
                    userId = currentUserId,
                    userProfileRepository = container.userProfileRepository,
                    preferencesRepository = container.preferencesRepository,
                    chatRepository = container.chatRepository,
                    assistantRepository = container.assistantRepository,
                    llmProvider = container.llmProvider,
                    automationEngine = container.automationEngine,
                    localRepository = container.localRepository,
                    onboardingPreferences = container.onboardingPreferences,
                    deviceController = container.deviceController,
                    speechOutput = container.speechOutput
                ) as T

                modelClass.isAssignableFrom(VoiceViewModel::class.java) -> VoiceViewModel(
                    userId = currentUserId,
                    userProfileRepository = container.userProfileRepository,
                    preferencesRepository = container.preferencesRepository,
                    chatRepository = container.chatRepository,
                    assistantRepository = container.assistantRepository,
                    llmProvider = container.llmProvider,
                    automationEngine = container.automationEngine,
                    localRepository = container.localRepository,
                    onboardingPreferences = container.onboardingPreferences,
                    deviceController = container.deviceController,
                    speechInput = container.speechInput,
                    speechOutput = container.speechOutput
                ) as T

                modelClass.isAssignableFrom(AssistantViewModel::class.java) -> AssistantViewModel(
                    userId = currentUserId,
                    assistantRepository = container.assistantRepository
                ) as T

                modelClass.isAssignableFrom(HistoryViewModel::class.java) -> HistoryViewModel(
                    userId = currentUserId,
                    chatRepository = container.chatRepository
                ) as T

                modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(
                    userId = currentUserId,
                    userProfileRepository = container.userProfileRepository,
                    preferencesRepository = container.preferencesRepository,
                    chatRepository = container.chatRepository,
                    onboardingPreferences = container.onboardingPreferences,
                    speechOutput = container.speechOutput
                ) as T

                else -> error("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }

    val chatVm: ChatViewModel = viewModel(key = "chat_$currentUserId", factory = factory)
    val voiceVm: VoiceViewModel = viewModel(key = "voice_$currentUserId", factory = factory)
    val assistantVm: AssistantViewModel = viewModel(key = "assistant_$currentUserId", factory = factory)
    val historyVm: HistoryViewModel = viewModel(key = "history_$currentUserId", factory = factory)
    val settingsVm: SettingsViewModel = viewModel(key = "settings_$currentUserId", factory = factory)

    fun navigateTopTab(route: String) {
        navController.navigate(route) {
            popUpTo(MainTab.DASHBOARD.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(wakeRequest.token) {
        if (wakeRequest.openVoiceHud && wakeRequest.token > 0L) {
            navigateTopTab(MainTab.VOICE.route)
            if (wakeRequest.command.isNotBlank()) {
                voiceVm.submitTypedOrWakeCommand(wakeRequest.command)
            } else if (wakeRequest.autoListen) {
                voiceVm.triggerAutoListen()
            }
            onWakeHandled()
        }
    }

    val showNavigationChrome = currentRoute in MainTab.entries.map { it.route }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (showNavigationChrome && !useRail) {
                    NavigationBar {
                        MainTab.entries.forEach { tab ->
                            val label = stringResource(tab.labelRes)
                            NavigationBarItem(
                                selected = currentRoute == tab.route,
                                onClick = { navigateTopTab(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = label) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_tab_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showNavigationChrome && useRail) {
                    NavigationRail {
                        MainTab.entries.forEach { tab ->
                            val label = stringResource(tab.labelRes)
                            NavigationRailItem(
                                selected = currentRoute == tab.route,
                                onClick = { navigateTopTab(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = label) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_rail_${tab.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = MainTab.DASHBOARD.route,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(MainTab.DASHBOARD.route) {
                        JarvisDashboardScreen(
                            deviceController = container.deviceController,
                            automationEngine = container.automationEngine,
                            onboardingPreferences = container.onboardingPreferences,
                            permissionMonitor = container.permissionMonitor,
                            googleWorkspaceOAuth = container.googleWorkspaceOAuth,
                            onOpenVoice = { navigateTopTab(MainTab.VOICE.route) },
                            onOpenChat = { navigateTopTab(MainTab.CHAT.route) },
                            onOpenTasks = { navController.navigate(ROUTE_TASK_EXECUTION) },
                            onOpenScreenIntel = { navController.navigate(ROUTE_SCREEN_INTEL) },
                            onOpenServices = { navController.navigate(ROUTE_SERVICES) },
                            onOpenSecurity = { navController.navigate(ROUTE_SECURITY) }
                        )
                    }
                    composable(MainTab.VOICE.route) {
                        VoiceModeScreen(
                            viewModel = voiceVm,
                            onOpenTaskExecution = { navController.navigate(ROUTE_TASK_EXECUTION) }
                        )
                    }
                    composable(MainTab.CHAT.route) {
                        ChatScreen(
                            viewModel = chatVm,
                            onOpenVoiceMode = { navigateTopTab(MainTab.VOICE.route) },
                            onOpenPersonality = { navController.navigate(ROUTE_PERSONALITY) },
                            onOpenTaskExecution = { navController.navigate(ROUTE_TASK_EXECUTION) },
                            onOpenHistory = { navController.navigate(ROUTE_HISTORY) }
                        )
                    }
                    composable(MainTab.ASSISTANT.route) {
                        AssistantScreen(
                            viewModel = assistantVm,
                            onAskJarvis = { prompt ->
                                chatVm.startNewConversation()
                                chatVm.sendMessage(prompt)
                                navigateTopTab(MainTab.CHAT.route)
                            }
                        )
                    }
                    composable(MainTab.SETTINGS.route) {
                        ProfileSettingsScreen(
                            viewModel = settingsVm,
                            onboardingPreferences = container.onboardingPreferences,
                            localRepository = container.localRepository,
                            onOpenPersonality = { navController.navigate(ROUTE_PERSONALITY) },
                            onOpenServices = { navController.navigate(ROUTE_SERVICES) },
                            onOpenSecurity = { navController.navigate(ROUTE_SECURITY) },
                            onOpenHistory = { navController.navigate(ROUTE_HISTORY) },
                            onSignedOut = {}
                        )
                    }
                    composable(ROUTE_PERSONALITY) {
                        PersonalityScreen(
                            viewModel = settingsVm,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(ROUTE_TASK_EXECUTION) {
                        TaskExecutionScreen(
                            automationEngine = container.automationEngine,
                            localRepository = container.localRepository,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(ROUTE_SCREEN_INTEL) {
                        ScreenIntelligenceScreen(
                            llmProvider = container.llmProvider,
                            onSuggestedAction = { actionPrompt ->
                                chatVm.startNewConversation()
                                chatVm.sendMessage(actionPrompt)
                                navigateTopTab(MainTab.CHAT.route)
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(ROUTE_SERVICES) {
                        ConnectedServicesScreen(
                            container = container,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(ROUTE_SECURITY) {
                        PermissionsSecurityScreen(
                            permissionMonitor = container.permissionMonitor,
                            onboardingPreferences = container.onboardingPreferences,
                            localRepository = container.localRepository,
                            automationEngine = container.automationEngine,
                            onBack = { navController.popBackStack() }
                        )
                    }
                    composable(ROUTE_HISTORY) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            TopAppBar(
                                title = { Text(stringResource(R.string.history_title)) },
                                navigationIcon = {
                                    IconButton(
                                        onClick = { navController.popBackStack() },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("history_back_button")
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = "Back"
                                        )
                                    }
                                }
                            )
                            HistoryScreen(
                                viewModel = historyVm,
                                onOpenConversation = { convId ->
                                    chatVm.selectConversation(convId)
                                    navigateTopTab(MainTab.CHAT.route)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

