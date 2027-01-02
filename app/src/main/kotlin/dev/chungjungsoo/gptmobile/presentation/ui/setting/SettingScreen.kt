package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.common.backSlideFadeEnter
import dev.chungjungsoo.gptmobile.presentation.common.backSlideFadeExit
import dev.chungjungsoo.gptmobile.presentation.common.forwardSlideFadeEnter
import dev.chungjungsoo.gptmobile.presentation.common.forwardSlideFadeExit
import dev.chungjungsoo.gptmobile.presentation.ui.localmodel.rememberLocalEngineAvailable
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingScreen(
    settingViewModel: SettingViewModelV2,
    onNavigationClick: () -> Unit,
    onNavigateToAiPlatforms: () -> Unit,
    onNavigateToLocalModels: () -> Unit,
    onNavigateToOpenRouterSettings: () -> Unit = {},
    onNavigateToToolConnections: () -> Unit,
    onNavigateToAdvancedSettings: () -> Unit,
    onNavigateToDebugDiagnostics: () -> Unit,
    onNavigateToAboutPage: () -> Unit,
    onNavigateToFactVault: () -> Unit = {},
    onNavigateToWorkspaces: () -> Unit = {},
    githubWorkspaceEnabled: Boolean = false,
    onNavigateToAppearance: () -> Unit = settingViewModel::openThemeDialog,
    onSearchDestination: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    homeViewModel: SettingsHomeViewModel = hiltViewModel()
) {
    val activationRequest by settingViewModel.pendingProviderActivation.collectAsStateWithLifecycle()
    activationRequest?.let { ProviderActivationDialog(it, settingViewModel::confirmProviderActivation, settingViewModel::dismissProviderActivation) }
    val platforms by settingViewModel.platformState.collectAsStateWithLifecycle()
    val providerConnections by settingViewModel.providerConnections.collectAsStateWithLifecycle()
    val dialogState by settingViewModel.dialogState.collectAsStateWithLifecycle()
    val debugMode by settingViewModel.debugMode.collectAsStateWithLifecycle()
    val featureSettings by settingViewModel.featureSettings.collectAsStateWithLifecycle()
    val assistOptions by homeViewModel.assistOptions.collectAsStateWithLifecycle()
    val studios = StudioPreferences.observe()
    var studioEditor by rememberSaveable { mutableStateOf<StudioKind?>(null) }
    var showResearch by rememberSaveable { mutableStateOf(false) }
    var showReading by rememberSaveable { mutableStateOf(false) }
    val openUltra = { onSearchDestination(SettingsSearchDestination.ADVANCED.name, "ultra") }
    var showGateway by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchVisible by rememberSaveable { mutableStateOf(false) }
    var showHome by rememberSaveable { mutableStateOf(false) }
    var selectedHomeCategory by remember { mutableStateOf<String?>(null) }
    val memory: FactVaultViewModel = hiltViewModel()
    val vault by memory.vault.collectAsStateWithLifecycle()
    val memoryVisible = vault.enabled && featureSettings.isToolPluginEnabled(ToolPluginId.LOCAL_MEMORY)
    val researchVisible = featureSettings.isToolPluginEnabled(ToolPluginId.DEEP_RESEARCH)
    val localAvailable = featureSettings.localModelsEnabled && rememberLocalEngineAvailable()
    LaunchedEffect(featureSettings.showSettingsOverview, featureSettings.gatewayPluginEnabled, researchVisible) {
        if (!featureSettings.showSettingsOverview) {
            showHome = false
            selectedHomeCategory = null
        }
        if (!featureSettings.gatewayPluginEnabled) showGateway = false
        if (!researchVisible) showResearch = false
    }
    val menuState = rememberLazyListState()
    val menuScope = rememberCoroutineScope()
    val homeTransitionState = remember { SeekableTransitionState(showHome) }
    val homeTransition = rememberTransition(homeTransitionState, label = "Settings Home tab navigation")
    LaunchedEffect(showHome) { homeTransitionState.animateTo(showHome) }
    PredictiveBackHandler(enabled = showHome) { events ->
        try {
            events.collect { event -> homeTransitionState.seekTo(event.progress.coerceIn(0f, 1f), targetState = false) }
            showHome = false
        } catch (cancelled: CancellationException) {
            menuScope.launch { homeTransitionState.animateTo(showHome) }
            throw cancelled
        }
    }
    val homePoints = if (featureSettings.showSettingsOverview) {
        val activity by homeViewModel.activity.collectAsStateWithLifecycle()
        val toolConnections by homeViewModel.connections.collectAsStateWithLifecycle()
        val homeToolGroups by homeViewModel.toolGroups.collectAsStateWithLifecycle()
        val wallet by homeViewModel.wallet.collectAsStateWithLifecycle()
        val nowSeconds by homeViewModel.nowSeconds.collectAsStateWithLifecycle()
        val backupStatus by settingViewModel.backupStatus.collectAsStateWithLifecycle()
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, homeViewModel, settingViewModel) {
            // Adding the observer delivers ON_RESUME immediately for an already resumed owner.
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    homeViewModel.refreshLocalSummary()
                    settingViewModel.refreshBackupStatus()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        settingsHomePoints(featureSettings, platforms, providerConnections, activity, toolConnections, wallet, backupStatus, nowSeconds, homeToolGroups)
    } else {
        emptyList()
    }
    homePoints.firstOrNull { it.id == selectedHomeCategory }?.let { point ->
        HomeSubjectsDialog(point, onDismiss = { selectedHomeCategory = null }, onConfigure = {
            selectedHomeCategory = null
            showHome = true
        })
    }
    val openResearch = {
        if (featureSettings.isToolPluginEnabled(dev.chungjungsoo.gptmobile.data.model.ToolPluginId.DEEP_RESEARCH)) {
            showResearch = true
        } else {
            onSearchDestination(researchEntry.destination.name, researchEntry.focus)
        }
    }
    val searchEntries = if (searchVisible) {
        val advancedKeys = visibleAdvancedKeys(featureSettings)
        val candidates = SettingsSearchRegistry.entries.filter { it.destination != SettingsSearchDestination.WORKSPACE } +
            memoryControlSearchEntries + privacyControlSearchEntries +
            platforms.filter { localAvailable || it.compatibleType != dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM }.flatMap { profile -> profileControlSearchEntries(profile, providerConnections.any { it.uid == profile.providerConnectionUid }) + SettingsSearchEntry("profile.${profile.uid}", profile.name, "AI › Profiles › ${profile.name}", SettingsSearchDestination.PROFILES, profile.uid, "${profile.model} ${profile.compatibleType}") }
        candidates.filter { entry ->
            when (entry.destination) {
                SettingsSearchDestination.GATEWAY -> featureSettings.gatewayPluginEnabled
                SettingsSearchDestination.LOCAL_MODELS -> localAvailable
                SettingsSearchDestination.MEMORY -> memoryVisible
                SettingsSearchDestination.DELEGATION -> featureSettings.ultraIntelligenceEnabled
                SettingsSearchDestination.DEBUG, SettingsSearchDestination.STATISTICS, SettingsSearchDestination.BENCHMARKS -> entry.visibleForDebug(debugMode, memoryVisible)
                SettingsSearchDestination.ADVANCED -> entry.key == "overview" || entry.focus.substringBefore(':') in advancedKeys
                else -> entry.key != researchEntry.key || researchVisible
            }
        }
    } else {
        emptyList()
    }

    homeTransition.AnimatedContent(
        transitionSpec = {
            if (targetState) forwardSlideFadeEnter() togetherWith forwardSlideFadeExit() else backSlideFadeEnter() togetherWith backSlideFadeExit()
        }
    ) { homeOpen ->
        if (homeOpen && featureSettings.showSettingsOverview) {
            val homeToolGroups by homeViewModel.toolGroups.collectAsStateWithLifecycle()
            val wallet by homeViewModel.wallet.collectAsStateWithLifecycle()
            val homeSaveError by homeViewModel.saveError.collectAsStateWithLifecycle()
            SettingsHomeScreen(
                configuration = featureSettings.settingsHome,
                points = homePoints,
                profiles = platforms,
                providerConnections = providerConnections,
                wallet = wallet,
                saveError = homeSaveError,
                onSetItem = homeViewModel::setItem,
                onSelectProfiles = homeViewModel::selectProfiles,
                toolGroups = homeToolGroups,
                onSelectToolSubjects = homeViewModel::selectToolSubjects,
                onSelectWalletConnection = homeViewModel::selectWalletConnection,
                onHideWalletAmounts = homeViewModel::hideWalletAmounts,
                onOpenRouter = onNavigateToOpenRouterSettings,
                onBack = { showHome = false }
            )
        } else {
            Scaffold(
                modifier = modifier.fillMaxSize(),
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.settings)) },
                        navigationIcon = {
                            IconButton(onClick = onNavigationClick) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = stringResource(R.string.go_back)
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = {
                                searchVisible = !searchVisible
                                if (!searchVisible) query = "" else menuScope.launch { menuState.animateScrollToItem(0) }
                            }, modifier = Modifier.testTag("settings_search_toggle")) {
                                Icon(if (searchVisible) Icons.Rounded.Close else Icons.Rounded.Search, if (searchVisible) "Close Settings search" else "Search Settings")
                            }
                        }
                    )
                }
            ) { innerPadding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    state = menuState,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    if (searchVisible) {
                        item(key = "settings_search") {
                            SettingsDiscoveryPanel(
                                query = query,
                                onQueryChange = { query = it },
                                requestFocus = true,
                                entries = searchEntries,
                                onSelect = { entry ->
                                    val kind = StudioKind.entries.find { it.entry.key == entry.key }
                                    if (kind != null && kind.enabled(studios)) {
                                        studioEditor = kind
                                    } else if (entry.key == "debug.switch") {
                                        onNavigateToDebugDiagnostics()
                                    } else if (entry.key == "appearance.reading") {
                                        showReading = true
                                    } else if (entry.key == researchEntry.key) {
                                        openResearch()
                                    } else {
                                        when (entry.destination) {
                                            SettingsSearchDestination.BACKUP -> settingViewModel.openBackupRestoreDialog()
                                            SettingsSearchDestination.DELEGATION -> openUltra()
                                            SettingsSearchDestination.GATEWAY -> showGateway = true
                                            else -> onSearchDestination(entry.destination.name, entry.focus)
                                        }
                                    }
                                }
                            )
                        }
                    }
                    if (featureSettings.showSettingsOverview) item(key = "settings_home") { SettingsHomePanel(homePoints, onClick = { showHome = true }, onCategoryClick = { selectedHomeCategory = it }) }
                    if (query.isBlank()) {
                        item {
                            SettingsCategory("Connection & workspace", "AI profiles, models and connected work", initiallyExpanded = true) {
                                SettingsDestination(Icons.Rounded.SmartToy, "AI Profile Settings", onNavigateToAiPlatforms)
                                if (featureSettings.ultraIntelligenceEnabled) SettingsDestination(Icons.Rounded.AutoAwesome, stringResource(R.string.ultra_slider_title), openUltra)
                                if (localAvailable) SettingsDestination(Icons.Rounded.Storage, "Local Models", onNavigateToLocalModels)
                                if (featureSettings.gatewayPluginEnabled) SettingsDestination(Icons.Rounded.Storage, "Gateway", { showGateway = true })
                            }
                        }
                        item {
                            SettingsCategory("Behavior", "Tools, memory and recommended service options", initiallyExpanded = true) {
                                SettingsDestination(Icons.Rounded.Build, "Plugins & Tools", onNavigateToToolConnections)
                                StudioMenuDestinations(studios) { studioEditor = it }
                                if (assistOptions.enabled) {
                                    SettingsDestination(
                                        Icons.Rounded.AutoAwesome,
                                        virtualAssistEntry.title,
                                        onClick = { onSearchDestination(virtualAssistEntry.destination.name, virtualAssistEntry.focus) }
                                    )
                                }
                                if (memoryVisible) SettingsDestination(Icons.Rounded.AccountTree, "Memory", onNavigateToFactVault)
                                if (researchVisible) SettingsDestination(Icons.Rounded.Psychology, researchEntry.title, openResearch)
                            }
                        }
                        item {
                            SettingsCategory("Appearance", "Themes, colors and text") {
                                SettingsDestination(Icons.Rounded.Palette, "Themes", onNavigateToAppearance)
                                SettingsDestination(Icons.Rounded.Description, "Reading Comfort", { showReading = true })
                            }
                        }
                        item {
                            SettingsCategory("Advanced", "Limits, performance and diagnostics") {
                                SettingsDestination(Icons.Rounded.Tune, "Advanced Settings", onNavigateToAdvancedSettings)
                                SettingsDestination(Icons.Rounded.BugReport, "Debug & Diagnostics", onNavigateToDebugDiagnostics)
                            }
                        }
                        item {
                            SettingsCategory("Data & About", "Backup, recovery and app information") {
                                SettingsDestination(Icons.Rounded.Backup, "Backup & Restore", settingViewModel::openBackupRestoreDialog)
                                SettingsDestination(Icons.Rounded.Info, "About", onNavigateToAboutPage)
                            }
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                }
            }
        }
    }

    studioEditor?.let { kind ->
        StudioDefaultsEditor(kind, studios, featureSettings.isToolPluginEnabled(ToolPluginId.TRIPO)) { studioEditor = null }
    }
    if (showResearch) ResearchFeatureScreen(onClose = { showResearch = false })
    if (showGateway && featureSettings.gatewayPluginEnabled) GatewayWelcome(configured = featureSettings.gatewayVerifiedConnections.isNotEmpty(), onDismiss = { showGateway = false })

    if (showReading) ReadingComfortDialog(featureSettings.readingComfort, settingViewModel::updateReadingComfort) { showReading = false }

    if (dialogState.isThemeDialogOpen) {
        ThemeSettingDialog(settingViewModel)
    }

    BackupRestoreHost(settingViewModel)
}

@Composable
private fun SettingsCategory(title: String, detail: String, initiallyExpanded: Boolean = false, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    androidx.compose.material3.Card(
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = MaterialTheme.shapes.large
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }.padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (expanded) "−" else "+", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (expanded) content()
        }
    }
}

@Composable
internal fun StudioMenuDestinations(defaults: StudioDefaults, onOpen: (StudioKind) -> Unit) {
    for (kind in StudioKind.entries) {
        if (kind.enabled(defaults)) {
            SettingsDestination(
                icon = kind.icon,
                title = kind.entry.title,
                onClick = { onOpen(kind) },
                modifier = Modifier.testTag("studio.defaults.${kind.entry.key}")
            )
        }
    }
}

@Composable
internal fun SettingsDestination(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(14.dp))
        Text(
            title.split(Regex("\\s+")).joinToString(" ") { word -> word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() } },
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ThemeSettingDialog(settingViewModel: SettingViewModelV2) {
    ThemeSettingsScreen(onDismiss = settingViewModel::closeThemeDialog)
}
