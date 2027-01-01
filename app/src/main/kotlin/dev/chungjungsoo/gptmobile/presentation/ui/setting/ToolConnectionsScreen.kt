package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.network.ApiCredentialRotator
import dev.chungjungsoo.gptmobile.presentation.common.DestinationCard
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.RadioItem
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.util.PERMISSION_ACCESS_LOCAL_NETWORK
import dev.chungjungsoo.gptmobile.util.pinnedExitUntilCollapsedScrollBehavior
import dev.chungjungsoo.gptmobile.util.requiresLocalNetworkAccess

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolConnectionsScreen(
    modifier: Modifier = Modifier,
    viewModel: ToolConnectionsViewModel = hiltViewModel(),
    onLaunchOAuth: (String) -> Unit = {},
    onMarketplaceClick: () -> Unit = {},
    onWebCatalogClick: () -> Unit = onMarketplaceClick,
    onOpenGitHubConversation: (Int) -> Unit = {},
    onOpenResearch: (String?) -> Unit = {},
    onOpenBatch: () -> Unit = {},
    openPlugin: String = "",
    onPluginOpened: () -> Unit = {},
    onAddConnectionClick: () -> Unit,
    onEditConnectionClick: (String) -> Unit,
    onNavigationClick: () -> Unit
) {
    val features by viewModel.features.collectAsStateWithLifecycle()
    var search by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val preferences: SettingViewModelV2 = hiltViewModel()
    val memory: FactVaultViewModel = hiltViewModel()
    val vault by memory.vault.collectAsStateWithLifecycle()
    var memorySettingsOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (memorySettingsOpen) {
        dev.chungjungsoo.gptmobile.presentation.common.FadingDialog(onDismissRequest = { memorySettingsOpen = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            FactVaultScreen(memory, onBack = { memorySettingsOpen = false })
        }
    }
    var showAccessAudit by remember { mutableStateOf(false) }
    var toolkitFilter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(ToolkitFilter.ALL) }
    var toolkitSort by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(ToolkitSort.NAME) }
    val marketplaceViewModel: dev.chungjungsoo.gptmobile.presentation.ui.mcp.MarketplaceViewModel = hiltViewModel()
    val installations by marketplaceViewModel.installations.collectAsStateWithLifecycle()
    val marketplaceState by marketplaceViewModel.uiState.collectAsStateWithLifecycle()
    var pluginSettings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var connectionManagerPlugin by remember { mutableStateOf<String?>(null) }
    var amazonMcpSetup by remember { mutableStateOf(false) }
    if (amazonMcpSetup) {
        dev.chungjungsoo.gptmobile.presentation.ui.mcp.McpPresetConfigureDialog(
            preset = requireNotNull(dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog.findById("jannafta-amazon")),
            onDismissRequest = { amazonMcpSetup = false },
            onConfirm = { name, alias, endpoint, auth, credential, cleartext ->
                viewModel.saveConnection(
                    existing = null,
                    provider = ToolConnectionsViewModel.providers.first { it.type == ToolConnectionType.MCP },
                    name = name,
                    alias = alias,
                    endpointUrl = endpoint,
                    authType = auth,
                    credential = credential,
                    oauthClientId = "",
                    allowCleartext = cleartext,
                    clearCredential = false,
                    marketplaceProviderId = "jannafta-amazon",
                    onSuccess = { amazonMcpSetup = false }
                )
            }
        )
    }
    var pairingLink by remember { mutableStateOf<String?>(null) }
    val pairingContext = LocalContext.current
    pairingLink?.let { entered ->
        val valid = runCatching { dev.chungjungsoo.gptmobile.data.pairing.PairingLink.parse(entered) }.isSuccess
        AlertDialog(
            onDismissRequest = { pairingLink = null },
            title = { Text(stringResource(R.string.pair_server_title)) },
            text = { OutlinedTextField(entered, { pairingLink = it.take(4096) }, label = { Text(stringResource(R.string.pair_server_link)) }) },
            confirmButton = {
                TextButton(enabled = valid, onClick = {
                    pairingContext.startActivity(Intent(pairingContext, ServerPairingActivity::class.java).setData(Uri.parse(entered)))
                    pairingLink = null
                }) { Text(stringResource(R.string.pair_server_review)) }
            },
            dismissButton = { TextButton(onClick = { pairingLink = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    val scrollState = rememberScrollState()
    val scrollBehavior = pinnedExitUntilCollapsedScrollBehavior(
        canScroll = { scrollState.canScrollForward || scrollState.canScrollBackward }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    uiState.gitHubPublicSignInUid?.let {
        AlertDialog(
            onDismissRequest = viewModel::cancelGitHubSignIn,
            title = { Text("Finish GitHub sign-in") },
            text = { Text("Complete secure authorization in your browser. Check the project app name and requested repository access. GitHub authorization requires an internet connection.") },
            confirmButton = { TextButton(onClick = viewModel::cancelGitHubSignIn) { Text("Cancel sign-in") } }
        )
    }
    uiState.gitHubSignIn?.let { signIn ->
        val browserContext = LocalContext.current
        AlertDialog(
            onDismissRequest = viewModel::cancelGitHubSignIn,
            title = { Text("Sign in with GitHub") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Open GitHub and enter this code. Check the app name and requested repository permissions before authorizing.")
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(signIn.userCode, style = MaterialTheme.typography.headlineMedium)
                    }
                    Text("Waiting for GitHub approval…")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching {
                        dev.chungjungsoo.gptmobile.data.github.GitHubDeviceAuthClient.requireTrustedVerificationUri(signIn.verificationUri)
                        browserContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(signIn.verificationUri)))
                    }.onFailure {
                        viewModel.cancelGitHubSignIn()
                        viewModel.failOAuthLaunch()
                    }
                }) { Text("Open GitHub") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelGitHubSignIn) { Text("Cancel") } }
        )
    }
    var browsingConnectionUid by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val browsingConnection = uiState.connections.firstOrNull { it.connectionUid == browsingConnectionUid }
    browsingConnection?.let { connection ->
        if (connection.type == ToolConnectionType.GITHUB) {
            GitHubWorkspaceScreen(connection, onDismiss = { browsingConnectionUid = null }, onOpenConversation = { id ->
                browsingConnectionUid = null
                onOpenGitHubConversation(id)
            })
        } else {
            McpBrowserDialog(connection, onDismiss = { browsingConnectionUid = null })
        }
    }
    var permissionsConnection by remember { mutableStateOf<ToolConnection?>(null) }
    var deletingConnection by remember { mutableStateOf<ToolConnection?>(null) }
    var pendingOAuthConnection by remember { mutableStateOf<ToolConnection?>(null) }
    permissionsConnection?.let { selected ->
        ToolPolicyDialog(selected, onDismiss = { permissionsConnection = null }, onResetGrants = { viewModel.revokeToolGrants(selected.connectionUid) }) { policy, reads ->
            viewModel.savePolicy(selected, policy, reads)
            permissionsConnection = null
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingOAuthConnection
        pendingOAuthConnection = null
        if (granted && pending != null) {
            viewModel.startOAuth(pending.connectionUid)
        } else if (!granted) {
            Toast.makeText(context, R.string.local_network_permission_required, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.oauthLaunches.collect(onLaunchOAuth)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val studios = StudioPreferences.observe()
    var studioEditor by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<StudioKind?>(null) }
    studioEditor?.let { kind ->
        StudioDefaultsEditor(kind, studios, features.isToolPluginEnabled(ToolPluginId.TRIPO)) { studioEditor = null }
    }
    val services = remember(uiState.connections, installations) { toolServiceItems(uiState.connections, installations) + batchModePlugin + tripoPlugin }
    val assist: VirtualAssistViewModel = hiltViewModel()
    val assistOptions by assist.options.collectAsStateWithLifecycle()
    LaunchedEffect(features.voiceChatTurnedOff, assistOptions.enabled) {
        if (features.voiceChatTurnedOff && assistOptions.enabled) assist.configure(assistOptions.copy(enabled = false))
    }
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(PluginPage.ALL) }
    var webSection by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(WebSection.OVERVIEW) }
    var amazonFromSources by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var addAmazonKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    fun navigate(target: PluginPage) {
        if (target == PluginPage.SEARCH && page != PluginPage.AMAZON) {
            webSection = when {
                search.contains("ultra search", true) -> WebSection.ULTRA
                search.isBlank() -> WebSection.OVERVIEW
                search.contains("crawl", true) || search.contains("intelligence", true) -> WebSection.CRAWLING
                search.contains("web", true) || search.contains("page", true) -> WebSection.OVERVIEW
                else -> WebSection.SOURCES
            }
        }
        amazonFromSources = page == PluginPage.SEARCH && target == PluginPage.AMAZON
        page = target
        search = ""
        toolkitFilter = ToolkitFilter.ALL
    }
    fun goBack() {
        when {
            page == PluginPage.ALL -> onNavigationClick()
            amazonFromSources -> navigate(PluginPage.SEARCH)
            else -> navigate(PluginPage.ALL)
        }
    }
    LaunchedEffect(openPlugin) {
        when (openPlugin) {
            imageStudioEntry.focus, meshStudioEntry.focus -> {
                navigate(PluginPage.ALL)
                search = if (openPlugin == imageStudioEntry.focus) imageStudioEntry.title else meshStudioEntry.title
            }
            linkEntry.focus -> {
                navigate(PluginPage.ALL)
                search = linkEntry.title
            }
            tripoEntry.focus -> {
                navigate(PluginPage.ALL)
                search = tripoEntry.title
            }
            batchEntry.focus -> {
                navigate(PluginPage.ALL)
                search = batchEntry.title
            }
            researchEntry.focus -> {
                navigate(PluginPage.ALL)
                search = services.firstOrNull { it.id == ToolPluginId.DEEP_RESEARCH }?.definition?.name ?: researchEntry.title
            }
            "amazon" -> navigate(PluginPage.AMAZON)
            "web-search", "web-crawling" -> {
                navigate(PluginPage.SEARCH)
                webSection = if (openPlugin == "web-crawling") WebSection.CRAWLING else WebSection.OVERVIEW
            }
        }
        if (openPlugin.isNotBlank()) onPluginOpened()
    }
    LaunchedEffect(page, webSection) { scrollState.scrollTo(0) }
    if (addAmazonKey) {
        BackHandler { addAmazonKey = false }
        ToolConnectionEditorScreen(
            viewModel = viewModel,
            onNavigationClick = { addAmazonKey = false },
            onSaveComplete = { addAmazonKey = false },
            probeAfterSave = false,
            startWithAmazon = true
        )
        return
    }
    if (page == PluginPage.ASSIST) {
        if (!features.voiceChatTurnedOff) {
            VirtualAssistPanel(onBack = { navigate(PluginPage.ALL) })
        } else {
            Column(Modifier.padding(20.dp)) {
                Text("Virtual Assistant requires Voice mode.")
                TextButton(onClick = { viewModel.setPluginEnabled(ToolPluginId.VOICE_CHAT, true) }) { Text("Enable Voice mode") }
                TextButton(onClick = { navigate(PluginPage.ALL) }) { Text("Back") }
            }
        }
        return
    }
    BackHandler(enabled = page != PluginPage.ALL) { goBack() }
    fun serviceEnabled(service: ToolServiceItem): Boolean {
        if (service.id == batchEntry.key) return features.openRouterBatchProcessing
        return (service.id != ToolPluginId.LOCAL_MEMORY || vault.enabled) &&
            features.isToolPluginEnabled(service.id) &&
            (service.integrated || service.packages.any { installations[it.id]?.enabled == true } || service.connections.any { features.isToolPluginEnabled(ToolPluginId.connection(it.connectionUid)) })
    }
    fun connectionReady(connection: ToolConnection): Boolean = !connection.endpointUrl.isNullOrBlank() &&
        (connection.authType == ToolConnectionAuthType.NONE || connection.secretRef != null)
    fun startOAuth(connection: ToolConnection) {
        val needsPermission = connection.endpointUrl?.let(::requiresLocalNetworkAccess) == true
        if (needsPermission &&
            Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingOAuthConnection = connection
            localNetworkPermissionLauncher.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
        } else {
            viewModel.startOAuth(connection.connectionUid)
        }
    }

    val savedPermissions by viewModel.permissionAudit.collectAsStateWithLifecycle()
    LaunchedEffect(showAccessAudit) { if (showAccessAudit) viewModel.refreshPermissionAudit() }
    if (showAccessAudit) {
        AlertDialog(
            onDismissRequest = { showAccessAudit = false },
            title = { Text(stringResource(dev.chungjungsoo.gptmobile.R.string.permission_audit_title)) },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { Text(stringResource(dev.chungjungsoo.gptmobile.R.string.permission_audit_help)) }
                    item { Text(stringResource(R.string.ui_v2_saved_permission_grants), style = MaterialTheme.typography.titleSmall) }
                    if (savedPermissions.isEmpty()) item { Text(stringResource(R.string.ui_v2_no_saved_permission_grants)) }
                    savedPermissions.forEach { (key, label, freeModel) ->
                        item(key = "grant:$freeModel:$key") {
                            Column {
                                Text(dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(label), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { viewModel.revokeAuditedGrant(key, freeModel) }) { Text(stringResource(R.string.ui_v2_revoke_grant)) }
                            }
                        }
                    }
                    uiState.connections.forEach { connection ->
                        item(key = connection.connectionUid) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(connection.name, style = MaterialTheme.typography.titleSmall)
                                Text("Connection policy: ${connection.toolPolicy}", style = MaterialTheme.typography.bodySmall)
                                Text("Execution: ${if (connection.type == ToolConnectionType.MCP) "connected MCP server" else "Android adapter with provider network access"}", style = MaterialTheme.typography.bodySmall)
                                Text("Service access: ${if (features.isToolPluginEnabled(ToolPluginId.connection(connection.connectionUid))) "Enabled" else "Disabled"}")
                                TextButton(onClick = {
                                    permissionsConnection = connection
                                    showAccessAudit = false
                                }) { Text("Review policy and revoke grants") }
                            }
                        }
                    }
                    item {
                        Text("Per-profile restrictions", style = MaterialTheme.typography.titleSmall)
                        Text("These saved restrictions cannot override a globally disabled service.", style = MaterialTheme.typography.bodySmall)
                        features.profileBehavior.forEach { (uid, policy) ->
                            policy.toolPluginStates.forEach { (id, enabled) ->
                                Text("Profile $uid · $id · ${if (enabled && features.isToolPluginEnabled(id)) "Allowed by saved switches" else "Restricted"}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAccessAudit = false }) { Text(stringResource(dev.chungjungsoo.gptmobile.R.string.close)) } }
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            ToolConnectionsTopBar(
                scrollBehavior = scrollBehavior,
                onAddClick = onAddConnectionClick,
                onMarketplaceClick = onMarketplaceClick,
                pageTitle = page.title,
                onNavigationClick = ::goBack
            )
        }
    ) { innerPadding ->
        Column(
            Modifier.padding(innerPadding).verticalScroll(scrollState).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (page == PluginPage.SEARCH) {
                WebSearchPage(
                    features = features,
                    viewModel = viewModel,
                    test = uiState.connectionHealth[ToolPluginId.WEB_SEARCH],
                    section = webSection,
                    onSection = { webSection = it },
                    onConfigure = { pluginSettings = it },
                    onAmazon = { navigate(PluginPage.AMAZON) },
                    onCatalog = onWebCatalogClick
                )
                if (webSection != WebSection.SOURCES) {
                    Spacer(Modifier.height(24.dp))
                    return@Column
                }
            }
            if (page == PluginPage.AMAZON) {
                AmazonPluginPage(
                    features = features,
                    state = uiState,
                    viewModel = viewModel,
                    onConfigure = { pluginSettings = it },
                    onAddKey = { addAmazonKey = true },
                    onAddMcp = { amazonMcpSetup = true }
                )
            } else {
                ToolkitControls(search, { search = it }, toolkitFilter, { toolkitFilter = it }, toolkitSort, { toolkitSort = it })
            }
            dev.chungjungsoo.gptmobile.presentation.common.DetailsSection(stringResource(R.string.audit_connections_permissions)) {
                TextButton(onClick = { showAccessAudit = true }) { Text(stringResource(R.string.permission_audit_title)) }
                TextButton(onClick = onAddConnectionClick) { Text(stringResource(R.string.audit_add_connection)) }
                if (toolkitFilter != ToolkitFilter.PLUGINS) {
                    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Remote MCP", style = MaterialTheme.typography.titleSmall)
                                Text("Allow connected server tools", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = features.remoteMcpConnections, onCheckedChange = viewModel::setRemoteMcpEnabled)
                        }
                    }
                    TextButton(onClick = { pairingLink = "" }) { Text(stringResource(R.string.pair_server_title)) }
                }
            }
            val engineAvailable = dev.chungjungsoo.gptmobile.presentation.ui.localmodel.rememberLocalEngineAvailable()
            val workspacePlugins = if (page == PluginPage.ALL) {
                sortedWorkspacePlugins(features, engineAvailable, search, toolkitFilter, toolkitSort)
            } else {
                emptyList()
            }
            if (workspacePlugins.isNotEmpty()) {
                StudioHeading("Connection & intelligence")
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column {
                        workspacePlugins.forEach { plugin ->
                            val title = plugin.title
                            val enabled = plugin.enabled(features)
                            val change: (Boolean) -> Unit = when (plugin) {
                                WorkspacePlugin.GATEWAY -> preferences::updateGatewayPlugin
                                WorkspacePlugin.LOCAL -> preferences::updateLocalPlugin
                                WorkspacePlugin.ULTRA -> preferences::setUltraIntelligenceEnabled
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    when (plugin) {
                                        WorkspacePlugin.GATEWAY -> Icons.Rounded.Hub
                                        WorkspacePlugin.LOCAL -> Icons.Rounded.Memory
                                        WorkspacePlugin.ULTRA -> Icons.Rounded.AutoAwesome
                                    },
                                    null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(title, style = MaterialTheme.typography.titleMedium)
                                    if (plugin == WorkspacePlugin.LOCAL) PluginStage("BETA")
                                    StudioHint(
                                        when (plugin) {
                                            WorkspacePlugin.GATEWAY -> "Connect a Windows PC"
                                            WorkspacePlugin.LOCAL -> if (engineAvailable) "Run models on this device" else "Requires Local AI Engine"
                                            WorkspacePlugin.ULTRA -> "Multi-agent intelligence"
                                        }
                                    )
                                }
                                Switch(checked = enabled, onCheckedChange = change, modifier = Modifier.semantics { contentDescription = title })
                            }
                            if (plugin == WorkspacePlugin.LOCAL && enabled && !engineAvailable) {
                                TextButton(onClick = onMarketplaceClick) { Text("Get Local AI Engine") }
                            }
                        }
                    }
                }
            }
            val matched = sortedToolServices(services, search, toolkitFilter, toolkitSort, ::serviceEnabled) { it.requiredFields(installations).isNotEmpty() }
            val studioMatches = studioPlugins(studios, search, toolkitFilter)
            val showLink = linkMatches(studios, search, toolkitFilter)
            val showAssistant = matchesAssistSearch(search) && toolkitFilter != ToolkitFilter.MCP && (toolkitFilter != ToolkitFilter.ENABLED || assistOptions.enabled)
            if (page == PluginPage.ALL) {
                StudioPluginGroup(
                    studios,
                    studioMatches,
                    showLink = showLink,
                    showTripo = matched.any { it.id == ToolPluginId.TRIPO },
                    tripoEnabled = features.isToolPluginEnabled(ToolPluginId.TRIPO),
                    onTripo = { viewModel.setPluginEnabled(ToolPluginId.TRIPO, it) },
                    onConfigureTripo = { pluginSettings = ToolPluginId.TRIPO },
                    onOpen = { studioEditor = it }
                )
                val searchItems = matched.filter { it.pluginPage() == PluginPage.SEARCH }
                if (searchItems.isNotEmpty()) {
                    val detail = if (features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS)) "${searchItems.count(::serviceEnabled)} enabled · Engines, pages and crawlers" else "Paused · Manage sources"
                    PluginPageEntry(PluginPage.SEARCH, detail) { navigate(PluginPage.SEARCH) }
                }
                if (matched.any { it.pluginPage() == PluginPage.AMAZON }) {
                    val method = when {
                        !features.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS) -> "Off"
                        features.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH) -> "Connected providers"
                        else -> "Free public search"
                    }
                    PluginPageEntry(PluginPage.AMAZON, "$method · Products and price history") { navigate(PluginPage.AMAZON) }
                }
                if (showAssistant) {
                    val status = if (assistOptions.enabled) "On" else "Off"
                    PluginPageEntry(PluginPage.ASSIST, "$status · Home highlights, updates and reminders") { navigate(PluginPage.ASSIST) }
                }
            }
            val visible = matched.filter { it.visibleOn(page) && it.id != ToolPluginId.TRIPO }
                .filterNot { page == PluginPage.SEARCH && it.id in setOf(ToolPluginId.WEB_SEARCH, ToolPluginId.READ_URL, ToolPluginId.CRAWLERS) && it.connections.isEmpty() && it.packages.isEmpty() }
                .filterNot { page == PluginPage.AMAZON && it.integrated && it.connections.isEmpty() && it.packages.isEmpty() }
            if (page != PluginPage.AMAZON &&
                search.isNotBlank() &&
                (if (page == PluginPage.ALL) workspacePlugins.isEmpty() && matched.isEmpty() && studioMatches.isEmpty() && !showLink && !showAssistant else visible.isEmpty())
            ) {
                Text("No services match your selection.", style = MaterialTheme.typography.bodyMedium)
            }
            visible.forEach { service ->
                key(service.id) {
                    val required = service.requiredFields(installations)
                    val webPaused = service.pausedByWebAccess(features)
                    val ready = (service.integrated && service.id !in setOf(ToolPluginId.AMAZON_SEARCH, ToolPluginId.GOOGLE_PLACES)) ||
                        service.connections.any(::connectionReady) ||
                        service.packages.any { installations[it.id]?.ready(it) == true }
                    ToolServiceCard(
                        service,
                        checked = serviceEnabled(service),
                        onCheckedChange = { enabled ->
                            if (service.id == batchEntry.key) {
                                viewModel.updateFeature(AppFeature.OPENROUTER_BATCH, enabled)
                            } else if (service.id == ToolPluginId.LOCAL_MEMORY) {
                                memory.setEnabled(enabled)
                            } else {
                                // A service switch must not re-enable previously blocked connections.
                                viewModel.setPluginEnabled(service.id, enabled)
                            }
                            service.packages.forEach { entry ->
                                if (!enabled || installations[entry.id]?.ready(entry) == true) marketplaceViewModel.setEnabled(entry, enabled)
                            }
                        },
                        status = when {
                            webPaused && service.id == ToolPluginId.DEEP_RESEARCH -> "Paused · Turn on Web Search first"
                            service.hasMcp && !service.hasPlugin && !features.remoteMcpConnections -> stringResource(R.string.audit_paused_globally)
                            !ready -> stringResource(R.string.audit_needs_setup)
                            !serviceEnabled(service) -> stringResource(R.string.audit_disabled)
                            service.id == batchEntry.key -> "Enabled · Choose an OpenRouter connection in Batch Mode"
                            else -> stringResource(R.string.audit_ready)
                        },
                        required = required,
                        showToggle = service.id != ToolPluginId.AMAZON_SEARCH,
                        toggleEnabled = (ready || serviceEnabled(service)) &&
                            !webPaused &&
                            (page != PluginPage.AMAZON || features.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH))
                    ) {
                        if (webPaused && service.id == ToolPluginId.DEEP_RESEARCH && page == PluginPage.ALL) {
                            TextButton(onClick = { navigate(PluginPage.SEARCH) }) { Text("Web Search settings") }
                        }
                        if (service.integrated) {
                            val destination = pluginSettingsDestination(service.definition)
                            OutlinedButton(enabled = destination != PluginSettingsDestination.BATCH || features.openRouterBatchProcessing, onClick = {
                                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("PluginSettings", "route · plugin=${service.id} · destination=$destination")
                                when (destination) {
                                    PluginSettingsDestination.HEALTH -> context.startActivity(Intent(context, dev.chungjungsoo.gptmobile.presentation.ui.health.HealthConnectActivity::class.java))
                                    PluginSettingsDestination.MEMORY -> memorySettingsOpen = true
                                    PluginSettingsDestination.BATCH -> onOpenBatch()
                                    else -> pluginSettings = service.id
                                }
                            }) {
                                Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp))
                                Text(if (destination == PluginSettingsDestination.BATCH) "Open Batch Mode" else "Configure", Modifier.padding(start = 8.dp))
                            }
                        }
                        service.packages.forEach { entry ->
                            installations[entry.id]?.let { installation ->
                                dev.chungjungsoo.gptmobile.presentation.ui.mcp.NativePluginSettings(entry, installation, marketplaceViewModel, busy = entry.id in marketplaceState.removingIds)
                                TextButton(onClick = { marketplaceViewModel.requestUninstall(entry) }) { Text("Uninstall", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                        service.connections.forEach { connection ->
                            val amazonPaused = page == PluginPage.AMAZON && !features.isToolPluginEnabled(service.id)
                            CollapsibleToolConnectionCard(
                                connection = connection,
                                onEditClick = { onEditConnectionClick(connection.connectionUid) },
                                onRuntimeSettings = { pluginSettings = ToolPluginId.connection(connection.connectionUid) },
                                onPermissionsClick = { permissionsConnection = connection },
                                onBrowseClick = { browsingConnectionUid = connection.connectionUid },
                                onOAuthClick = { startOAuth(connection) },
                                onDeleteClick = { deletingConnection = connection },
                                gitHubAccount = uiState.gitHubAccounts[connection.connectionUid],
                                onDisconnectGitHub = { viewModel.disconnectGitHub(connection.connectionUid) },
                                health = uiState.connectionHealth[connection.connectionUid],
                                onRefreshHealth = {
                                    if (connection.type == ToolConnectionType.AMAZON_SERPAPI) {
                                        viewModel.testAmazonConnection(connection)
                                    } else {
                                        viewModel.probeConnections(listOf(connection), force = true)
                                    }
                                },
                                globallyPaused = amazonPaused || (connection.type == ToolConnectionType.MCP && !features.remoteMcpConnections),
                                enabled = if (amazonPaused) null else features.isToolPluginEnabled(ToolPluginId.connection(connection.connectionUid)),
                                onEnabledChange = { viewModel.setPluginEnabled(ToolPluginId.connection(connection.connectionUid), it) }
                            )
                        }
                    }
                }
            }
            marketplaceState.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(24.dp))
        }
    }
    dev.chungjungsoo.gptmobile.presentation.ui.mcp.NativePluginUninstallDialog(marketplaceViewModel)

    pluginSettings?.let { pluginId ->
        val plugin = services.firstOrNull { it.id == pluginId }?.definition
            ?: uiState.connections.firstOrNull { ToolPluginId.connection(it.connectionUid) == pluginId }?.let {
                dev.chungjungsoo.gptmobile.data.model.ToolServiceDefinition(pluginId, it.name, "", "connection", supportsGenericSettings = true)
            }
        if (pluginSettingsDestination(plugin) == PluginSettingsDestination.TRIPO) {
            dev.chungjungsoo.gptmobile.presentation.ui.mesh.TripoPluginSettings(
                enabled = features.isToolPluginEnabled(ToolPluginId.TRIPO),
                onEnabled = { viewModel.setPluginEnabled(ToolPluginId.TRIPO, it) },
                onDismiss = { pluginSettings = null }
            )
        } else if (pluginSettingsDestination(plugin) == PluginSettingsDestination.DEEP_RESEARCH) {
            DeepResearchSettingsScreen(
                onClose = { pluginSettings = null },
                onOpenResearch = {
                    pluginSettings = null
                    onOpenResearch(null)
                },
                onContinueResearch = { report ->
                    pluginSettings = null
                    onOpenResearch(report.id)
                }
            )
        } else if (pluginSettingsDestination(plugin) == PluginSettingsDestination.VOICE) {
            AlertDialog(
                onDismissRequest = { pluginSettings = null },
                title = { Text("Voice Chat") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable Voice Chat", Modifier.weight(1f))
                            Switch(
                                checked = features.isToolPluginEnabled(ToolPluginId.VOICE_CHAT),
                                onCheckedChange = { viewModel.setPluginEnabled(ToolPluginId.VOICE_CHAT, it) }
                            )
                        }
                        Text("Open Voice Chat beside New Chat and choose an AI profile. Microphone, speaker and interruption controls are available during the conversation.")
                        Text("Choose English or multilingual speech. Setup shows the exact voice packs and download size before you continue. Audio stops when you leave the screen or background the app. Your selected AI profile receives the transcript.")
                    }
                },
                confirmButton = { TextButton(onClick = { pluginSettings = null }) { Text("Close") } }
            )
        } else if (plugin == null || pluginSettingsDestination(plugin) == PluginSettingsDestination.UNAVAILABLE) {
            AlertDialog(
                onDismissRequest = { pluginSettings = null },
                title = { Text("Settings unavailable") },
                text = { Text("This plugin is no longer available or has no settings handler.") },
                confirmButton = { TextButton(onClick = { pluginSettings = null }) { Text("Close") } }
            )
        } else {
            val retrievalProfiles = if (plugin.id in setOf(ToolPluginId.WEB_SEARCH, ToolPluginId.CRAWLERS, ToolPluginId.READ_URL, ToolPluginId.READ_FILES)) {
                viewModel.retrievalProfiles.collectAsStateWithLifecycle().value
            } else {
                emptyList()
            }
            PluginConfigurationDialog(
                plugin.id,
                plugin.displayName,
                features,
                viewModel::updateFeature,
                onSave = { viewModel.configurePlugin(plugin.id, it) },
                onConnection = {
                    pluginSettings = null
                    val connection = uiState.connections.firstOrNull { ToolPluginId.connection(it.connectionUid) == plugin.id }
                    if (connection != null) onEditConnectionClick(connection.connectionUid) else connectionManagerPlugin = plugin.id
                },
                onDismiss = { pluginSettings = null },
                onRevokePermissions = { viewModel.revokePluginGrants(plugin.id) },
                profiles = retrievalProfiles,
                isAmazon = plugin.id == ToolPluginId.AMAZON_SEARCH || uiState.connections.any { ToolPluginId.connection(it.connectionUid) == plugin.id && it.type == ToolConnectionType.AMAZON_SERPAPI }
            )
        }
    }

    connectionManagerPlugin?.let { pluginId ->
        val plugin = services.firstOrNull { it.id == pluginId }?.definition ?: return@let
        val connections = ToolServiceCatalog.connectionsForPlugin(plugin.id, uiState.connections)
        val packages = services.firstOrNull { it.id == plugin.id }?.packages.orEmpty()
        AlertDialog(
            onDismissRequest = { connectionManagerPlugin = null },
            title = { Text("${plugin.displayName} connections") },
            text = {
                Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (connections.isEmpty() && packages.isEmpty()) {
                        Text("No connections configured for ${plugin.displayName}.")
                    }
                    if (plugin.id == ToolPluginId.AIRBNB || plugin.id == ToolPluginId.NEWS) {
                        Text("The built-in plugin works without a connection. Remote MCP providers are optional.", style = MaterialTheme.typography.bodySmall)
                    }
                    packages.forEach { entry ->
                        installations[entry.id]?.let { installation ->
                            dev.chungjungsoo.gptmobile.presentation.ui.mcp.NativePluginSettings(entry, installation, marketplaceViewModel, busy = entry.id in marketplaceState.removingIds)
                        }
                    }
                    connections.forEach { connection ->
                        OutlinedButton(onClick = {
                            connectionManagerPlugin = null
                            onEditConnectionClick(connection.connectionUid)
                        }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(connection.name)
                                Text("${connection.alias} · ${if (connection.type == ToolConnectionType.MCP) "Remote MCP" else "In-app provider"}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    TextButton(onClick = {
                        connectionManagerPlugin = null
                        onAddConnectionClick()
                    }) { Text("Add connection") }
                    TextButton(onClick = {
                        connectionManagerPlugin = null
                        onMarketplaceClick()
                    }) { Text("Find providers in Marketplace") }
                }
            },
            confirmButton = {
                TextButton(onClick = { connectionManagerPlugin = null }) { Text(stringResource(R.string.close)) }
            }
        )
    }

    deletingConnection?.let { connection ->
        val deleteDescription = stringResource(R.string.delete_named_connection, connection.name)
        AlertDialog(
            title = { Text(stringResource(R.string.delete_tool_connection)) },
            text = { Text(stringResource(R.string.delete_tool_connection_confirmation, connection.name)) },
            onDismissRequest = { deletingConnection = null },
            confirmButton = {
                TextButton(
                    modifier = Modifier.semantics { contentDescription = deleteDescription },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        viewModel.deleteConnection(connection.connectionUid)
                        deletingConnection = null
                    }
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingConnection = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    uiState.errorMessage?.let { message ->
        AlertDialog(
            title = { Text(stringResource(R.string.error)) },
            text = { Text(message) },
            onDismissRequest = viewModel::clearError,
            confirmButton = {
                TextButton(onClick = viewModel::clearError) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }
}

@Composable
private fun ToolProviderIcon(type: String, modifier: Modifier = Modifier) {
    val icon = when (type) {
        ToolConnectionType.MCP -> Icons.Rounded.Hub
        ToolConnectionType.FIRECRAWL -> Icons.Rounded.Language
        ToolConnectionType.PERPLEXITY -> Icons.Rounded.Search
        ToolConnectionType.EXA -> Icons.Rounded.Search
        ToolConnectionType.BRAVE -> Icons.Rounded.Search
        ToolConnectionType.GITHUB -> dev.chungjungsoo.gptmobile.presentation.ui.home.conversationTypeIcon(dev.chungjungsoo.gptmobile.data.model.NewChatType.GITHUB)
        ToolConnectionType.AMAZON_SERPAPI -> Icons.Rounded.Storefront
        else -> Icons.Rounded.Cable
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
    ) {
        if (type == ToolConnectionType.AMAZON_SERPAPI) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(R.drawable.mcp_brand_amazon),
                contentDescription = "Amazon Search",
                modifier = Modifier.padding(6.dp).size(20.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = providerLabel(type),
                modifier = Modifier.padding(6.dp).size(20.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollapsibleToolConnectionCard(
    connection: ToolConnection,
    onEditClick: () -> Unit,
    onRuntimeSettings: () -> Unit = {},
    onPermissionsClick: () -> Unit,
    onBrowseClick: () -> Unit,
    showBrowseAction: Boolean = true,
    onOAuthClick: () -> Unit,
    onDeleteClick: () -> Unit,
    health: ToolConnectionHealth?,
    onRefreshHealth: () -> Unit,
    globallyPaused: Boolean = false,
    enabled: Boolean? = null,
    onEnabledChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    gitHubAccount: dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.Account? = null,
    onDisconnectGitHub: () -> Unit = {}
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(connection.connectionUid) { mutableStateOf(false) }
    val missingCredential = connection.authType != ToolConnectionAuthType.NONE && connection.secretRef == null
    val missingEndpoint = connection.endpointUrl.isNullOrBlank()
    val credentialStatus = when {
        connection.authType == ToolConnectionAuthType.NONE -> "No API key required"
        missingCredential && connection.authType == ToolConnectionAuthType.OAUTH -> "Sign in required"
        missingCredential -> "API key required"
        else -> "Credentials saved"
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { expanded = !expanded }) {
                    Text(connection.name, style = MaterialTheme.typography.titleSmall)
                    Text(if (connection.type == ToolConnectionType.MCP) "Remote MCP · ${connection.alias}" else "In-app provider · ${connection.alias}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                enabled?.let { Switch(checked = it, onCheckedChange = onEnabledChange, enabled = it || (!missingCredential && !missingEndpoint)) }
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.KeyboardArrowDown, if (expanded) "Collapse connection" else "Expand connection", Modifier.rotate(if (expanded) 180f else 0f))
                }
            }
            Text(if (missingEndpoint) "Endpoint required · $credentialStatus" else credentialStatus, color = if (missingCredential || missingEndpoint) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (globallyPaused) {
                Text(stringResource(R.string.audit_paused_globally), color = MaterialTheme.colorScheme.error)
            } else if (connection.type == ToolConnectionType.MCP || health != null) {
                ConnectionHealthLine(health)
            }
            gitHubAccount?.let { account ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val avatar = account.avatarUrl?.takeIf { value ->
                        runCatching {
                            val uri = java.net.URI(value)
                            uri.scheme == "https" && uri.host == "avatars.githubusercontent.com" && uri.userInfo == null && uri.port == -1
                        }.getOrDefault(false)
                    }
                    if (avatar != null) GitHubAccountAvatar(avatar, Modifier.size(32.dp).clip(androidx.compose.foundation.shape.CircleShape))
                    Text("@${account.login}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            AnimatedVisibility(expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    dev.chungjungsoo.gptmobile.presentation.ui.setting.toolstatistics.ToolStatisticsPanel(ToolPluginId.connection(connection.connectionUid), connection.name, !globallyPaused && enabled != false)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onEditClick) {
                            Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp))
                            Text("Setup", Modifier.padding(start = 6.dp))
                        }
                        OutlinedButton(onClick = onRuntimeSettings) {
                            Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp))
                            Text("Execution", Modifier.padding(start = 6.dp))
                        }
                        OutlinedButton(onClick = onPermissionsClick) { Text("Permissions") }
                        if (connection.type == ToolConnectionType.MCP && showBrowseAction) OutlinedButton(onClick = onBrowseClick) { Text("Resources & prompts") }
                        if (connection.type == ToolConnectionType.GITHUB && showBrowseAction) OutlinedButton(onClick = onBrowseClick) { Text("Workspace") }
                        if (connection.authType == ToolConnectionAuthType.OAUTH) {
                            OutlinedButton(onClick = onOAuthClick) {
                                Text(
                                    if (missingCredential && connection.type == ToolConnectionType.GITHUB) {
                                        "Sign in with GitHub"
                                    } else if (missingCredential) {
                                        "Sign in"
                                    } else {
                                        "Reconnect"
                                    }
                                )
                            }
                        }
                        if (connection.type == ToolConnectionType.GITHUB && !missingCredential) OutlinedButton(onClick = onDisconnectGitHub) { Text("Disconnect GitHub") }
                    }
                    connection.endpointUrl?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (connection.type in setOf(ToolConnectionType.MCP, ToolConnectionType.AMAZON_SERPAPI, ToolConnectionType.BRAVE, ToolConnectionType.EXA, ToolConnectionType.FIRECRAWL, ToolConnectionType.PERPLEXITY)) {
                        TextButton(onClick = onRefreshHealth, enabled = !globallyPaused && enabled != false && health?.status != ToolConnectionHealthStatus.CHECKING && !missingCredential && !missingEndpoint) {
                            Text(
                                if (connection.type == ToolConnectionType.AMAZON_SERPAPI) {
                                    "Test Amazon Search · 1 request"
                                } else if (connection.type != ToolConnectionType.MCP) {
                                    "Test search · 1 request"
                                } else {
                                    "Check connection"
                                }
                            )
                        }
                    }
                    TextButton(onClick = onDeleteClick) {
                        Icon(Icons.Rounded.Delete, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        Text("Remove connection", Modifier.padding(start = 6.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionHealthLine(health: ToolConnectionHealth?) {
    val status = health?.status
    val dotColor = when (status) {
        ToolConnectionHealthStatus.ONLINE -> MaterialTheme.colorScheme.primary
        ToolConnectionHealthStatus.LIMITED -> MaterialTheme.colorScheme.secondary
        ToolConnectionHealthStatus.OFFLINE -> MaterialTheme.colorScheme.error
        ToolConnectionHealthStatus.CHECKING -> MaterialTheme.colorScheme.tertiary
        null -> MaterialTheme.colorScheme.outline
    }
    val label = when (status) {
        ToolConnectionHealthStatus.ONLINE -> "Online"
        ToolConnectionHealthStatus.LIMITED -> "Limited"
        ToolConnectionHealthStatus.OFFLINE -> "Disconnected"
        ToolConnectionHealthStatus.CHECKING -> "Checking"
        null -> "Not checked"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(9.dp).background(dotColor, CircleShape))
        Text(
            text = buildString {
                append(label)
                health?.toolCount?.let { append(" • $it tools") }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolConnectionEditorScreen(
    modifier: Modifier = Modifier,
    connectionUid: String? = null,
    viewModel: ToolConnectionsViewModel = hiltViewModel(),
    onNavigationClick: () -> Unit,
    onSaveComplete: () -> Unit,
    probeAfterSave: Boolean = true,
    startWithAmazon: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val connection = connectionUid?.let { uid -> uiState.connections.firstOrNull { it.connectionUid == uid } }
    val isEditing = connectionUid != null
    val scrollState = rememberScrollState()
    val scrollBehavior = pinnedExitUntilCollapsedScrollBehavior(
        canScroll = { scrollState.canScrollForward || scrollState.canScrollBackward }
    )

    val editingFlow = connection?.let(ToolConnectionSetupFlow::editing)

    if (isEditing && editingFlow == null) {
        Scaffold(
            modifier = modifier,
            topBar = {
                ToolConnectionEditorTopBar(
                    title = stringResource(R.string.edit_tool_connection),
                    scrollBehavior = scrollBehavior,
                    actionLabel = null,
                    isActionEnabled = false,
                    onNavigationClick = onNavigationClick,
                    onActionClick = {}
                )
            }
        ) { innerPadding ->
            Text(
                modifier = Modifier
                    .padding(innerPadding)
                    .padding(24.dp),
                text = stringResource(R.string.tool_connection_not_found)
            )
        }
        return
    }

    val amazonProvider = if (startWithAmazon && !isEditing) ToolConnectionsViewModel.providers.single { it.type == ToolConnectionType.AMAZON_SERPAPI } else null
    var setupFlow by remember(connection?.connectionUid) {
        mutableStateOf(
            editingFlow ?: amazonProvider?.let {
                ToolConnectionSetupFlow(ToolConnectionSetupStep.DETAILS, ToolConnectionSetupPath.WEB_SEARCH, it)
            } ?: ToolConnectionSetupFlow()
        )
    }
    val title = stringResource(
        when {
            isEditing -> R.string.edit_tool_connection
            setupFlow.step == ToolConnectionSetupStep.CONNECTION_TYPE -> R.string.choose_connection_type
            setupFlow.step == ToolConnectionSetupStep.WEB_SEARCH_PROVIDER -> R.string.choose_search_provider
            setupFlow.step == ToolConnectionSetupStep.AUTHENTICATION -> R.string.authentication
            else -> R.string.connection_details
        }
    )
    var name by remember(connection?.connectionUid) { mutableStateOf(connection?.name ?: amazonProvider?.label.orEmpty()) }
    var alias by remember(connection?.connectionUid) { mutableStateOf(connection?.alias ?: if (amazonProvider != null) "amazon_serpapi" else "") }
    var endpoint by remember(connection?.connectionUid) { mutableStateOf(connection?.endpointUrl.orEmpty()) }
    var authType by remember(connection?.connectionUid) { mutableStateOf(connection?.authType ?: amazonProvider?.authType ?: ToolConnectionAuthType.NONE) }
    var credential by remember(connection?.connectionUid) { mutableStateOf("") }
    var oauthClientId by remember(connection?.connectionUid) { mutableStateOf(connection?.oauthClientId ?: dev.chungjungsoo.gptmobile.BuildConfig.GITHUB_OAUTH_CLIENT_ID) }
    var allowCleartext by remember(connection?.connectionUid) { mutableStateOf(connection?.allowCleartext == true) }
    var clearCredential by remember(connection?.connectionUid) { mutableStateOf(false) }
    val provider = setupFlow.provider
    val normalizedAlias = ToolConnectionsViewModel.normalizeAlias(alias)
    val isMcp = setupFlow.path == ToolConnectionSetupPath.MCP_SERVER
    val actualEndpoint = if (isMcp) endpoint else provider?.endpointUrl.orEmpty()
    val isEndpointValid = !isMcp || ToolConnectionsViewModel.isValidMcpEndpoint(actualEndpoint, allowCleartext)
    val detailsValid =
        name.isNotBlank() &&
            ToolConnectionsViewModel.isValidAlias(normalizedAlias) &&
            isEndpointValid
    val hasExistingCredential = connection?.secretRef != null
    val canPreserveCredential = connection?.let {
        hasExistingCredential &&
            it.type == provider?.type &&
            it.endpointUrl == actualEndpoint &&
            it.authType == authType
    } == true
    val credentialState = credentialEditState(
        hasExistingCredential = hasExistingCredential,
        canPreserveCredential = canPreserveCredential,
        credential = credential,
        clearCredential = clearCredential
    )
    val credentialValid = when {
        provider == null -> false
        provider.type == ToolConnectionType.GITHUB && authType == ToolConnectionAuthType.OAUTH -> dev.chungjungsoo.gptmobile.data.github.GitHubDeviceAuthClient.validClientId(oauthClientId.trim())
        !isMcp -> credentialState != CredentialEditState.MISSING
        authType == ToolConnectionAuthType.BEARER -> credentialState != CredentialEditState.MISSING
        else -> true
    }
    val isActionEnabled = when (setupFlow.step) {
        ToolConnectionSetupStep.CONNECTION_TYPE -> false
        ToolConnectionSetupStep.WEB_SEARCH_PROVIDER -> setupFlow.canContinue
        ToolConnectionSetupStep.DETAILS -> detailsValid && (!setupFlow.isSaveStep || credentialValid)
        ToolConnectionSetupStep.AUTHENTICATION -> detailsValid && credentialValid
    }
    val actionLabel = when {
        setupFlow.step == ToolConnectionSetupStep.CONNECTION_TYPE -> null
        setupFlow.isSaveStep -> stringResource(R.string.save)
        else -> stringResource(R.string.next)
    }
    val hasPreviousStep = setupFlow.step == ToolConnectionSetupStep.AUTHENTICATION ||
        (!isEditing && amazonProvider == null && setupFlow.step != ToolConnectionSetupStep.CONNECTION_TYPE)
    val backFade = dev.chungjungsoo.gptmobile.presentation.common.rememberBackFade()
    val navigateBack: () -> Unit = {
        if (hasPreviousStep) {
            backFade.fade { setupFlow = setupFlow.back() }
        } else {
            onNavigationClick()
        }
    }
    BackHandler(enabled = hasPreviousStep, onBack = navigateBack)
    val save = {
        provider?.let { selectedProvider ->
            viewModel.saveConnection(
                connection,
                selectedProvider,
                name,
                alias,
                actualEndpoint,
                authType,
                credential,
                oauthClientId,
                allowCleartext,
                clearCredential,
                onSaveComplete,
                probeAfterSave = probeAfterSave
            )
        }
    }

    Scaffold(
        modifier = modifier.then(backFade.modifier),
        topBar = {
            ToolConnectionEditorTopBar(
                title = title,
                scrollBehavior = scrollBehavior,
                actionLabel = actionLabel,
                isActionEnabled = isActionEnabled,
                onNavigationClick = navigateBack,
                onActionClick = {
                    if (setupFlow.isSaveStep) {
                        save()
                    } else {
                        setupFlow = setupFlow.next()
                    }
                }
            )
        }
    ) { innerPadding ->
        ToolConnectionStepContent(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .imePadding()
                .padding(horizontal = 24.dp),
            setupFlow = setupFlow,
            connection = connection,
            provider = provider,
            name = name,
            alias = alias,
            endpoint = actualEndpoint,
            authType = authType,
            credential = credential,
            oauthClientId = oauthClientId,
            allowCleartext = allowCleartext,
            clearCredential = clearCredential,
            isMcp = isMcp,
            isEndpointValid = isEndpointValid,
            onPathSelected = { path ->
                val previousPath = setupFlow.path
                setupFlow = setupFlow.selectPath(path).next()
                if (previousPath != null && previousPath != path) {
                    name = ""
                    alias = ""
                    endpoint = ""
                    credential = ""
                    oauthClientId = ""
                    allowCleartext = false
                    clearCredential = false
                }
                if (path == ToolConnectionSetupPath.MCP_SERVER) {
                    if (name.isBlank()) name = "MCP Server"
                    if (alias.isBlank()) alias = "mcp_server"
                    if (previousPath != path) {
                        authType = connection?.authType ?: ToolConnectionAuthType.NONE
                    }
                }
            },
            onProviderSelected = { option ->
                val previousProvider = setupFlow.provider
                setupFlow = setupFlow.selectWebProvider(option)
                if (name.isBlank() || name == previousProvider?.label) name = option.label
                if (alias.isBlank() ||
                    alias == previousProvider?.label?.let(ToolConnectionsViewModel::normalizeAlias)
                ) {
                    alias = ToolConnectionsViewModel.normalizeAlias(option.label)
                }
                if (previousProvider != null && previousProvider.type != option.type) {
                    credential = ""
                    clearCredential = false
                }
                endpoint = option.endpointUrl
                authType = option.authType
            },
            onNameChange = { name = it },
            onAliasChange = { alias = it },
            onEndpointChange = { endpoint = it },
            onAuthTypeChange = { authType = it },
            onCredentialChange = {
                credential = it
                if (it.isNotBlank()) clearCredential = false
            },
            onOAuthClientIdChange = { oauthClientId = it },
            onAllowCleartextChange = { allowCleartext = it },
            onClearCredentialChange = {
                clearCredential = it
                if (it) credential = ""
            }
        )
    }

    uiState.errorMessage?.let { message ->
        AlertDialog(
            title = { Text(stringResource(R.string.error)) },
            text = { Text(message) },
            onDismissRequest = viewModel::clearError,
            confirmButton = {
                TextButton(onClick = viewModel::clearError) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolConnectionsTopBar(
    pageTitle: String,
    scrollBehavior: TopAppBarScrollBehavior,
    onNavigationClick: () -> Unit,
    onMarketplaceClick: () -> Unit,
    onAddClick: () -> Unit
) {
    LargeTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground
        ),
        title = {
            Text(
                modifier = Modifier.padding(4.dp),
                text = pageTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            IconButton(
                modifier = Modifier.padding(4.dp),
                onClick = onNavigationClick
            ) {
                Icon(imageVector = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.go_back))
            }
        },
        actions = {
            IconButton(
                onClick = onMarketplaceClick
            ) {
                Icon(imageVector = Icons.Rounded.Storefront, contentDescription = "MCP Marketplace")
            }
            IconButton(
                onClick = onAddClick
            ) {
                Icon(imageVector = Icons.Rounded.Add, contentDescription = stringResource(R.string.add_tool_connection))
            }
        },
        scrollBehavior = scrollBehavior
    )
}

internal enum class CredentialEditState {
    KEEP,
    REPLACE,
    CLEAR,
    MISSING
}

internal fun credentialEditState(
    hasExistingCredential: Boolean,
    canPreserveCredential: Boolean,
    credential: String,
    clearCredential: Boolean
): CredentialEditState = when {
    clearCredential && hasExistingCredential -> CredentialEditState.CLEAR
    credential.isNotBlank() -> CredentialEditState.REPLACE
    hasExistingCredential && canPreserveCredential -> CredentialEditState.KEEP
    else -> CredentialEditState.MISSING
}

@Composable
private fun ToolConnectionStepContent(
    modifier: Modifier = Modifier,
    setupFlow: ToolConnectionSetupFlow,
    connection: ToolConnection?,
    provider: ToolConnectionProvider?,
    name: String,
    alias: String,
    endpoint: String,
    authType: String,
    credential: String,
    oauthClientId: String,
    allowCleartext: Boolean,
    clearCredential: Boolean,
    isMcp: Boolean,
    isEndpointValid: Boolean,
    onPathSelected: (ToolConnectionSetupPath) -> Unit,
    onProviderSelected: (ToolConnectionProvider) -> Unit,
    onNameChange: (String) -> Unit,
    onAliasChange: (String) -> Unit,
    onEndpointChange: (String) -> Unit,
    onAuthTypeChange: (String) -> Unit,
    onCredentialChange: (String) -> Unit,
    onOAuthClientIdChange: (String) -> Unit,
    onAllowCleartextChange: (Boolean) -> Unit,
    onClearCredentialChange: (Boolean) -> Unit
) {
    Column(modifier) {
        Spacer(modifier = Modifier.height(16.dp))
        when (setupFlow.step) {
            ToolConnectionSetupStep.CONNECTION_TYPE -> {
                Text(
                    text = stringResource(R.string.choose_connection_type_description),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
                DestinationCard(
                    title = "Search, Shopping & GitHub APIs",
                    description = "Connect your own search or GitHub API credential. No custom remote host is needed.",
                    onClick = { onPathSelected(ToolConnectionSetupPath.WEB_SEARCH) }
                )
                Spacer(modifier = Modifier.height(12.dp))
                DestinationCard(
                    title = stringResource(R.string.mcp_server),
                    description = stringResource(R.string.mcp_server_connection_description),
                    onClick = { onPathSelected(ToolConnectionSetupPath.MCP_SERVER) }
                )
            }

            ToolConnectionSetupStep.WEB_SEARCH_PROVIDER -> {
                Text(
                    text = "Choose an integrated API provider.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
                ToolConnectionsViewModel.providers
                    .filterNot { it.type == ToolConnectionType.MCP }
                    .forEach { option ->
                        RadioItem(
                            title = option.label,
                            description = option.endpointUrl,
                            value = option.type,
                            selected = provider?.type == option.type
                        ) {
                            onProviderSelected(option)
                        }
                    }
            }

            ToolConnectionSetupStep.DETAILS -> ConnectionDetailsStep(
                connection = connection,
                provider = provider,
                name = name,
                alias = alias,
                endpoint = endpoint,
                credential = credential,
                authType = authType,
                oauthClientId = oauthClientId,
                onAuthTypeChange = onAuthTypeChange,
                onOAuthClientIdChange = onOAuthClientIdChange,
                allowCleartext = allowCleartext,
                clearCredential = clearCredential,
                isMcp = isMcp,
                isEndpointValid = isEndpointValid,
                onNameChange = onNameChange,
                onAliasChange = onAliasChange,
                onEndpointChange = onEndpointChange,
                onCredentialChange = onCredentialChange,
                onAllowCleartextChange = onAllowCleartextChange,
                onClearCredentialChange = onClearCredentialChange
            )

            ToolConnectionSetupStep.AUTHENTICATION -> AuthenticationStep(
                connection = connection,
                authType = authType,
                credential = credential,
                oauthClientId = oauthClientId,
                clearCredential = clearCredential,
                onAuthTypeChange = onAuthTypeChange,
                onCredentialChange = onCredentialChange,
                onOAuthClientIdChange = onOAuthClientIdChange,
                onClearCredentialChange = onClearCredentialChange
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun ConnectionDetailsStep(
    connection: ToolConnection?,
    provider: ToolConnectionProvider?,
    name: String,
    alias: String,
    endpoint: String,
    credential: String,
    authType: String,
    oauthClientId: String,
    onAuthTypeChange: (String) -> Unit,
    onOAuthClientIdChange: (String) -> Unit,
    allowCleartext: Boolean,
    clearCredential: Boolean,
    isMcp: Boolean,
    isEndpointValid: Boolean,
    onNameChange: (String) -> Unit,
    onAliasChange: (String) -> Unit,
    onEndpointChange: (String) -> Unit,
    onCredentialChange: (String) -> Unit,
    onAllowCleartextChange: (Boolean) -> Unit,
    onClearCredentialChange: (Boolean) -> Unit
) {
    if (provider?.type == ToolConnectionType.GITHUB) {
        GitHubSetupOverview(
            title = "GitHub connection",
            description = "Use a fine-grained token for this repository only. Grant the permissions your tasks need. Replace and revoke tokens with enterprise administration or repository deletion access."
        )
        Spacer(Modifier.height(20.dp))
    }
    val normalizedAlias = ToolConnectionsViewModel.normalizeAlias(alias)
    val isAliasInvalid = alias.isNotBlank() && !ToolConnectionsViewModel.isValidAlias(normalizedAlias)
    val aliasError = stringResource(R.string.stable_alias_error)
    Text(
        text = if (provider?.type == ToolConnectionType.GITHUB) {
            "Tool permissions control which GitHub actions require your approval."
        } else {
            stringResource(
                if (isMcp) R.string.mcp_details_description else R.string.web_search_details_description,
                provider?.label.orEmpty()
            )
        },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 16.dp)
    )
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = name,
        onValueChange = onNameChange,
        label = { Text(stringResource(R.string.name)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
    )
    OutlinedTextField(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .semantics {
                if (isAliasInvalid) error(aliasError)
            },
        value = alias,
        onValueChange = onAliasChange,
        label = { Text(stringResource(R.string.stable_alias)) },
        isError = isAliasInvalid,
        supportingText = {
            Text(if (isAliasInvalid) aliasError else stringResource(R.string.stable_alias_description))
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
    )
    if (isMcp) {
        OutlinedTextField(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            value = endpoint,
            onValueChange = onEndpointChange,
            label = { Text(stringResource(R.string.api_url)) },
            isError = endpoint.isNotBlank() && !isEndpointValid,
            supportingText = if (endpoint.isNotBlank() && !isEndpointValid) {
                { Text(stringResource(R.string.mcp_endpoint_error)) }
            } else {
                null
            },
            singleLine = true
        )
        if (endpoint.startsWith("http://", ignoreCase = true)) {
            LabeledCheckbox(
                checked = allowCleartext,
                label = stringResource(R.string.cleartext_mcp_warning),
                contentDescription = stringResource(R.string.allow_cleartext_mcp_endpoint),
                onCheckedChange = onAllowCleartextChange
            )
        }
    } else {
        Text(
            text = provider?.endpointUrl.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp)
        )
        if (provider?.type == ToolConnectionType.GITHUB) {
            listOf(ToolConnectionAuthType.OAUTH to "Sign in with GitHub", ToolConnectionAuthType.BEARER to "Personal access token").forEach { (value, label) ->
                RadioItem(title = label, description = null, value = value, selected = authType == value) { onAuthTypeChange(value) }
            }
        }
        if (provider?.type == ToolConnectionType.GITHUB && authType == ToolConnectionAuthType.OAUTH) {
            OutlinedTextField(
                value = oauthClientId,
                onValueChange = onOAuthClientIdChange,
                label = { Text("GitHub App client ID") },
                supportingText = { Text("Use the public client ID of a GitHub App with device flow enabled. Save, then select Sign in. A client secret is not needed.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("GitHub limits access to repositories shared with the app. Reconnect if the user token expires or access is revoked.", style = MaterialTheme.typography.bodySmall)
            if (connection?.secretRef != null) {
                LabeledCheckbox(checked = clearCredential, label = stringResource(R.string.clear_saved_credential), contentDescription = stringResource(R.string.clear_saved_credential), onCheckedChange = onClearCredentialChange)
            }
        } else {
            CredentialField(
                connection = connection,
                credential = credential,
                label = stringResource(R.string.api_key),
                clearCredential = clearCredential,
                onCredentialChange = onCredentialChange,
                onClearCredentialChange = onClearCredentialChange
            )
        }
        if (provider?.type == ToolConnectionType.GITHUB) {
            Text("GitHub sign-in and repository operations require an internet connection. Your AI model can run locally; a user-operated gateway is optional.", style = MaterialTheme.typography.bodySmall)
            Text("Normal repository access does not authorize changes to security rules, permissions, secrets or branch protection. Administrative changes require a separate elevated authorization and explicit review.", style = MaterialTheme.typography.bodySmall)
            Text(
                text = "For repository writes, use a credential with Contents: read/write. Creating pull requests also needs Pull requests: read/write. Dispatching or rerunning workflows needs Actions: read/write. A 403 can also come from branch protection, SSO, installation policy, or repository rules.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        if (provider?.type == ToolConnectionType.BRAVE) {
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            Text(
                text = stringResource(R.string.brave_search_setup_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
            TextButton(onClick = { uriHandler.openUri("https://api-dashboard.search.brave.com/app/keys") }) {
                Text(stringResource(R.string.brave_search_get_api_key))
            }
        }
        if (provider?.type == ToolConnectionType.AMAZON_SERPAPI) {
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            Text("Use your own SerpApi API key. Search queries are sent to SerpApi; its account limits and pricing apply. Choose the marketplace in Amazon Search settings after saving.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            TextButton(onClick = { uriHandler.openUri("https://serpapi.com/") }) { Text("Get a SerpApi API key") }
        }
    }
}

@Composable
private fun AuthenticationStep(
    connection: ToolConnection?,
    authType: String,
    credential: String,
    oauthClientId: String,
    clearCredential: Boolean,
    onAuthTypeChange: (String) -> Unit,
    onCredentialChange: (String) -> Unit,
    onOAuthClientIdChange: (String) -> Unit,
    onClearCredentialChange: (Boolean) -> Unit
) {
    val bearerToken = stringResource(R.string.bearer_token)
    Text(
        text = stringResource(R.string.mcp_authentication_description),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 16.dp)
    )
    listOf(
        ToolConnectionAuthType.NONE to stringResource(R.string.public_access),
        ToolConnectionAuthType.BEARER to bearerToken,
        ToolConnectionAuthType.OAUTH to stringResource(R.string.oauth_pkce)
    ).forEach { (value, label) ->
        RadioItem(
            title = label,
            description = null,
            value = value,
            selected = authType == value
        ) {
            onAuthTypeChange(value)
        }
    }
    if (authType == ToolConnectionAuthType.BEARER) {
        CredentialField(
            connection = connection,
            credential = credential,
            label = bearerToken,
            clearCredential = clearCredential,
            onCredentialChange = onCredentialChange,
            onClearCredentialChange = onClearCredentialChange
        )
    }
    if (authType == ToolConnectionAuthType.OAUTH) {
        OutlinedTextField(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            value = oauthClientId,
            onValueChange = onOAuthClientIdChange,
            label = { Text(stringResource(R.string.preregistered_client_id_optional)) },
            supportingText = { Text(stringResource(R.string.dynamic_client_registration_hint)) },
            singleLine = true
        )
        if (connection?.secretRef != null) {
            LabeledCheckbox(
                checked = clearCredential,
                label = stringResource(R.string.clear_saved_credential),
                contentDescription = stringResource(R.string.clear_saved_credential),
                onCheckedChange = onClearCredentialChange
            )
        }
    }
}

@Composable
private fun CredentialField(
    connection: ToolConnection?,
    credential: String,
    label: String,
    clearCredential: Boolean,
    onCredentialChange: (String) -> Unit,
    onClearCredentialChange: (Boolean) -> Unit
) {
    val initialKeys = remember(credential) {
        val parsed = ApiCredentialRotator.parseKeys(credential)
        if (parsed.isEmpty()) listOf("") else parsed
    }
    val credentialKeys = remember { mutableStateListOf<String>().apply { addAll(initialKeys) } }

    fun syncCredential() {
        onCredentialChange(ApiCredentialRotator.formatKeys(credentialKeys.toList()))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
    ) {
        Text(
            text = stringResource(R.string.multi_api_keys_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        credentialKeys.forEachIndexed { index, keyVal ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    modifier = Modifier.weight(1f),
                    value = keyVal,
                    onValueChange = { newVal ->
                        credentialKeys[index] = newVal
                        syncCredential()
                    },
                    label = {
                        Text(
                            if (credentialKeys.size > 1) {
                                stringResource(R.string.api_key_number, index + 1)
                            } else {
                                label
                            }
                        )
                    },
                    supportingText = {
                        Text(
                            if (connection?.secretRef == null) {
                                stringResource(R.string.credential_not_set)
                            } else {
                                stringResource(R.string.blank_key_preserves_credential)
                            }
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    visualTransformation = PasswordVisualTransformation()
                )
                if (credentialKeys.size > 1) {
                    IconButton(
                        onClick = {
                            credentialKeys.removeAt(index)
                            syncCredential()
                        },
                        modifier = Modifier.padding(start = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = stringResource(R.string.remove_api_key),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = {
                    credentialKeys.add("")
                    syncCredential()
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.add_api_key),
                    modifier = Modifier.padding(end = 4.dp)
                )
                Text(stringResource(R.string.add_api_key))
            }
        }
        if (connection?.secretRef != null) {
            LabeledCheckbox(
                checked = clearCredential,
                label = stringResource(R.string.clear_saved_credential),
                contentDescription = stringResource(R.string.clear_saved_credential),
                onCheckedChange = onClearCredentialChange
            )
        }
    }
}

@Composable
private fun LabeledCheckbox(
    checked: Boolean,
    label: String,
    contentDescription: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { this.contentDescription = contentDescription }
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
            .padding(top = 8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(
            modifier = Modifier.padding(top = 12.dp),
            text = label
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolConnectionEditorTopBar(
    title: String,
    scrollBehavior: TopAppBarScrollBehavior,
    actionLabel: String?,
    isActionEnabled: Boolean,
    onNavigationClick: () -> Unit,
    onActionClick: () -> Unit
) {
    LargeTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground
        ),
        title = {
            Text(
                modifier = Modifier.padding(4.dp),
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            IconButton(
                modifier = Modifier.padding(4.dp),
                onClick = onNavigationClick
            ) {
                Icon(imageVector = Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.go_back))
            }
        },
        actions = {
            actionLabel?.let { label ->
                TextButton(
                    modifier = Modifier.semantics { contentDescription = label },
                    enabled = isActionEnabled,
                    onClick = onActionClick
                ) {
                    Text(label)
                }
            }
        },
        scrollBehavior = scrollBehavior
    )
}

private fun providerLabel(type: String): String = ToolConnectionsViewModel.providers.firstOrNull { it.type == type }?.label ?: type
