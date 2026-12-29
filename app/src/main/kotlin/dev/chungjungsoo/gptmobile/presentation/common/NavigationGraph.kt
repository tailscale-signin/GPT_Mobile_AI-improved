package dev.chungjungsoo.gptmobile.presentation.common

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import androidx.navigation.navigation
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.model.collectReusableProfileLabels
import dev.chungjungsoo.gptmobile.presentation.ui.home.HomeScreen
import dev.chungjungsoo.gptmobile.presentation.ui.home.HomeTab
import dev.chungjungsoo.gptmobile.presentation.ui.home.HomeViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.home.MultiChatWorkspaceScreen
import dev.chungjungsoo.gptmobile.presentation.ui.home.NewChatProfileScreen
import dev.chungjungsoo.gptmobile.presentation.ui.home.NewChatTypeScreen
import dev.chungjungsoo.gptmobile.presentation.ui.home.NewChatViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.mcp.McpMarketplaceScreen
import dev.chungjungsoo.gptmobile.presentation.ui.migrate.MigrateScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.AboutScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.AddPlatformScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.AdvancedSettingsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.AiPlatformsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.DebugDiagnosticsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.FactVaultScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.FactVaultViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.LicenseScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.LocalModelsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.McpToolsSelectionScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.OpenRouterSettingsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PlatformSettingScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PlatformSettingViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ProviderConnectionSettingsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingViewModelV2
import dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingsTypographyScope
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionEditorScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistPanel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.toolSettingsRoute
import dev.chungjungsoo.gptmobile.presentation.ui.setup.SetupCompleteScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setup.SetupPlatformListScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setup.SetupPlatformTypeScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setup.SetupPlatformWizardScreen
import dev.chungjungsoo.gptmobile.presentation.ui.setup.SetupViewModelV2
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.StartScreen
import dev.chungjungsoo.gptmobile.presentation.ui.startscreen.WelcomeDestination
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceNavigation
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SetupNavGraph(
    navController: NavHostController,
    toolConnections: Lazy<ToolConnectionsViewModel>,
    onLaunchOAuth: (String) -> Unit = {},
    onReportIssue: () -> Unit,
    onReportVoiceDownload: () -> Unit = onReportIssue,
    startDestination: String = Route.CHAT_LIST,
    launcherPending: () -> Boolean = { false }
) {
    val currentEntry by navController.currentBackStackEntryAsState()
    SettingsGlassBackdropHost(isSettingsDestination(currentEntry?.destination?.route)) {
        dev.chungjungsoo.gptmobile.presentation.navigation.AppNavigationShell(navController, currentEntry?.destination?.route) {
            val benchmark = dev.chungjungsoo.gptmobile.BuildConfig.BUILD_TYPE.let { it == "benchmark" || it == "benchmarkOptimized" }
            val root = Modifier.fillMaxSize()
            Column(if (benchmark) root.semantics { testTagsAsResourceId = true } else root) {
                Box(Modifier.weight(1f)) {
                    SettingsTypographyScope(enabled = isSettingsDestination(currentEntry?.destination?.route)) {
                        val memoryNavigation = androidx.compose.runtime.remember(navController) { MemoryNavigation(navController) }
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalMemoryNavigation provides memoryNavigation,
                            dev.chungjungsoo.gptmobile.presentation.ui.setting.LocalBatchController provides navController
                        ) {
                            AppNavHost(navController, toolConnections, onLaunchOAuth, onReportIssue, onReportVoiceDownload, startDestination, launcherPending)
                        }
                    }
                }
                BenchmarkExecutionBanner(
                    Modifier.navigationBarsPadding(),
                    onOpen = {
                        if (currentEntry?.destination?.route != Route.PROFILE_BENCHMARKS) navController.navigate(Route.PROFILE_BENCHMARKS.replace("{profileUid}", ""))
                    }
                )
            }
        }
    }
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    toolConnections: Lazy<ToolConnectionsViewModel>,
    onLaunchOAuth: (String) -> Unit,
    onReportIssue: () -> Unit,
    onReportVoiceDownload: () -> Unit,
    startDestination: String,
    launcherPending: () -> Boolean
) {
    var newChatOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    val conversationRouter: dev.chungjungsoo.gptmobile.presentation.ui.chat.ConversationRoutingViewModel = hiltViewModel()
    NavHost(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            if (targetState.arguments?.getBoolean("startup") == true ||
                initialState.destination.route == Route.NEW_CHAT_PROFILES
            ) {
                fadeIn(tween(220))
            } else {
                forwardSlideFadeEnter()
            }
        },
        exitTransition = {
            when {
                targetState.arguments?.getBoolean("startup") == true ||
                    initialState.destination.route == Route.NEW_CHAT_TYPE ||
                    initialState.destination.route == Route.NEW_CHAT_PROFILES -> fadeOut(tween(220))
                targetState.destination.route == Route.NEW_CHAT_TYPE -> fadeOut(tween(1000), targetAlpha = 1f)
                else -> forwardSlideFadeExit()
            }
        },
        popEnterTransition = { backSlideFadeEnter() },
        popExitTransition = { backSlideFadeExit() },
        predictivePopEnterTransition = { _ -> backSlideFadeEnter() },
        predictivePopExitTransition = { _ -> backSlideFadeExit() }
    ) {
        homeScreenNavigation(navController, launcherPending) { newChatOrigin = it }
        newChatNavigation(navController) { newChatOrigin }
        voiceNavigation(navController, onReportDownload = onReportVoiceDownload, disableVoice = {
            toolConnections.value.setPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.VOICE_CHAT, false)
        }) { newChatOrigin }
        migrationScreenNavigation(navController)
        startScreenNavigation(navController)
        setupNavigation(navController)
        settingNavigation(navController, toolConnections, onLaunchOAuth, onReportIssue)
        chatScreenNavigation(navController, toolConnections, conversationRouter)
        githubChatNavigation(navController, toolConnections, onLaunchOAuth)
    }
}

private fun isSettingsDestination(route: String?): Boolean {
    if (route == null) return false
    val baseRoute = route.substringBefore('?')
    return baseRoute == Route.APPEARANCE ||
        baseRoute == Route.SETTINGS ||
        baseRoute == Route.ACTIVITY ||
        baseRoute == Route.BACKUP_RESTORE ||
        route == Route.AI_PLATFORMS ||
        route == Route.ADD_PLATFORM ||
        route == Route.BATCH_MODE ||
        (route == Route.OPENROUTER_SETTINGS || route == Route.OPENROUTER_CONNECTION) ||
        baseRoute == Route.FACT_VAULT ||
        baseRoute == Route.ADVANCED_SETTINGS ||
        route == Route.USAGE_STATISTICS ||
        baseRoute == Route.DEBUG_DIAGNOSTICS ||
        route == Route.ABOUT_PAGE ||
        route == Route.LICENSE ||
        route.startsWith(Route.LOCAL_MODELS) ||
        route.startsWith("profile_benchmarks") ||
        route.startsWith("tool_connections") ||
        route.startsWith("platform_settings/") ||
        route.startsWith("provider_settings/") ||
        route == Route.GITHUB_SIGN_IN ||
        baseRoute == "workspaces"
}

fun NavGraphBuilder.migrationScreenNavigation(navController: NavHostController) {
    composable(Route.MIGRATE_V2) {
        MigrateScreen {
            navController.navigate(Route.CHAT_LIST) {
                popUpTo(Route.MIGRATE_V2) { inclusive = true }
            }
            navController.navigate(Route.STARTUP_CHAT) { launchSingleTop = true }
        }
    }
}

fun NavGraphBuilder.startScreenNavigation(navController: NavHostController) {
    composable(Route.GET_STARTED) {
        StartScreen(
            onFinished = { destination -> navController.finishWelcomeRestore(destination, Route.GET_STARTED) },
            onOpenProfiles = { navController.navigate(Route.AI_PLATFORMS) },
            onOpenLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
            onOpenTools = { navController.navigate(Route.TOOL_CONNECTIONS) }
        )
    }
    composable(Route.INTRODUCTION_REPLAY) {
        StartScreen(
            replay = true,
            onClose = { navController.navigateUp() },
            onFinished = { destination -> navController.finishWelcomeRestore(destination, Route.INTRODUCTION_REPLAY) },
            onOpenProfiles = { navController.navigate(Route.AI_PLATFORMS) },
            onOpenLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
            onOpenTools = { navController.navigate(Route.TOOL_CONNECTIONS) }
        )
    }
}

private fun NavHostController.finishWelcomeRestore(destination: WelcomeDestination, source: String) {
    val route = when (destination) {
        WelcomeDestination.HOME -> Route.CHAT_LIST
        WelcomeDestination.MIGRATION -> Route.MIGRATE_V2
        WelcomeDestination.SETUP, WelcomeDestination.INTRODUCTION -> Route.SETUP_ROUTE
    }
    navigate(route) {
        popUpTo(source) { inclusive = true }
        launchSingleTop = true
    }
    if (destination == WelcomeDestination.HOME) navigate(Route.STARTUP_CHAT) { launchSingleTop = true }
}

fun NavGraphBuilder.setupNavigation(
    navController: NavHostController
) {
    navigation(startDestination = Route.SETUP_PLATFORM_LIST, route = Route.SETUP_ROUTE) {
        composable(route = Route.SETUP_PLATFORM_LIST) {
            val parentEntry = remember(it) {
                navController.getBackStackEntry(Route.SETUP_ROUTE)
            }
            val setupViewModel: SetupViewModelV2 = hiltViewModel(parentEntry)
            SetupPlatformListScreen(
                setupViewModel = setupViewModel,
                onAddPlatform = { navController.navigate(Route.SETUP_PLATFORM_TYPE) },
                onComplete = { navController.navigate(Route.SETUP_COMPLETE) },
                onBackAction = { navController.navigateUp() }
            )
        }
        composable(route = Route.SETUP_PLATFORM_TYPE) {
            val parentEntry = remember(it) {
                navController.getBackStackEntry(Route.SETUP_ROUTE)
            }
            val setupViewModel: SetupViewModelV2 = hiltViewModel(parentEntry)
            SetupPlatformTypeScreen(
                setupViewModel = setupViewModel,
                onPlatformTypeSelected = { navController.navigate(Route.SETUP_PLATFORM_WIZARD) },
                onBackAction = { navController.navigateUp() }
            )
        }
        composable(route = Route.SETUP_LOCAL_MODELS) {
            LocalModelsScreen(
                startInMarketplace = true,
                onOpenProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", uid)) },
                onUseProfile = { uid -> navController.navigate("chat_room/0?enabled=$uid&mode=STANDARD") },
                onNavigationClick = { navController.navigateUp() }
            )
        }
        composable(route = Route.SETUP_PLATFORM_WIZARD) {
            val parentEntry = remember(it) {
                navController.getBackStackEntry(Route.SETUP_ROUTE)
            }
            val setupViewModel: SetupViewModelV2 = hiltViewModel(parentEntry)
            SetupPlatformWizardScreen(
                setupViewModel = setupViewModel,
                onComplete = {
                    navController.popBackStack(Route.SETUP_PLATFORM_LIST, inclusive = false)
                },
                onBackAction = { navController.navigateUp() },
                onNavigateToLocalModels = { navController.navigate(Route.SETUP_LOCAL_MODELS) }
            )
        }
        composable(route = Route.SETUP_COMPLETE) {
            val parentEntry = remember(it) {
                navController.getBackStackEntry(Route.SETUP_ROUTE)
            }
            val setupViewModel: SetupViewModelV2 = hiltViewModel(parentEntry)
            val platforms by setupViewModel.platforms.collectAsStateWithLifecycle()
            SetupCompleteScreen(
                isPendingLocalPlatform = platforms.any { platform ->
                    !platform.enabled && platform.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM
                },
                onNavigate = { route ->
                    navController.navigate(route) {
                        popUpTo(Route.SETUP_ROUTE) { inclusive = true }
                    }
                    if (route == Route.CHAT_LIST) navController.navigate(Route.STARTUP_CHAT) { launchSingleTop = true }
                },
                onBackAction = { navController.navigateUp() }
            )
        }
    }
}

fun NavGraphBuilder.homeScreenNavigation(
    navController: NavHostController,
    launcherPending: () -> Boolean = { false },
    onNewChatOrigin: (androidx.compose.ui.geometry.Offset) -> Unit = {}
) {
    composable(Route.CHAT_LIST) { entry ->
        // Keep the Home back-stack entry for Back, deep links and the navigation rail.
        // Its history, search and archive observers should start when Home is visited.
        if (remember(entry) { launcherPending() }) {
            val current by navController.currentBackStackEntryAsState()
            if (launcherPending() || current != entry || navController.currentBackStackEntry != entry) return@composable
        }
        val home: HomeViewModel = hiltViewModel()
        val requestedTab by entry.savedStateHandle.getStateFlow("requested_home_tab", "").collectAsStateWithLifecycle()
        LaunchedEffect(requestedTab) {
            HomeTab.entries.firstOrNull { it.name == requestedTab }?.let(home::selectTab)
            if (requestedTab.isNotBlank()) entry.savedStateHandle["requested_home_tab"] = ""
        }
        HomeScreen(
            modifier = Modifier.captureHomeGlassBackdrop(),
            homeViewModel = home,
            settingOnClick = { navController.navigate(Route.SETTING_ROUTE) },
            onExistingChatClick = { chatRoom, targetMessageId ->
                val targetSuffix = if (targetMessageId != null) "&targetMessageId=$targetMessageId" else ""
                navController.navigate(
                    "chat_room/${chatRoom.id}?enabled=${chatRoom.enabledPlatform.joinToString(",")}" +
                        "&mode=${chatRoom.conversationMode}$targetSuffix"
                )
            },
            onSearchMatchClick = { match ->
                navController.navigate(
                    "chat_room/${match.room.id}?enabled=${match.room.enabledPlatform.joinToString(",")}&mode=${match.room.conversationMode}" +
                        "&targetMessageId=${match.messageId ?: -1}&searchRevision=${android.net.Uri.encode(match.revisionKey.orEmpty())}" +
                        "&searchDocument=${android.net.Uri.encode(match.documentId.orEmpty())}&searchBlock=${match.block ?: 0}" +
                        "&searchSource=${android.net.Uri.encode(match.sourceUid.orEmpty())}"
                )
            },
            navigateToNewChat = { origin ->
                onNewChatOrigin(origin)
                navController.navigate(Route.STARTUP_CHAT)
            },
            navigateToVoice = { origin ->
                onNewChatOrigin(origin)
                navController.navigate(Route.VOICE_ENTRY)
            },
            navigateToWorkspace = { id -> navController.navigate("multi_chat_workspace/$id") },
            navigateToGateway = { navController.navigate(Route.GATEWAY_CONVERSATIONS) { launchSingleTop = true } }
        )
    }
    composable(Route.GATEWAY_CONVERSATIONS) {
        val returnHome: (HomeTab) -> Unit = { tab ->
            val home = runCatching { navController.getBackStackEntry(Route.CHAT_LIST) }.getOrNull()
            home?.savedStateHandle?.set("requested_home_tab", tab.name)
            if (!navController.popBackStack(Route.CHAT_LIST, inclusive = false)) {
                navController.navigate(Route.CHAT_LIST) { launchSingleTop = true }
                navController.currentBackStackEntry?.savedStateHandle?.set("requested_home_tab", tab.name)
            }
        }
        dev.chungjungsoo.gptmobile.presentation.ui.home.GatewayConversationsScreen(
            onBack = { returnHome(HomeTab.CHATS) },
            onFavorites = { returnHome(HomeTab.FAVORITES) },
            onSettings = { navController.navigate(Route.SETTING_ROUTE) },
            onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
            onStartChat = { chat ->
                navController.navigate("chat_room/${chat.id}?enabled=${android.net.Uri.encode(chat.enabledPlatform.joinToString(","))}&mode=${ConversationMode.GATEWAY}") {
                    launchSingleTop = true
                }
            },
            onOpenLocalChat = { chat ->
                navController.navigate("chat_room/${chat.id}?enabled=${android.net.Uri.encode(chat.enabledPlatform.joinToString(","))}&mode=${android.net.Uri.encode(chat.conversationMode)}") {
                    launchSingleTop = true
                }
            },
            onOpenChat = { saved ->
                navController.navigate("chat_room/${saved.chatId}?enabled=${android.net.Uri.encode(saved.profileUid)}&mode=${android.net.Uri.encode(saved.conversationMode ?: ConversationMode.STANDARD)}") {
                    launchSingleTop = true
                }
            }
        )
    }
}

fun NavGraphBuilder.newChatNavigation(navController: NavHostController, revealOrigin: () -> androidx.compose.ui.geometry.Offset = { androidx.compose.ui.geometry.Offset.Unspecified }) {
    navigation(startDestination = Route.NEW_CHAT_TYPE, route = Route.NEW_CHAT_FLOW) {
        composable(
            Route.NEW_CHAT_TYPE,
            enterTransition = { fadeIn(tween(1000), initialAlpha = 1f) },
            popEnterTransition = { backSlideFadeEnter() },
            popExitTransition = { backSlideFadeExit() }
        ) { entry ->
            val parentEntry = remember(entry) { navController.getBackStackEntry(Route.NEW_CHAT_FLOW) }
            val model: NewChatViewModel = hiltViewModel(parentEntry)
            val features by model.features.collectAsStateWithLifecycle()
            val privacySelected by model.privacySelected.collectAsStateWithLifecycle()
            NewChatTypeScreen(
                privacySelected = privacySelected,
                onPrivacyChanged = model::setPrivacyMode,
                features = features,
                revealOrigin = revealOrigin(),
                onBack = { navController.navigateUp() },
                onOpenBatch = { navController.navigate(Route.BATCH_MODE) },
                onChoose = { selected ->
                    if (model.chooseType(selected)) navController.navigate(Route.NEW_CHAT_PROFILES)
                }
            )
        }
        composable(Route.NEW_CHAT_PROFILES) { entry ->
            val parentEntry = remember(entry) { navController.getBackStackEntry(Route.NEW_CHAT_FLOW) }
            val model: NewChatViewModel = hiltViewModel(parentEntry)
            NewChatProfileScreen(
                viewModel = model,
                onBack = { navController.navigateUp() },
                onCreated = { route ->
                    navController.navigate(route) {
                        popUpTo(Route.NEW_CHAT_FLOW) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onManageTools = { navController.navigate(Route.TOOL_CONNECTIONS) }
            )
        }
    }
    composable(
        route = Route.MULTI_CHAT_WORKSPACE,
        arguments = listOf(navArgument("rootChatId") { type = NavType.IntType })
    ) {
        MultiChatWorkspaceScreen(
            onBack = { navController.navigateUp() },
            onOpenConversation = { id, regenerate ->
                navController.navigate("chat_room/$id?regenerate=$regenerate") {
                    popUpTo(Route.MULTI_CHAT_WORKSPACE) { inclusive = true }
                }
            },
            onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) },
            onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") }
        )
    }
}

internal fun NavGraphBuilder.chatScreenNavigation(navController: NavHostController, toolConnections: Lazy<ToolConnectionsViewModel>, router: dev.chungjungsoo.gptmobile.presentation.ui.chat.ConversationRoutingViewModel) {
    composable(
        Route.CHAT_ROOM,
        arguments = listOf(
            navArgument("chatRoomId") { type = NavType.IntType },
            navArgument("enabledPlatforms") { defaultValue = "" },
            navArgument("conversationMode") { defaultValue = ConversationMode.STANDARD },
            navArgument("incomingShare") { defaultValue = "" },
            navArgument("approvalTaskId") { defaultValue = "" },
            navArgument("startup") {
                type = NavType.BoolType
                defaultValue = false
            },
            navArgument("startupPrivate") {
                type = NavType.BoolType
                defaultValue = false
            },
            navArgument("regenerate") {
                type = NavType.BoolType
                defaultValue = false
            },
            navArgument("searchRevision") { defaultValue = "" },
            navArgument("searchDocument") { defaultValue = "" },
            navArgument("searchSource") { defaultValue = "" },
            navArgument("searchBlock") {
                type = NavType.IntType
                defaultValue = 0
            },
            navArgument("researchReportId") { defaultValue = "" },
            navArgument("startupChatMode") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("targetMessageId") {
                type = NavType.IntType
                defaultValue = -1
            }
        )
    ) {
        val owner = dev.chungjungsoo.gptmobile.presentation.ui.chat.chatViewModelOwner(it) ?: return@composable
        val routing by router.state.collectAsStateWithLifecycle()
        val chatId = it.arguments?.getInt("chatRoomId") ?: 0
        val githubDestination = routing?.githubDestination(chatId)
        val githubContext = githubDestination?.first
        val connection = githubDestination?.second
        // A new composer has no persisted workspace. Its tools can arrive while it
        // renders. Saved destinations still wait before creating their only writer.
        if (routing == null && dev.chungjungsoo.gptmobile.presentation.ui.chat.requiresSavedChatRoute(chatId, it.arguments?.getBoolean("startup") == true)) {
            androidx.activity.compose.BackHandler { navController.navigateUp() }
            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator()
            }
        } else if (githubContext != null && connection != null) {
            dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceScreen(
                connection = connection,
                onDismiss = { navController.navigateUp() },
                initialChatId = chatId,
                initialTargetMessageId = it.arguments?.getInt("targetMessageId", -1) ?: -1,
                initialProfileUid = githubContext.mainProfileUid,
                initialContext = githubContext,
                onOpenConversation = { id -> navController.navigate("chat_room/$id") },
                onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) },
                onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onProfileSettings = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) }
            )
        } else if (githubContext != null) {
            androidx.activity.compose.BackHandler { navController.navigateUp() }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(R.string.github_conversation_unavailable_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Text(stringResource(R.string.github_conversation_unavailable_message), textAlign = TextAlign.Center)
                        Button(onClick = { navController.navigate(Route.TOOL_CONNECTIONS) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.tool_connections))
                        }
                        TextButton(onClick = { navController.navigateUp() }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.back))
                        }
                    }
                }
            }
        } else {
            val conversation: dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel = hiltViewModel(owner)
            val activeChat by conversation.chatRoom.collectAsStateWithLifecycle()
            dev.chungjungsoo.gptmobile.presentation.ui.setting.BatchDraftReceiver(it, conversation, activeChat.id)
            val startupReport by it.savedStateHandle.getStateFlow("researchDraftId", "").collectAsStateWithLifecycle()
            if (startupReport.isNotBlank() && it.arguments?.getBoolean("startup") == true) {
                val handle = it.savedStateHandle
                val startup by conversation.startupSelection.collectAsStateWithLifecycle()
                val loaded by conversation.isLoaded.collectAsStateWithLifecycle()
                val context = androidx.compose.ui.platform.LocalContext.current
                LaunchedEffect(startupReport, loaded, startup.ready, startup.updating, startup.mode) {
                    if (!loaded || !startup.ready || startup.updating) return@LaunchedEffect
                    val report = try {
                        if (startup.mode == dev.chungjungsoo.gptmobile.data.model.NewChatType.RESEARCH &&
                            !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
                        ) {
                            dev.chungjungsoo.gptmobile.data.research.ResearchReportLibrary(context.applicationContext).open(startupReport)
                        } else {
                            null
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    handle["researchDraftId"] = ""
                    if (report != null && report.id == startupReport && !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()) {
                        conversation.continueSavedResearch(report)
                    } else {
                        android.widget.Toast.makeText(context, "This saved revision is unavailable for research.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
            val reportId = it.arguments?.getString("researchReportId").orEmpty()
            if (reportId.isNotEmpty() && activeChat.id == chatId) {
                dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchNotificationReport(
                    reportId = reportId,
                    messageId = it.arguments?.getInt("targetMessageId") ?: -1,
                    room = activeChat,
                    conversation = conversation
                )
            }
            val availableConnections = routing?.let { current ->
                current.connections.filter { connection ->
                    connection.type == ToolConnectionType.GITHUB &&
                        current.features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.GITHUB) &&
                        current.features.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.connection(connection.connectionUid))
                }.map { connection -> connection.connectionUid }.toSet()
            }.orEmpty()
            dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubConversationApprovalHost(
                chatId = activeChat.id.takeIf { id -> id > 0 } ?: chatId,
                availableConnectionUids = availableConnections,
                requestedTaskId = it.arguments?.getString("approvalTaskId")?.takeIf(String::isNotBlank),
                onApprovalPendingChanged = conversation::bindGitHubApprovalPending,
                onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) }
            ) { approvalContent ->
                dev.chungjungsoo.gptmobile.presentation.ui.chat.AdaptiveConversationLayout(activeChat.id.takeIf { id -> id > 0 } ?: chatId, { id -> conversation.leaveConversation { navController.navigate("chat_room/$id") { popUpTo(Route.CHAT_ROOM) { inclusive = true } } } }) {
                    dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceOrTextChatScreen(
                        onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                        onNewChat = {
                            conversation.leaveConversation {
                                navController.navigate(Route.STARTUP_CHAT) { popUpTo(Route.CHAT_ROOM) { inclusive = true } }
                            }
                        },
                        onNewPrivateChat = {
                            // Keep this composer on the back stack. Never copy it into the private draft.
                            conversation.checkpointComposer()
                            navController.navigate(Route.STARTUP_PRIVATE_CHAT)
                        },
                        onOpenBatch = {
                            conversation.checkpointComposer()
                            navController.navigate(Route.BATCH_MODE) { launchSingleTop = true }
                        },
                        onNewResearch = {
                            conversation.leaveConversation {
                                navController.navigate(Route.STARTUP_CHAT + "&startupChatMode=RESEARCH") {
                                    popUpTo(Route.CHAT_ROOM) { inclusive = true }
                                }
                            }
                        },
                        onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) },
                        onProfileSettings = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) },
                        chatViewModel = conversation,
                        onBackAction = { navController.navigateUp() },
                        onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
                        onOpenConversation = { id, regenerate ->
                            navController.navigate("chat_room/$id?regenerate=$regenerate") {
                                // Opening this startup chat's saved workspace retires its old
                                // controller; Back must not revive an owner that already left.
                                if (conversation.startupDestination && id == activeChat.id) popUpTo(Route.CHAT_ROOM) { inclusive = true }
                            }
                        },
                        bottomInteractionContent = {
                            approvalContent()
                            dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatGitHubSignIn(
                                conversation = conversation,
                                connections = routing?.connections.orEmpty(),
                                accounts = toolConnections,
                                onSignIn = { navController.navigate(Route.GITHUB_SIGN_IN) }
                            )
                        }
                    )
                }
            }
        }
    }
}

// A destination can still be composed during a pop after its graph owner has
// been removed. Accessing its ViewModelStore then throws on the main thread.
@androidx.compose.runtime.Composable
private fun settingsGraphViewModel(navController: NavHostController, entry: androidx.navigation.NavBackStackEntry): SettingViewModelV2? {
    val owner = remember(navController, entry) {
        runCatching { navController.getBackStackEntry(Route.SETTING_ROUTE) }.getOrNull()
    } ?: return null
    val lifecycleState by owner.lifecycle.currentStateFlow.collectAsState()
    if (lifecycleState == androidx.lifecycle.Lifecycle.State.DESTROYED) return null
    return hiltViewModel(owner)
}

fun NavGraphBuilder.settingNavigation(
    navController: NavHostController,
    toolConnections: Lazy<ToolConnectionsViewModel>,
    onLaunchOAuth: (String) -> Unit,
    onReportIssue: () -> Unit
) {
    val toolConnectionsViewModel by toolConnections
    navigation(startDestination = Route.SETTINGS, route = Route.SETTING_ROUTE) {
        composable(Route.ACTIVITY) {
            dev.chungjungsoo.gptmobile.presentation.ui.setting.ActivityScreen(
                onBack = { navController.navigateUp() },
                onRuns = { navController.navigate("runs") },
                onUsage = { navController.navigate(Route.USAGE_STATISTICS) },
                onBenchmarks = { navController.navigate("profile_benchmarks") },
                onDiagnostics = { navController.navigate(Route.DEBUG_DIAGNOSTICS) }
            )
        }
        composable(Route.SETTINGS) { entry ->
            val settingViewModel = settingsGraphViewModel(navController, entry) ?: return@composable
            val toolState by toolConnectionsViewModel.uiState.collectAsStateWithLifecycle()
            val githubConnection = dev.chungjungsoo.gptmobile.presentation.ui.setting.gitHubModeConnection(toolState)
            SettingScreen(
                settingViewModel = settingViewModel,
                onNavigationClick = { navController.navigateUp() },
                onNavigateToAiPlatforms = { navController.navigate(Route.AI_PLATFORMS) },
                onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS) },
                onNavigateToOpenRouterSettings = { navController.navigate(Route.OPENROUTER_SETTINGS) },
                onNavigateToToolConnections = { navController.navigate(Route.TOOL_CONNECTIONS) },
                onNavigateToAdvancedSettings = { navController.navigate(Route.ADVANCED_SETTINGS) },
                onNavigateToWorkspaces = { navController.navigate("workspaces") },
                githubWorkspaceEnabled = githubConnection != null,
                onNavigateToFactVault = { navController.navigate(Route.FACT_VAULT) },
                onNavigateToDebugDiagnostics = { navController.navigate(Route.ACTIVITY) },
                onNavigateToAboutPage = { navController.navigate(Route.ABOUT_PAGE) },
                onNavigateToAppearance = { navController.navigate(Route.APPEARANCE) },
                onSearchDestination = { destination, focus ->
                    val encoded = android.net.Uri.encode(focus)
                    val target = when (destination) {
                        "ADVANCED" -> Route.ADVANCED_SETTINGS + "?focus=$encoded"
                        "APPEARANCE" -> Route.APPEARANCE + "?tab=$encoded"
                        "MEMORY" -> Route.FACT_VAULT + "?tab=$encoded"
                        "LOCAL_MODELS" -> Route.LOCAL_MODELS + "?runtime=${focus == "runtime" || focus == "assist"}"
                        "PROFILES" -> if (focus.isBlank()) {
                            Route.AI_PLATFORMS
                        } else {
                            val parts = focus.split('|', limit = 3)
                            Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(parts[0])) + "?tab=${parts.getOrNull(1) ?: "0"}&focus=${android.net.Uri.encode(parts.getOrNull(2).orEmpty())}"
                        }
                        "TOOLS" -> toolSettingsRoute(focus)
                        "DEBUG" -> Route.DEBUG_DIAGNOSTICS + "?focus=$encoded"
                        "STATISTICS" -> Route.USAGE_STATISTICS
                        "BENCHMARKS" -> Route.PROFILE_BENCHMARKS.replace("{profileUid}", "")
                        "WORKSPACE" -> "workspaces"
                        else -> Route.ABOUT_PAGE
                    }
                    navController.navigate(target)
                    if (target == Route.TOOL_CONNECTIONS && focus.isNotBlank()) {
                        navController.currentBackStackEntry?.savedStateHandle?.set("openPlugin", focus)
                    }
                }
            )
        }
        composable(
            Route.WORKSPACES,
            arguments = listOf(
                navArgument("chatId") {
                    type = NavType.IntType
                    defaultValue = 0
                },
                navArgument("tab") { defaultValue = "GitHub" },
                navArgument("runId") { defaultValue = "" }
            )
        ) {
            val toolState by toolConnectionsViewModel.uiState.collectAsStateWithLifecycle()
            dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubConnectionEntry(
                state = toolState,
                onBack = { navController.navigateUp() },
                onManageConnections = { navController.navigate(Route.TOOL_CONNECTIONS) },
                setup = {
                    dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubConnectionSetupScreen(
                        viewModel = toolConnectionsViewModel,
                        onBack = { navController.navigateUp() },
                        onManageConnections = { navController.navigate(Route.TOOL_CONNECTIONS) },
                        onLaunchOAuth = onLaunchOAuth
                    )
                }
            ) { githubConnection ->
                dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceScreen(
                    connection = githubConnection,
                    viewModel = hiltViewModel(key = "github_workspace:${githubConnection.connectionUid}"),
                    programmer = hiltViewModel(key = "github_programmer:${githubConnection.connectionUid}"),
                    onDismiss = { navController.navigateUp() },
                    onOpenConversation = { id -> navController.navigate("chat_room/$id") },
                    onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) },
                    onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
                    onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                    onProfileSettings = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) }
                )
            }
        }
        // Opened from a chat whose GitHub read needed an account. It returns there after sign-in.
        composable(Route.GITHUB_SIGN_IN) {
            val toolState by toolConnectionsViewModel.uiState.collectAsStateWithLifecycle()
            val connected = dev.chungjungsoo.gptmobile.presentation.ui.setting.gitHubModeConnections(toolState).isNotEmpty()
            LaunchedEffect(connected) { if (connected) navController.popBackStack(Route.GITHUB_SIGN_IN, inclusive = true) }
            dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubConnectionSetupScreen(
                viewModel = toolConnectionsViewModel,
                onBack = { navController.navigateUp() },
                onManageConnections = { navController.navigate(Route.TOOL_CONNECTIONS) },
                onLaunchOAuth = onLaunchOAuth,
                afterSignIn = "After sign-in, you return to your chat. Send your request again there."
            )
        }
        composable("runs") {
            dev.chungjungsoo.gptmobile.presentation.ui.workspace.WorkspaceScreen(
                onBack = { navController.navigateUp() },
                onChat = { chatId -> navController.navigate("chat_room/$chatId") },
                initialTab = "Tasks"
            )
        }
        composable(Route.BATCH_MODE) {
            OpenRouterSettingsScreen(
                viewModel = hiltViewModel<OpenRouterSettingsViewModel>(),
                batchMode = true,
                onNavigationClick = { navController.navigateUp() },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onOpenProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", uid)) }
            )
        }
        composable(Route.OPENROUTER_SETTINGS) {
            val viewModel: OpenRouterSettingsViewModel = hiltViewModel()
            OpenRouterSettingsScreen(
                viewModel = viewModel,
                onNavigationClick = { navController.navigateUp() },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onOpenProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", uid)) }
            )
        }
        composable(Route.OPENROUTER_CONNECTION, arguments = listOf(navArgument("connectionUid") { type = NavType.StringType }, navArgument("tab") { defaultValue = "Setup" })) {
            val viewModel: OpenRouterSettingsViewModel = hiltViewModel()
            OpenRouterSettingsScreen(
                viewModel = viewModel,
                onNavigationClick = { navController.navigateUp() },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onOpenProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", uid)) }
            )
        }

        composable(Route.FACT_VAULT + "?tab={tab}", arguments = listOf(navArgument("tab") { defaultValue = "Memories" })) { entry ->
            val viewModel: FactVaultViewModel = hiltViewModel()
            FactVaultScreen(viewModel, initialTab = entry.arguments?.getString("tab") ?: "Memories", onBack = { navController.navigateUp() }, onOpenConversation = { chatId, messageId ->
                navController.navigate("chat_room/$chatId?targetMessageId=${messageId ?: -1}")
            })
        }

        composable(Route.APPEARANCE + "?tab={tab}", arguments = listOf(navArgument("tab") { defaultValue = "0" })) { entry ->
            dev.chungjungsoo.gptmobile.presentation.ui.setting.ThemeSettingsScreen(
                onDismiss = { navController.navigateUp() },
                asDialog = false,
                initialTab = entry.arguments?.getString("tab")?.toIntOrNull() ?: 0
            )
        }
        composable(Route.ADVANCED_SETTINGS + "?focus={focus}", arguments = listOf(navArgument("focus") { defaultValue = "" })) { entry ->
            val settingViewModel = settingsGraphViewModel(navController, entry) ?: return@composable
            AdvancedSettingsScreen(
                viewModel = settingViewModel,
                onNavigationClick = { navController.navigateUp() },
                initialFocus = entry.arguments?.getString("focus").orEmpty()
            )
        }
        composable(Route.USAGE_STATISTICS) {
            dev.chungjungsoo.gptmobile.presentation.ui.setting.UsageStatisticsScreen(onBack = { navController.navigateUp() })
        }
        composable(
            Route.PROFILE_BENCHMARKS,
            arguments = listOf(
                navArgument("profileUid") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) {
            dev.chungjungsoo.gptmobile.presentation.ui.setting.ProfileBenchmarkScreen(
                onBack = { navController.navigateUp() },
                onUsage = { navController.navigate(Route.USAGE_STATISTICS) },
                onOpenAuditConnection = { uid -> navController.navigate(Route.AUDIT_CONNECTION_REPAIR.replace("{connectionUid}", android.net.Uri.encode(uid))) },
                onOpenAuditGatewayProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) }
            )
        }
        composable(Route.DEBUG_DIAGNOSTICS + "?focus={focus}", arguments = listOf(navArgument("focus") { defaultValue = "" })) { entry ->
            val settingViewModel = settingsGraphViewModel(navController, entry) ?: return@composable
            DebugDiagnosticsScreen(
                settingViewModel = settingViewModel,
                onNavigationClick = { navController.navigateUp() },
                onStatisticsClick = { navController.navigate(Route.USAGE_STATISTICS) },
                onBenchmarksClick = { navController.navigate(Route.PROFILE_BENCHMARKS.replace("{profileUid}", "")) },
                initialFocus = entry.arguments?.getString("focus").orEmpty(),
                toolConnectionsViewModel = toolConnectionsViewModel,
                onOpenAuditConnection = { uid -> navController.navigate(Route.AUDIT_CONNECTION_REPAIR.replace("{connectionUid}", android.net.Uri.encode(uid))) },
                onOpenAuditGatewayProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) }
            )
        }
        composable(Route.AI_PLATFORMS) { entry ->
            val settingViewModel = settingsGraphViewModel(navController, entry) ?: return@composable
            AiPlatformsScreen(
                settingViewModel = settingViewModel,
                onNavigationClick = { navController.navigateUp() },
                onNavigateToAddPlatform = { navController.navigate(Route.ADD_PLATFORM) },
                onNavigateToOpenRouterSettings = { navController.navigate(Route.OPENROUTER_SETTINGS) },
                onNavigateToProviderSettings = { connectionUid ->
                    navController.navigate(
                        Route.PROVIDER_CONNECTION_SETTINGS.replace("{connectionUid}", connectionUid)
                    )
                },
                onNavigateToPlatformSetting = { platformUid ->
                    navController.navigate(
                        Route.PLATFORM_SETTINGS.replace("{platformUid}", platformUid)
                    )
                }
            )
        }
        composable(
            Route.PROVIDER_CONNECTION_SETTINGS,
            arguments = listOf(navArgument("connectionUid") { type = NavType.StringType })
        ) { backStackEntry ->
            val settingViewModel = settingsGraphViewModel(navController, backStackEntry) ?: return@composable
            ProviderConnectionSettingsScreen(
                connectionUid = backStackEntry.arguments?.getString("connectionUid").orEmpty(),
                settingViewModel = settingViewModel,
                onNavigationClick = { navController.navigateUp() },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onOpenProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", uid)) }
            )
        }
        composable(Route.ADD_PLATFORM) { entry ->
            val settingViewModel = settingsGraphViewModel(navController, entry) ?: return@composable
            val providerConnections by settingViewModel.providerConnections.collectAsStateWithLifecycle()
            val profiles by settingViewModel.platformState.collectAsStateWithLifecycle()
            val reusableLabels = remember(profiles) {
                collectReusableProfileLabels(profiles.map { it.labels })
            }
            AddPlatformScreen(
                onNavigationClick = { navController.navigateUp() },
                savedConnections = providerConnections,
                reusableLabels = reusableLabels,
                onSave = { platform, newConnection, credential ->
                    settingViewModel.addPlatform(platform, newConnection, credential)
                    navController.navigateUp()
                },
                onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") }
            )
        }
        composable(
            Route.PLATFORM_SETTINGS + "?tab={tab}&focus={focus}",
            arguments = listOf(
                navArgument("platformUid") { type = NavType.StringType },
                navArgument("tab") {
                    type = NavType.IntType
                    defaultValue = 0
                },
                navArgument("focus") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { backStackEntry ->
            val platformUid = backStackEntry.arguments?.getString("platformUid") ?: ""
            val platformViewModel: PlatformSettingViewModel = hiltViewModel(backStackEntry)
            PlatformSettingScreen(
                settingViewModel = platformViewModel,
                initialTab = backStackEntry.arguments?.getInt("tab") ?: 0,
                initialFocus = backStackEntry.arguments?.getString("focus").orEmpty(),
                onNavigationClick = { navController.navigateUp() },
                onNavigateToBenchmarks = { navController.navigate(Route.PROFILE_BENCHMARKS.replace("{profileUid}", android.net.Uri.encode(platformUid))) },
                onNavigateToUsage = { navController.navigate(Route.USAGE_STATISTICS) },
                onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
                onNavigateToUltra = { navController.navigate(Route.ADVANCED_SETTINGS + "?focus=ultra") { launchSingleTop = true } },
                onNavigateToMcpTools = {
                    navController.navigate(
                        Route.MCP_TOOLS_SELECTION.replace("{platformUid}", platformUid)
                    )
                }
            )
        }
        composable(
            Route.MCP_TOOLS_SELECTION,
            arguments = listOf(navArgument("platformUid") { type = NavType.StringType })
        ) { backStackEntry ->
            val platformUid = backStackEntry.arguments?.getString("platformUid") ?: ""
            val platformViewModel: PlatformSettingViewModel = hiltViewModel(
                remember(backStackEntry) {
                    runCatching { navController.getBackStackEntry(Route.PLATFORM_SETTINGS.replace("{platformUid}", platformUid)) }.getOrElse { backStackEntry }
                }
            )
            McpToolsSelectionScreen(
                platformUid = platformUid,
                viewModel = platformViewModel,
                onNavigationClick = { navController.navigateUp() }
            )
        }
        composable(
            Route.LOCAL_MODELS + "?marketplace={marketplace}&runtime={runtime}",
            arguments = listOf(
                navArgument("marketplace") {
                    type = NavType.BoolType
                    defaultValue = false
                },
                navArgument("runtime") {
                    type = NavType.BoolType
                    defaultValue = false
                }
            )
        ) { entry ->
            LocalModelsScreen(
                startInMarketplace = entry.arguments?.getBoolean("marketplace") == true,
                startInDelegation = entry.arguments?.getBoolean("runtime") == true,
                onOpenProfile = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", uid)) },
                onUseProfile = { uid -> navController.navigate("chat_room/0?enabled=$uid&mode=STANDARD") },
                onNavigationClick = { navController.navigateUp() }
            )
        }
        composable(Route.VIRTUAL_ASSIST) {
            VirtualAssistPanel(onBack = { navController.navigateUp() })
        }
        composable(Route.TOOL_CONNECTIONS) { entry ->
            val openPlugin by entry.savedStateHandle.getStateFlow("openPlugin", "").collectAsStateWithLifecycle()
            ToolConnectionsScreen(
                viewModel = toolConnectionsViewModel,
                openPlugin = openPlugin,
                onOpenBatch = { navController.navigate(Route.BATCH_MODE) },
                onPluginOpened = { entry.savedStateHandle["openPlugin"] = "" },
                onLaunchOAuth = onLaunchOAuth,
                onOpenGitHubConversation = { id -> navController.navigate("chat_room/$id") },
                onOpenResearch = { id ->
                    navController.navigate(Route.STARTUP_CHAT + "&startupChatMode=RESEARCH")
                    if (id != null) navController.currentBackStackEntry?.savedStateHandle?.set("researchDraftId", id)
                },
                onNavigationClick = { navController.navigateUp() },
                onMarketplaceClick = { navController.navigate(Route.MCP_MARKETPLACE) },
                onWebCatalogClick = {
                    navController.navigate(Route.MCP_MARKETPLACE)
                    navController.currentBackStackEntry?.savedStateHandle?.set("webCatalog", true)
                },
                onAddConnectionClick = { navController.navigate(Route.ADD_TOOL_CONNECTION) },
                onEditConnectionClick = { connectionUid ->
                    navController.navigate(Route.EDIT_TOOL_CONNECTION.replace("{connectionUid}", connectionUid))
                }
            )
        }
        composable(Route.MCP_MARKETPLACE) { entry ->
            val settings = settingsGraphViewModel(navController, entry) ?: return@composable
            val profiles by settings.platformState.collectAsStateWithLifecycle()
            var installedName by remember { mutableStateOf<String?>(null) }
            val uiState by toolConnectionsViewModel.uiState.collectAsStateWithLifecycle()
            val mcpProvider = remember {
                ToolConnectionsViewModel.providers.first { it.type == ToolConnectionType.MCP }
            }
            fun openPlugin(key: String) {
                if (!navController.popBackStack(Route.TOOL_CONNECTIONS, inclusive = false)) {
                    navController.navigate(Route.TOOL_CONNECTIONS)
                }
                navController.currentBackStackEntry?.savedStateHandle?.set("openPlugin", key)
            }
            McpMarketplaceScreen(
                connectionsViewModel = toolConnectionsViewModel,
                startWithWebSources = entry.savedStateHandle.get<Boolean>("webCatalog") == true,
                onOpenWebSearch = { openPlugin("web-search") },
                onOpenAmazon = { openPlugin("amazon") },
                onNavigationClick = { navController.navigateUp() },
                onInstallPresetWithConfig = { preset, name, alias, endpoint, authType, credential, allowCleartext ->
                    toolConnectionsViewModel.saveConnection(
                        existing = null,
                        provider = mcpProvider,
                        name = name,
                        alias = alias,
                        endpointUrl = endpoint,
                        authType = authType,
                        credential = credential,
                        oauthClientId = "",
                        allowCleartext = allowCleartext,
                        clearCredential = false,
                        marketplaceProviderId = preset.id,
                        onSuccess = {
                            if (authType == dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType.OAUTH) {
                                navController.navigateUp()
                            } else {
                                installedName = name
                            }
                        }
                    )
                }
            )
            installedName?.let { name ->
                dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog(
                    onDismissRequest = { installedName = null },
                    title = { androidx.compose.material3.Text("$name saved") },
                    text = {
                        androidx.compose.foundation.lazy.LazyColumn {
                            item { androidx.compose.material3.Text(stringResource(R.string.ui_v2_choose_an_ai_profile_then_select_the_server_tools_it_may_use)) }
                            items(profiles.size) { index ->
                                val profile = profiles[index]
                                androidx.compose.material3.TextButton(onClick = {
                                    installedName = null
                                    navController.navigate(Route.MCP_TOOLS_SELECTION.replace("{platformUid}", profile.uid))
                                }) { androidx.compose.material3.Text(profile.name) }
                            }
                            if (profiles.isEmpty()) item { androidx.compose.material3.Text(stringResource(R.string.ui_v2_add_an_ai_profile_in_settings_to_enable_its_tools)) }
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            installedName = null
                            navController.navigateUp()
                        }) { androidx.compose.material3.Text(stringResource(R.string.done)) }
                    }
                )
            }
            uiState.errorMessage?.let { message ->
                dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog(
                    onDismissRequest = toolConnectionsViewModel::clearError,
                    title = { androidx.compose.material3.Text(stringResource(R.string.ui_v2_could_not_install)) },
                    text = { androidx.compose.material3.Text(message) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = toolConnectionsViewModel::clearError) { androidx.compose.material3.Text(stringResource(R.string.local_tools_settings_panel_label_12)) } }
                )
            }
        }
        composable(Route.ADD_TOOL_CONNECTION) {
            ToolConnectionEditorScreen(
                viewModel = toolConnectionsViewModel,
                onNavigationClick = { navController.navigateUp() },
                onSaveComplete = { navController.navigateUp() }
            )
        }
        composable(
            Route.AUDIT_CONNECTION_REPAIR,
            arguments = listOf(navArgument("connectionUid") { type = NavType.StringType })
        ) { entry ->
            dev.chungjungsoo.gptmobile.presentation.ui.setting.AuditConnectionRepairScreen(
                connectionUid = entry.arguments?.getString("connectionUid").orEmpty(),
                viewModel = toolConnectionsViewModel,
                onBack = { navController.navigateUp() },
                onEdit = { uid -> navController.navigate(Route.AUDIT_CONNECTION_EDIT.replace("{connectionUid}", android.net.Uri.encode(uid))) },
                onLaunchOAuth = onLaunchOAuth
            )
        }
        composable(
            Route.AUDIT_CONNECTION_EDIT,
            arguments = listOf(navArgument("connectionUid") { type = NavType.StringType })
        ) { entry ->
            ToolConnectionEditorScreen(
                connectionUid = entry.arguments?.getString("connectionUid"),
                viewModel = toolConnectionsViewModel,
                onNavigationClick = { navController.navigateUp() },
                onSaveComplete = { navController.navigateUp() },
                probeAfterSave = false
            )
        }
        composable(
            Route.EDIT_TOOL_CONNECTION,
            arguments = listOf(navArgument("connectionUid") { type = NavType.StringType })
        ) {
            ToolConnectionEditorScreen(
                connectionUid = it.arguments?.getString("connectionUid"),
                viewModel = toolConnectionsViewModel,
                onNavigationClick = { navController.navigateUp() },
                onSaveComplete = { navController.navigateUp() }
            )
        }
        composable(Route.ABOUT_PAGE) {
            AboutScreen(
                onNavigationClick = { navController.navigateUp() },
                onNavigationToLicense = { navController.navigate(Route.LICENSE) },
                onReplayIntroduction = { navController.navigate(Route.INTRODUCTION_REPLAY) },
                onReportIssue = onReportIssue
            )
        }
        composable(Route.LICENSE) {
            LicenseScreen(onNavigationClick = { navController.navigateUp() })
        }
    }
}

fun NavGraphBuilder.githubChatNavigation(navController: NavHostController, toolConnections: Lazy<ToolConnectionsViewModel>, onLaunchOAuth: (String) -> Unit = {}) {
    val toolConnectionsViewModel by toolConnections
    composable(
        "github_chat/{profileUid}?privacyLocked={privacyLocked}",
        arguments = listOf(
            navArgument("profileUid") { type = NavType.StringType },
            navArgument("privacyLocked") {
                type = NavType.BoolType
                defaultValue = false
            }
        )
    ) { entry ->
        val toolState by toolConnectionsViewModel.uiState.collectAsStateWithLifecycle()
        dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubConnectionEntry(
            state = toolState,
            onBack = { navController.navigateUp() },
            onManageConnections = { navController.navigate(Route.TOOL_CONNECTIONS) },
            setup = {
                androidx.activity.compose.BackHandler { navController.navigateUp() }
                dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubConnectionSetupScreen(
                    viewModel = toolConnectionsViewModel,
                    onBack = { navController.navigateUp() },
                    onManageConnections = { navController.navigate(Route.TOOL_CONNECTIONS) },
                    onLaunchOAuth = onLaunchOAuth
                )
            }
        ) { connection ->
            dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceScreen(
                connection = connection,
                viewModel = hiltViewModel(key = "github_workspace:${connection.connectionUid}"),
                programmer = hiltViewModel(key = "github_programmer:${connection.connectionUid}"),
                onDismiss = { navController.navigateUp() },
                initialProfileUid = entry.arguments?.getString("profileUid"),
                newConversation = true,
                privacyModeLocked = entry.arguments?.getBoolean("privacyLocked") == true,
                onOpenConversation = { id -> navController.navigate("chat_room/$id") },
                onReviewEvidenceAccess = { navController.navigate(Route.TOOL_CONNECTIONS) },
                onNavigateToLocalModels = { navController.navigate(Route.LOCAL_MODELS + "?marketplace=true") },
                onManageProfiles = { navController.navigate(Route.AI_PLATFORMS) },
                onProfileSettings = { uid -> navController.navigate(Route.PLATFORM_SETTINGS.replace("{platformUid}", android.net.Uri.encode(uid))) }
            )
        }
    }
}
