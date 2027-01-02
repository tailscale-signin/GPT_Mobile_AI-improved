package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Forest
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplacePackage
import dev.chungjungsoo.gptmobile.data.catalog.MarketplacePresentation
import dev.chungjungsoo.gptmobile.data.catalog.MarketplaceRuntime
import dev.chungjungsoo.gptmobile.data.catalog.MarketplaceSection
import dev.chungjungsoo.gptmobile.data.catalog.MarketplaceSort
import dev.chungjungsoo.gptmobile.data.catalog.McpCategory
import dev.chungjungsoo.gptmobile.data.catalog.McpPreset
import dev.chungjungsoo.gptmobile.data.catalog.McpPricingType
import dev.chungjungsoo.gptmobile.data.catalog.browseGroup
import dev.chungjungsoo.gptmobile.data.catalog.builtInPluginId
import dev.chungjungsoo.gptmobile.data.catalog.freeWithoutKey
import dev.chungjungsoo.gptmobile.data.catalog.marketplaceGroups
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.hasPairedAdapter
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog as Dialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.FactVaultViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionHealth
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionHealthStatus
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Public helpers are retained for existing connection/settings consumers.
data class ServiceBrand(
    val iconVector: ImageVector? = null,
    val iconResId: Int? = null,
    val brandColor: Color,
    val containerColor: Color
)

@Composable
fun getServiceBrand(iconName: String, category: McpCategory): ServiceBrand {
    val drawable = McpBrandAssets.drawableFor(iconName) ?: when (iconName) {
        "github" -> R.drawable.ic_github
        "brave" -> R.drawable.ic_brave
        else -> null
    }
    if (drawable != null) return ServiceBrand(iconResId = drawable, brandColor = MaterialTheme.colorScheme.primary, containerColor = MaterialTheme.colorScheme.primaryContainer)
    val icon = when {
        iconName in setOf("location", "refuge", "toronto", "arcgis", "tomtom", "openrouteservice") -> Icons.Rounded.TravelExplore
        iconName in setOf("ambientcg", "model", "polyhaven") -> Icons.Rounded.ViewInAr
        iconName in setOf("art", "palette", "cleveland-art", "nasa-images") -> Icons.Rounded.Palette
        iconName in setOf("book", "wikisource") -> Icons.Rounded.AutoStories
        iconName in setOf("weather", "climate") -> Icons.Rounded.Cloud
        iconName in setOf("canada-data", "ror") -> Icons.Rounded.AccountBalance
        iconName in setOf("usgs", "gbif") -> Icons.Rounded.Forest
        iconName == "schedule" -> Icons.Rounded.Schedule
        iconName == "shopping" -> Icons.Rounded.ShoppingCart
        iconName == "travel" -> Icons.Rounded.TravelExplore
        iconName == "folder" -> Icons.Rounded.Folder
        iconName == "news" -> Icons.Rounded.Newspaper
        iconName == "airbnb" -> Icons.Rounded.Home
        iconName == "health" -> Icons.Rounded.Favorite
        category == McpCategory.SEARCH -> Icons.Rounded.Search
        category == McpCategory.DEVELOPMENT -> Icons.Rounded.Code
        category == McpCategory.DATABASE -> Icons.Rounded.Dns
        category == McpCategory.MEMORY -> Icons.Rounded.Psychology
        category == McpCategory.SYSTEM -> Icons.Rounded.Terminal
        else -> Icons.Rounded.Extension
    }
    return ServiceBrand(iconVector = icon, brandColor = MaterialTheme.colorScheme.primary, containerColor = MaterialTheme.colorScheme.primaryContainer)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun McpMarketplaceScreen(
    onNavigationClick: () -> Unit,
    onInstallPresetWithConfig: (
        preset: McpPreset,
        name: String,
        alias: String,
        endpointUrl: String,
        authType: String,
        credential: String,
        allowCleartext: Boolean
    ) -> Unit,
    modifier: Modifier = Modifier,
    onOpenWebSearch: () -> Unit,
    onOpenAmazon: () -> Unit,
    startWithWebSources: Boolean = false,
    marketplaceViewModel: MarketplaceViewModel = hiltViewModel(),
    connectionsViewModel: ToolConnectionsViewModel = hiltViewModel(),
    memory: FactVaultViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val packageState by marketplaceViewModel.uiState.collectAsStateWithLifecycle()
    val downloaded = packageState.downloadedIds
    val installations by marketplaceViewModel.installations.collectAsStateWithLifecycle()
    val connectionsState by connectionsViewModel.uiState.collectAsStateWithLifecycle()
    val features by connectionsViewModel.features.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var webOnly by rememberSaveable { mutableStateOf(startWithWebSources) }
    var tab by rememberSaveable { mutableStateOf(if (startWithWebSources) MarketplaceTab.MCP else MarketplaceTab.PLUGINS) }
    val section = if (tab == MarketplaceTab.MCP) MarketplaceSection.MCP else MarketplaceSection.PLUGINS
    var freeOnly by rememberSaveable { mutableStateOf(false) }
    var statusFilter by rememberSaveable { mutableStateOf("All states") }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(MarketplaceSort.RECOMMENDED) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<McpCategory?>(null) }
    var pricing by rememberSaveable { mutableStateOf<McpPricingType?>(null) }
    var selectedConnectionUids by rememberSaveable { mutableStateOf<Map<String, String>>(emptyMap()) }
    var configuring by remember { mutableStateOf<McpPreset?>(null) }
    var editingConnection by remember { mutableStateOf<ToolConnection?>(null) }
    var approving by remember { mutableStateOf<GitHubMarketplacePackage?>(null) }
    var removing by remember { mutableStateOf<GitHubMarketplacePackage?>(null) }
    var removingConnection by remember { mutableStateOf<ToolConnection?>(null) }
    var pendingHostedSetup by rememberSaveable { mutableStateOf<String?>(null) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    editingConnection?.let { connection ->
        dev.chungjungsoo.gptmobile.presentation.ui.setting.ToolConnectionEditorScreen(
            connectionUid = connection.connectionUid,
            viewModel = connectionsViewModel,
            onNavigationClick = { editingConnection = null },
            onSaveComplete = { editingConnection = null }
        )
        return
    }
    val pluginScroll = rememberLazyListState()
    val mcpScroll = rememberLazyListState()
    val engineScroll = rememberScrollState()
    val memoryState by memory.vault.collectAsStateWithLifecycle()
    val presets = remember {
        GitHubMarketplaceCatalog.allPresets.filterNot { it.id in setOf("builtin-model-delegation", "builtin-crawlers") }.map {
            if (it.id == "builtin-web") it.copy(name = "Web Search", description = "Search engines, page reading and crawlers. Choose sources in Plugins → Web Search.") else it
        }
    }
    val connections = remember(presets, connectionsState.connections) {
        presets.associate { it.id to resolveMarketplaceConnections(it, connectionsState.connections) }
    }
    val addedIds = remember(presets, connections, downloaded, installations) {
        presets.filter { it.isPreinstalled || connections[it.id].orEmpty().isNotEmpty() }.map { it.id }.toSet() + downloaded + installations.keys
    }
    fun resetFilters() {
        webOnly = false
        category = null
        pricing = null
        freeOnly = false
        statusFilter = "All states"
        sort = MarketplaceSort.RECOMMENDED
    }
    val filtered = remember(presets, section, webOnly, freeOnly, features, query, category, pricing, sort, addedIds, statusFilter, installations, packageState, connections, connectionsState.connectionHealth) {
        MarketplacePresentation.filterAndSort(presets, section, query, category, pricing, sort, addedIds).filter { preset ->
            if (webOnly && !ToolServiceCatalog.isSearchPreset(preset)) return@filter false
            if (freeOnly && !preset.freeWithoutKey) return@filter false
            val entry = GitHubMarketplaceCatalog.find(preset.id)
            when (statusFilter) {
                "Installed" -> preset.id in addedIds
                "Needs attention" ->
                    preset.id in packageState.errors ||
                        connections[preset.id].orEmpty().any {
                            packageState.connectionTests[it.connectionUid]?.connected == false ||
                                connectionsState.connectionHealth[it.connectionUid]?.status in setOf(ToolConnectionHealthStatus.OFFLINE, ToolConnectionHealthStatus.LIMITED)
                        } ||
                        packageState.operations[preset.id]?.phase == dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.FAILED ||
                        (
                            entry != null &&
                                NativeMarketplaceCatalog.supports(entry) &&
                                dev.chungjungsoo.gptmobile.data.marketplace.resolveNativeMarketplaceAvailability(entry, installations[preset.id], features).code in setOf(
                                    dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceAvailabilityCode.NEEDS_SETUP,
                                    dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceAvailabilityCode.PACKAGE_ACCESS_DISABLED,
                                    dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceAvailabilityCode.SERVICE_ACCESS_DISABLED,
                                    dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceAvailabilityCode.DAILY_LIMIT_REACHED
                                )
                            )
                "Downloading" -> preset.id in packageState.downloadingIds
                else -> true
            }
        }
    }
    val groups = remember(filtered, sort) { marketplaceGroups(filtered, sort) }
    LaunchedEffect(downloaded, packageState.errors) {
        pendingHostedSetup?.let { id ->
            if (id in downloaded) {
                configuring = GitHubMarketplaceCatalog.find(id)?.preset
                pendingHostedSetup = null
            } else if (id in packageState.errors) {
                pendingHostedSetup = null
            }
        }
    }
    LaunchedEffect(packageState.removingIds) {
        if (packageState.removingIds.isEmpty()) connectionsViewModel.refresh()
    }
    LaunchedEffect(Unit) {
        // Keep each tab's position, including restored state after rotation.
        snapshotFlow { listOf(webOnly, freeOnly, query, category, pricing, sort, statusFilter) }.drop(1).collect {
            pluginScroll.scrollToItem(0)
            mcpScroll.scrollToItem(0)
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val entry = exportId?.let(GitHubMarketplaceCatalog::find)
        exportId = null
        if (uri != null && entry != null) {
            scope.launch {
                try {
                    val bytes = marketplaceViewModel.exportBytes(entry)
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("No export destination.")
                        output.use { it.write(bytes) }
                    }
                    marketplaceViewModel.showMessage("Package exported. Review its README for supported app setup.")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    marketplaceViewModel.showMessage("Export failed. Retry with another destination or download the package again.")
                }
            }
        }
    }

    if (showFilters) {
        androidx.compose.material3.ModalBottomSheet(onDismissRequest = { showFilters = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Filter and sort", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                MarketplaceDropdown(sort.label, MarketplaceSort.entries, sort, { it.label }) { sort = it }
                FilterChip(
                    selected = freeOnly,
                    onClick = {
                        freeOnly = !freeOnly
                        pricing = null
                    },
                    label = { Text("Free · no key") }
                )
                FilterChip(selected = webOnly, onClick = { webOnly = !webOnly }, label = { Text("Web sources only") })
                MarketplaceDropdown(statusFilter, listOf("All states", "Installed", "Needs attention", "Downloading"), statusFilter, { it }) { statusFilter = it }
                MarketplaceDropdown(
                    category?.displayName ?: "All categories",
                    listOf<McpCategory?>(null) + McpCategory.entries,
                    category,
                    { it?.displayName ?: "All categories" }
                ) { category = it }
                MarketplaceDropdown(
                    pricing?.let(::pricingLabel) ?: "All pricing",
                    listOf<McpPricingType?>(null) + McpPricingType.entries,
                    pricing,
                    { it?.let(::pricingLabel) ?: "All pricing" }
                ) {
                    pricing = it
                    freeOnly = false
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = ::resetFilters) { Text(stringResource(R.string.marketplace_reset)) }
                    Button(onClick = { showFilters = false }) { Text("Show results (${filtered.size})") }
                }
            }
        }
    }

    Scaffold(modifier = modifier.fillMaxSize(), topBar = {
        TopAppBar(
            title = { Text(if (webOnly && tab in setOf(MarketplaceTab.MCP, MarketplaceTab.PLUGINS)) "Web sources" else "Marketplace", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = onNavigationClick) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.go_back)) }
            },
            actions = {
                dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon(
                    title = "Using plugins",
                    description = "Gateway plugins install and run on your selected PC. Open a tool to use it from this phone. MCP tools connect to external servers. Engines add optional components such as local AI and voice. Free tools can have usage limits. Check each provider and grant access only to the AI profiles you choose."
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            MarketplaceTabs(tab) { tab = it }
            if (tab == MarketplaceTab.GATEWAY) {
                GatewayMarketplace()
                return@Column
            }
            if (tab == MarketplaceTab.ENGINES) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(engineScroll).padding(16.dp)) {
                    dev.chungjungsoo.gptmobile.presentation.ui.universalmarketplace.RuntimeMarketplace()
                }
                return@Column
            }
            MarketplaceSearch(
                query = query,
                onQuery = { query = it.take(160) },
                free = freeOnly,
                onFree = {
                    freeOnly = !freeOnly
                    pricing = null
                },
                installed = statusFilter == "Installed",
                onInstalled = { statusFilter = if (statusFilter == "Installed") "All states" else "Installed" },
                filters = listOf(webOnly, category != null, pricing != null, statusFilter !in setOf("All states", "Installed"), sort != MarketplaceSort.RECOMMENDED).count { it },
                onFilters = { showFilters = true },
                results = filtered.size
            )
            packageState.gatewaySync?.let { sync ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        sync.message,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (sync.canRetry) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (sync.canRetry) TextButton(onClick = marketplaceViewModel::retryGatewaySync) { Text("Retry sync") }
                }
            }
            if (packageState.registryNeedsRepair) {
                TextButton(onClick = marketplaceViewModel::repairRegistry, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Repair plugin registry") }
            }
            packageState.message?.let { message ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { marketplaceViewModel.showMessage(null) }) { Icon(Icons.Rounded.Close, "Dismiss message") }
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = if (section == MarketplaceSection.PLUGINS) pluginScroll else mcpScroll,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (filtered.isEmpty()) {
                    item {
                        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Search, null, modifier = Modifier.size(36.dp))
                                Text("No matching ${if (section == MarketplaceSection.PLUGINS) "plugins" else "tools"}", style = MaterialTheme.typography.titleMedium)
                                if (query.isNotBlank()) {
                                    val alternative = if (section == MarketplaceSection.PLUGINS) MarketplaceTab.MCP else MarketplaceTab.PLUGINS
                                    TextButton(onClick = { tab = alternative }) { Text("Search ${alternative.label}") }
                                }
                                TextButton(onClick = {
                                    query = ""
                                    resetFilters()
                                }) { Text("Clear filters") }
                            }
                        }
                    }
                }
                groups.forEach { group ->
                    group.title?.let { title ->
                        item(key = "group-$title") { MarketplaceGroupHeading(title, group.items.size) }
                    }
                    items(group.items, key = { it.id }) { preset ->
                        val entry = GitHubMarketplaceCatalog.find(preset.id)
                        val native = entry?.let(NativeMarketplaceCatalog::supports) == true
                        val installation = installations[preset.id]
                        val itemVisible = (if (section == MarketplaceSection.PLUGINS) pluginScroll else mcpScroll).layoutInfo.visibleItemsInfo.any { it.key == preset.id }
                        val now = rememberMarketplaceTime(installation?.nextRequestAt ?: 0L, itemVisible, installation?.takeIf { it.usageCount >= it.dailyLimit }?.usageDay)
                        val providerConnections = connections[preset.id].orEmpty()
                        val connection = providerConnections.firstOrNull { it.connectionUid == selectedConnectionUids[preset.id] }
                            ?: providerConnections.firstOrNull()
                        val connectionHealth = connection?.let { connectionsState.connectionHealth[it.connectionUid] }
                        val operation = packageState.operations[preset.id]
                        val operationLabel = operation?.let {
                            when (it.phase) {
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.QUEUED -> "Queued"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.DOWNLOADING -> "Downloading"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.VERIFYING -> "Verifying package"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.INSTALLING -> "Installing"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.SAVING -> "Saving settings"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.REMOVING -> "Removing"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.REPAIRING -> "Repairing"
                                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceOperationPhase.FAILED -> "Failed"
                            }
                        }
                        val builtinId = preset.builtInPluginId
                        val amazonPaused = ToolServiceCatalog.isAmazonSource("service:${preset.id}") &&
                            !features.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH)
                        val enabled = if (builtinId == ToolPluginId.LOCAL_MEMORY) {
                            memoryState.enabled && features.isToolPluginEnabled(builtinId)
                        } else if (amazonPaused) {
                            null
                        } else if (native) {
                            installation?.enabled
                        } else {
                            (connection?.let { ToolPluginId.connection(it.connectionUid) } ?: builtinId)?.let { features.isToolPluginEnabled(it) }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MarketplacePackageCard(
                                preset, preset.id in addedIds, onAddClick = {
                                    when {
                                        preset.integratedTool == "health_connect" -> context.startActivity(Intent(context, dev.chungjungsoo.gptmobile.presentation.ui.health.HealthConnectActivity::class.java))
                                        preset.id == "builtin-web" -> onOpenWebSearch()
                                        preset.id == "builtin-amazon" -> onOpenAmazon()
                                        preset.documentationOnly -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preset.websiteUrl))) }
                                        connection != null -> editingConnection = connection
                                        else -> configuring = preset
                                    }
                                }, download = entry?.takeIf { it.runtime == MarketplaceRuntime.NATIVE },
                                downloaded = native && installation != null,
                                downloading = preset.id in packageState.downloadingIds, removing = preset.id in packageState.removingIds,
                                changing = preset.id in packageState.changingIds,
                                onOpenAmazon = if (amazonPaused) onOpenAmazon else null,
                                amazonAutomatic = preset.id == "builtin-amazon" && features.savedToolPluginState(ToolPluginId.AMAZON_SEARCH),
                                onTestConnection = connection?.takeIf { !amazonPaused && it.type == dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType.MCP }
                                    ?.let { testedConnection -> { marketplaceViewModel.testConnection(testedConnection.connectionUid) } },
                                testingConnection = connection?.connectionUid?.let { it in packageState.testingConnectionUids } == true,
                                connectionTest = connection?.let { packageState.connectionTests[it.connectionUid] },
                                connectionStatus = operationLabel ?: if (native && entry != null) dev.chungjungsoo.gptmobile.data.marketplace.nativeMarketplaceAvailability(entry, installation, features, now) else connectionHealth?.let(::marketplaceConnectionStatus),
                                error = packageState.errors[preset.id], onDownload = { approving = entry }, onCancel = { marketplaceViewModel.cancelDownload(preset.id) },
                                onExport = {
                                    exportId = preset.id
                                    exporter.launch("${preset.id}.zip")
                                }, onRemove = { removing = entry },
                                enabled = enabled, canEnable = !native || installation?.ready(requireNotNull(entry)) == true,
                                onEnabledChange = { value ->
                                    if (native && entry != null) {
                                        marketplaceViewModel.setEnabled(entry, value)
                                    } else {
                                        (connection?.let { ToolPluginId.connection(it.connectionUid) } ?: builtinId)?.let { id ->
                                            when (id) {
                                                ToolPluginId.LOCAL_MEMORY -> memory.setEnabled(value)
                                                ToolPluginId.AMAZON_ACCESS -> connectionsViewModel.setAmazonEnabled(value)
                                                else -> connectionsViewModel.setPluginEnabled(id, value)
                                            }
                                        }
                                    }
                                },
                                onRemoveConnection = connection?.let { { removingConnection = it } },
                                nativeSettings = if (native && entry != null && installation != null) {
                                    { NativePluginSettings(entry, installation, marketplaceViewModel, preset.id in packageState.removingIds || preset.id in packageState.changingIds, showEnableSwitch = false) }
                                } else {
                                    null
                                },
                                needsSetup = native && installation != null && !installation.ready(requireNotNull(entry))
                            )
                            if (providerConnections.size > 1 && connection != null) {
                                var connectionsMenuExpanded by remember(preset.id) { mutableStateOf(false) }
                                Box {
                                    OutlinedButton(onClick = { connectionsMenuExpanded = true }) {
                                        Text("Connection: ${connection.name}")
                                        Icon(Icons.Rounded.ExpandMore, null, modifier = Modifier.size(18.dp))
                                    }
                                    DropdownMenu(
                                        expanded = connectionsMenuExpanded,
                                        onDismissRequest = { connectionsMenuExpanded = false }
                                    ) {
                                        providerConnections.forEach { instance ->
                                            DropdownMenuItem(
                                                text = { Text(instance.name) },
                                                onClick = {
                                                    selectedConnectionUids = selectedConnectionUids + (preset.id to instance.connectionUid)
                                                    connectionsMenuExpanded = false
                                                },
                                                trailingIcon = {
                                                    if (instance.connectionUid == connection.connectionUid) Icon(Icons.Rounded.Check, "Selected")
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    approving?.let { entry ->
        val quickInstall = entry.runtime == MarketplaceRuntime.NATIVE && hasPairedAdapter(entry.id)
        AlertDialog(
            onDismissRequest = { approving = null },
            icon = { Icon(Icons.Rounded.Download, null) },
            title = { Text("Add ${entry.preset.name}?") },
            text = {
                Text(
                    if (quickInstall) {
                        "Nexus checks the package from GitHub before enabling it. A compatible paired Gateway can install it too. " +
                            "Gateway lookups run on the PC. Your profile permissions stay in place. " + entry.serviceNotice
                    } else {
                        "Download a checksum-checked package from ${GitHubMarketplaceCatalog.SOURCE_REPOSITORY}. " +
                            "GitHub receives the download request without provider keys. " +
                            (if (entry.runtime == MarketplaceRuntime.NATIVE) "Review setup, then enable this adapter. " else "Complete the hosted connection setup after installation. ") +
                            entry.serviceNotice
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    approving = null
                    if (entry.runtime == MarketplaceRuntime.HOSTED) pendingHostedSetup = entry.id
                    if (quickInstall) marketplaceViewModel.installAndEnable(entry) else marketplaceViewModel.download(entry)
                }) { Text(if (quickInstall) "Install & enable" else "Add integration") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { approving = null }) { Text("Cancel") }
                    if (quickInstall) {
                        TextButton(onClick = {
                            approving = null
                            marketplaceViewModel.download(entry)
                        }) { Text("Install only") }
                    }
                }
            }
        )
    }
    removing?.let { entry ->
        val ownedConnections = connectionsState.connections
            .filter { it.marketplaceOrigin == "MARKETPLACE" && it.marketplaceProviderId == entry.id }
            .sortedBy { it.marketplaceInstallationId ?: it.connectionUid }
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Uninstall ${entry.preset.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Disables the integration and removes its downloaded package, saved configuration, and Marketplace credentials.")
                    if (ownedConnections.isEmpty()) {
                        Text("No Marketplace-created MCP connections are associated with this integration.")
                    } else {
                        Text(
                            "Also removes ${ownedConnections.size} Marketplace-created MCP " +
                                "${if (ownedConnections.size == 1) "connection" else "connections"}: " +
                                ownedConnections.joinToString { it.name } + ". Their tool assignments and Marketplace grants are removed."
                        )
                    }
                    Text("Manually created connections are preserved.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    marketplaceViewModel.remove(entry)
                    connectionsViewModel.refresh()
                }) { Text("Uninstall") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }
        )
    }
    removingConnection?.let { connection ->
        AlertDialog(
            onDismissRequest = { removingConnection = null },
            title = { Text("Remove ${connection.name}?") },
            text = { Text("Remove the MCP connection, its credentials, saved grants and tool assignments.") },
            confirmButton = {
                TextButton(onClick = {
                    connectionsViewModel.deleteConnection(connection.connectionUid)
                    removingConnection = null
                }) { Text("Uninstall") }
            },
            dismissButton = { TextButton(onClick = { removingConnection = null }) { Text("Cancel") } }
        )
    }
    configuring?.let { preset ->
        val native = preset.integratedTool
        if (preset.builtInPluginId == ToolPluginId.TRIPO) {
            dev.chungjungsoo.gptmobile.presentation.ui.mesh.TripoPluginSettings(
                enabled = features.isToolPluginEnabled(ToolPluginId.TRIPO),
                onEnabled = { connectionsViewModel.setPluginEnabled(ToolPluginId.TRIPO, it) },
                onDismiss = { configuring = null }
            )
        } else if (preset.id in setOf("airbnb-native", "device-location") || native == "crawlers") {
            val pluginId = preset.builtInPluginId ?: ToolPluginId.CRAWLERS
            val retrievalProfiles = if (native == "crawlers") connectionsViewModel.retrievalProfiles.collectAsStateWithLifecycle().value else emptyList()
            dev.chungjungsoo.gptmobile.presentation.ui.setting.PluginConfigurationDialog(
                id = pluginId,
                name = preset.name,
                features = features,
                profiles = retrievalProfiles,
                onFeature = connectionsViewModel::updateFeature,
                onSave = { connectionsViewModel.configurePlugin(pluginId, it) },
                onConnection = {
                    configuring = null
                    tab = MarketplaceTab.MCP
                    query = if (native == "crawlers") "Crawler" else "Airbnb"
                },
                onDismiss = { configuring = null }
            )
        } else if (native != null) {
            dev.chungjungsoo.gptmobile.presentation.ui.setting.LocalToolConfigurationDialog(native) { configuring = null }
        } else {
            McpPresetConfigureDialog(preset, onDismissRequest = { configuring = null }, onConfirm = { name, alias, endpoint, auth, key, cleartext ->
                onInstallPresetWithConfig(preset, name, alias, endpoint, auth, key, cleartext)
                configuring = null
            })
        }
    }
}

@Composable
private fun <T> MarketplaceDropdown(label: String, options: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Rounded.ExpandMore, null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(text(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                    trailingIcon = { if (option == selected) Icon(Icons.Rounded.Check, "Selected") }
                )
            }
        }
    }
}

private fun pricingLabel(pricing: McpPricingType): String = when (pricing) {
    McpPricingType.FREE -> "Free / self-hosted"
    McpPricingType.FREE_WITH_SIGNUP -> "Account / allowance"
    McpPricingType.PAID -> "Paid / trial"
}

@Composable
private fun MarketplaceBadge(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .6f)) {
        Text(
            text,
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
fun PricingBadge(pricing: McpPricingType) = MarketplaceBadge(pricingLabel(pricing))

@Composable
fun PricingIcon(pricing: McpPricingType, modifier: Modifier = Modifier.size(16.dp), tint: Color = MaterialTheme.colorScheme.primary) {
    Icon(
        when (pricing) {
            McpPricingType.FREE -> Icons.Rounded.Check
            McpPricingType.FREE_WITH_SIGNUP -> Icons.Rounded.Key
            McpPricingType.PAID -> Icons.Rounded.Star
        },
        null,
        modifier = modifier,
        tint = tint
    )
}

@Composable
fun ServiceIcon(iconName: String, category: McpCategory, modifier: Modifier = Modifier) {
    val brand = getServiceBrand(iconName, category)
    Box(modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(brand.containerColor), contentAlignment = Alignment.Center) {
        brand.iconResId?.let { dev.chungjungsoo.gptmobile.presentation.common.BrandMark(it, null, Modifier.size(28.dp), monochrome = it == dev.chungjungsoo.gptmobile.R.drawable.ic_github || it == dev.chungjungsoo.gptmobile.R.drawable.mcp_brand_protocol) }
            ?: Icon(brand.iconVector ?: Icons.Rounded.Extension, null, tint = brand.brandColor, modifier = Modifier.size(28.dp))
    }
}

private fun marketplaceConnectionStatus(status: ToolConnectionHealth): String = when (status.status) {
    ToolConnectionHealthStatus.CHECKING -> "Checking…"
    ToolConnectionHealthStatus.ONLINE -> "Online"
    ToolConnectionHealthStatus.LIMITED -> "Needs attention"
    ToolConnectionHealthStatus.OFFLINE -> "Offline"
}

/** Resolve renamed Marketplace-created connections by durable identity before legacy aliases. */
internal fun resolveMarketplaceConnections(
    preset: McpPreset,
    connections: List<dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection>
): List<dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection> {
    if (preset.builtInPluginId == ToolPluginId.TRIPO) return emptyList()
    val owned = connections.filter {
        it.marketplaceOrigin == "MARKETPLACE" && it.marketplaceProviderId == preset.id
    }
    if (owned.isNotEmpty()) {
        return owned.sortedBy { it.marketplaceInstallationId ?: it.connectionUid }
    }
    val legacyEndpoint = when (preset.id) {
        "airbnb-openbnb" -> "https://mcp.openbnb.ai/mcp"
        "google-places-mcp" -> "https://mapstools.googleapis.com/mcp"
        else -> return emptyList()
    }
    val legacy = connections.filter {
        it.type == dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType.MCP &&
            it.marketplaceOrigin == "MANUAL" &&
            it.marketplaceProviderId == null &&
            it.alias == preset.alias &&
            it.endpointUrl == legacyEndpoint
    }
    return legacy.singleOrNull()?.let(::listOf).orEmpty()
}

@Composable
fun McpMarketplaceDetailCard(preset: McpPreset, isInstalled: Boolean, onAddClick: () -> Unit) {
    MarketplacePackageCard(preset, isInstalled, onAddClick)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarketplacePackageCard(
    preset: McpPreset,
    isInstalled: Boolean,
    onAddClick: () -> Unit,
    download: GitHubMarketplacePackage? = null,
    downloaded: Boolean = false,
    downloading: Boolean = false,
    removing: Boolean = false,
    changing: Boolean = false,
    error: String? = null,
    onDownload: () -> Unit = {},
    onCancel: () -> Unit = {},
    onExport: () -> Unit = {},
    onRemove: () -> Unit = {},
    enabled: Boolean? = null,
    canEnable: Boolean = true,
    onEnabledChange: (Boolean) -> Unit = {},
    onRemoveConnection: (() -> Unit)? = null,
    onOpenAmazon: (() -> Unit)? = null,
    amazonAutomatic: Boolean = false,
    onTestConnection: (() -> Unit)? = null,
    testingConnection: Boolean = false,
    connectionTest: MarketplaceConnectionTestResult? = null,
    nativeSettings: (@Composable () -> Unit)? = null,
    needsSetup: Boolean = false,
    connectionStatus: String? = null
) {
    val context = LocalContext.current
    var expanded by rememberSaveable(preset.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val status = when {
        onOpenAmazon != null -> "Automatic off"
        preset.isPreinstalled -> if (enabled == true) "On" else "Off"
        needsSetup -> "Needs setup"
        isInstalled && !downloaded && enabled == false -> "Off"
        connectionStatus != null && (downloaded || isInstalled || changing || downloading) -> connectionStatus
        isInstalled -> "Saved"
        else -> null
    }
    val access = when {
        amazonAutomatic -> "Connected providers · charges may apply"
        preset.id == "builtin-amazon" -> "Free public search"
        preset.builtInPluginId == ToolPluginId.TRIPO -> "Paid · Tripo API key"
        preset.isPreinstalled -> "Built in"
        preset.commandOrUrl.isBlank() || preset.id == "optional-openstreetmap" -> "Your server"
        preset.freeWithoutKey -> "Free · no key"
        preset.pricing == McpPricingType.FREE -> preset.browseGroup.title
        else -> pricingLabel(preset.pricing)
    }
    ElevatedCard(
        Modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = colors.surfaceContainerLow)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ServiceIcon(preset.iconName, preset.category)
                Column(Modifier.weight(1f)) {
                    Text(preset.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        listOfNotNull(access, status).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (enabled == true) colors.primary else colors.onSurfaceVariant
                    )
                }
                if (enabled != null && !needsSetup && (preset.isPreinstalled || downloaded)) {
                    Switch(
                        checked = enabled,
                        onCheckedChange = onEnabledChange,
                        enabled = !removing && !changing && (enabled || canEnable),
                        modifier = Modifier.semantics { contentDescription = "Use ${preset.name}" }
                    )
                }
            }
            Text(
                preset.description,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            if (downloading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Downloading and checking integrity…", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            connectionTest?.let { result ->
                Text(
                    result.message + if (result.connected) " · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(result.completedAt))}" else " · ref ${result.correlationId.take(8)}",
                    color = if (result.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    download != null && !downloaded && !downloading -> Button(onClick = onDownload, enabled = !removing && !changing) {
                        Icon(Icons.Rounded.Download, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (error == null) "Add" else "Retry")
                    }
                    download != null && needsSetup && !expanded -> Button(onClick = { expanded = true }, enabled = !removing) { Text("Set up") }
                    preset.isPreinstalled -> TextButton(onClick = onAddClick) { Text("Settings") }
                    download == null && !preset.documentationOnly -> {
                        if (isInstalled) {
                            TextButton(onClick = onAddClick) { Text("Manage") }
                        } else {
                            Button(onClick = onAddClick) { Text(if (preset.commandOrUrl.isBlank()) "Set up server" else "Connect") }
                        }
                    }
                }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Less" else "Details")
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, modifier = Modifier.size(18.dp))
                }
            }
            if (expanded) {
                HorizontalDivider()
                Text(
                    listOf(preset.category.displayName, preset.author).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant
                )
                if (download != null || !preset.isPreinstalled) {
                    Text(preset.browseGroup.title, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
                if (onOpenAmazon != null) {
                    Text("Connected Amazon tools need Automatic mode and separate profile access.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onOpenAmazon) { Text("Amazon settings") }
                }
                if (onTestConnection != null) {
                    Text("Testing checks the connection and lists tools. Provider limits may apply.", style = MaterialTheme.typography.bodySmall)
                }
                nativeSettings?.invoke()
                enabled?.takeIf { !preset.isPreinstalled && (download == null || needsSetup) }?.let { value ->
                    TextButton(onClick = { onEnabledChange(!value) }, enabled = !removing && !changing && (value || canEnable)) { Text(if (value) "Disable service access" else "Enable service access") }
                }
                if (download != null && downloaded) TextButton(onClick = onRemove, enabled = !removing) { Text(if (removing) "Uninstalling…" else "Uninstall") }
                if (download == null && onRemoveConnection != null) TextButton(onClick = onRemoveConnection) { Text("Remove connection") }
                onTestConnection?.let { test ->
                    TextButton(onClick = test, enabled = !testingConnection && !removing && !changing) {
                        Text(if (testingConnection) "Testing…" else "Test connection")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (preset.websiteLink.isNotBlank()) {
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preset.websiteLink))) }
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (preset.isPreinstalled) "Project website" else "Provider website")
                        }
                    }
                    if (download != null) {
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHubMarketplaceCatalog.SOURCE_DIRECTORY))) }
                        }) { Text("GitHub source") }
                    }
                    if (download != null) OutlinedButton(onClick = onExport, enabled = downloaded && !removing) { Text("Export package") }
                }
                if (download != null && !preset.setupInstructions.contains(download.serviceNotice)) Text(download.serviceNotice, style = MaterialTheme.typography.bodySmall)
                preset.toolCapabilities.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (preset.setupInstructions.isNotBlank()) Text(preset.setupInstructions, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun McpPresetConfigureDialog(
    preset: McpPreset,
    onDismissRequest: () -> Unit,
    onConfirm: (name: String, alias: String, endpoint: String, authType: String, credential: String, allowCleartext: Boolean) -> Unit
) {
    var name by remember(preset.id) { mutableStateOf(preset.name) }
    var alias by remember(preset.id) { mutableStateOf(preset.alias) }
    var endpoint by remember(preset.id) { mutableStateOf(preset.defaultEndpoint) }
    var auth by remember(preset.id) { mutableStateOf(preset.suggestedAuthType) }
    // Never put credentials or secret-bearing endpoint values in rememberSaveable.
    var credential by remember(preset.id) { mutableStateOf("") }
    var endpointKey by remember(preset.id) { mutableStateOf("") }
    var cleartext by remember(preset.id) { mutableStateOf(false) }
    val normalized = ToolConnectionsViewModel.normalizeAlias(alias)
    val validAlias = ToolConnectionsViewModel.isValidAlias(normalized)
    val actualEndpoint = if (preset.requiredEndpointQueryParameter != null && endpointKey.isNotBlank()) {
        runCatching { endpoint.trim().toHttpUrlOrNull()?.newBuilder()?.setQueryParameter(preset.requiredEndpointQueryParameter, endpointKey.trim())?.build()?.toString().orEmpty() }.getOrDefault("")
    } else {
        endpoint.trim()
    }
    val validEndpoint = ToolConnectionsViewModel.isValidMcpEndpoint(actualEndpoint, cleartext) && preset.hasRequiredEndpointParameters(actualEndpoint)
    val needsKey = auth in setOf(ToolConnectionAuthType.BEARER, ToolConnectionAuthType.API_KEY)
    val validKey = !needsKey || NativeMarketplaceCatalog.validKey(credential.trim())
    val requiredColors = OutlinedTextFieldDefaults.colors(errorBorderColor = MaterialTheme.colorScheme.error, errorLabelColor = MaterialTheme.colorScheme.error, errorSupportingTextColor = MaterialTheme.colorScheme.error, errorCursorColor = MaterialTheme.colorScheme.error)
    val canSave = name.isNotBlank() && validAlias && validEndpoint && validKey
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        dev.chungjungsoo.gptmobile.presentation.common.AppGlassSurface(Modifier.fillMaxWidth(.95f).padding(8.dp), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Set up ${preset.name}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismissRequest) { Icon(Icons.Rounded.Close, "Close") }
                }
                if (preset.setupInstructions.isNotBlank()) Text(preset.setupInstructions, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text("Connection name") }, modifier = Modifier.fillMaxWidth(), singleLine = true, isError = name.isBlank())
                OutlinedTextField(
                    alias,
                    { alias = it },
                    label = { Text("Tool alias") },
                    readOnly = GitHubMarketplaceCatalog.find(preset.id) != null || dev.chungjungsoo.gptmobile.data.catalog.McpPresetCatalog.findById(preset.id) != null,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = !validAlias,
                    supportingText = { Text("Lowercase letters, numbers and underscores; start with a letter.") }
                )
                OutlinedTextField(
                    endpoint,
                    { endpoint = it },
                    label = { Text("MCP Streamable HTTP URL") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = !ToolConnectionsViewModel.isValidMcpEndpoint(endpoint.trim(), cleartext),
                    visualTransformation = if (preset.requiredEndpointQueryParameter != null) PasswordVisualTransformation() else VisualTransformation.None,
                    supportingText = { Text("Enter an MCP URL, not a provider REST or model inference URL.") },
                    colors = requiredColors
                )
                preset.requiredEndpointQueryParameter?.let { parameter ->
                    OutlinedTextField(
                        endpointKey, { endpointKey = it }, label = { Text("$parameter · API key required") },
                        supportingText = { Text("Required before use. Stored through the endpoint-secret vault.") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        isError = !preset.hasRequiredEndpointParameters(actualEndpoint), colors = requiredColors
                    )
                }
                if (endpoint.startsWith("http://", ignoreCase = true)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(cleartext, { cleartext = it })
                        Text("Allow cleartext HTTP on a trusted private network", style = MaterialTheme.typography.bodySmall)
                    }
                }
                MarketplaceDropdown(
                    "Authentication: " + when (auth) {
                        ToolConnectionAuthType.OAUTH -> "Browser sign-in"
                        ToolConnectionAuthType.BEARER -> "Bearer token"
                        ToolConnectionAuthType.API_KEY -> "API key"
                        else -> "None / endpoint key"
                    },
                    when {
                        preset.suggestedAuthType in setOf(ToolConnectionAuthType.BEARER, ToolConnectionAuthType.API_KEY) && preset.requiredFields.isNotEmpty() -> listOf(preset.suggestedAuthType)
                        preset.requiredEndpointQueryParameter != null -> listOf(ToolConnectionAuthType.NONE)
                        else -> listOf(ToolConnectionAuthType.NONE, ToolConnectionAuthType.BEARER, ToolConnectionAuthType.OAUTH)
                    },
                    auth,
                    {
                        when (it) {
                            ToolConnectionAuthType.OAUTH -> "Browser sign-in (OAuth)"
                            ToolConnectionAuthType.BEARER -> "Bearer / API token"
                            ToolConnectionAuthType.API_KEY -> "API key"
                            else -> "None / endpoint key"
                        }
                    }
                ) { auth = it }
                if (needsKey) {
                    OutlinedTextField(
                        credential,
                        { credential = it },
                        label = { Text(preset.requiredFields.firstOrNull() ?: "Bearer token") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        isError = !validKey,
                        colors = requiredColors,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
                if (auth == ToolConnectionAuthType.OAUTH) Text("Save, then Authorize in connection settings. Provider client approval may be required.", style = MaterialTheme.typography.bodySmall)
                if (hasPairedAdapter(preset.id)) {
                    Text(
                        if (actualEndpoint == preset.defaultEndpoint && auth == ToolConnectionAuthType.NONE) {
                            "Saving enables this public connection. Paired Gateways can sync it. Grant tools separately for each profile."
                        } else {
                            "Custom URLs and signed-in connections stay on this device. Gateway sync skips them."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text("Saving a connection does not prove it is online. Discover its tools and grant only the access you need.", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismissRequest) { Text("Cancel") }
                    Button(onClick = { onConfirm(name.trim(), normalized, actualEndpoint, auth, if (needsKey) credential.trim() else "", cleartext) }, enabled = canSave) {
                        Text("Add to connections")
                    }
                }
            }
        }
    }
}

/** A visible cooldown owns its clock. Idle cards and hidden screens have no ticker. */
@Composable
private fun rememberMarketplaceTime(nextRequestAt: Long, visible: Boolean, limitedDay: String? = null): Long {
    var now by remember(nextRequestAt) { mutableStateOf(System.currentTimeMillis()) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(nextRequestAt, visible, limitedDay, owner) {
        if (visible) {
            owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                do {
                    now = System.currentTimeMillis()
                    if (nextRequestAt <= now) {
                        val day = limitedDay?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
                        val reset = day?.plusDays(1)?.atStartOfDay()?.toInstant(java.time.ZoneOffset.UTC)?.toEpochMilli()
                        if (reset != null && reset > now) {
                            kotlinx.coroutines.delay(reset - now)
                            now = System.currentTimeMillis()
                        }
                        break
                    }
                    kotlinx.coroutines.delay(minOf(1000L, nextRequestAt - now))
                } while (true)
            }
        }
    }
    return now
}
