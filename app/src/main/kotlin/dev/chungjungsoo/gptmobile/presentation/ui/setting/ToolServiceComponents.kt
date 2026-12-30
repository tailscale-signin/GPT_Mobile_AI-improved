package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplacePackage
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.model.ToolServiceDefinition
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.mcp.McpBrandAssets
import java.util.Locale

internal data class ToolServiceItem(
    val definition: ToolServiceDefinition,
    val integrated: Boolean,
    val packages: List<GitHubMarketplacePackage>,
    val connections: List<ToolConnection>
) {
    val id get() = definition.id
    val hasPlugin get() = integrated || packages.isNotEmpty() || connections.any { it.type != ToolConnectionType.MCP }
    val hasMcp get() = connections.any { it.type == ToolConnectionType.MCP }

    fun requiredFields(installations: Map<String, NativePluginInstallation>): List<String> = buildList {
        if (id == ToolPluginId.AMAZON_SEARCH && connections.none { it.type == ToolConnectionType.AMAZON_SERPAPI || it.type == ToolConnectionType.MCP }) add("Connect SerpApi with an API key or a remote Amazon MCP provider")
        if (id == ToolPluginId.GOOGLE_PLACES && connections.isEmpty() && packages.isEmpty()) add("Install Google Places from Marketplace with an API key, or connect Google Maps Grounding MCP")
        packages.forEach { entry ->
            val installation = installations[entry.id]
            if (entry.provider == "openstreetmap") {
                listOf("geocode" to "Geocoding", "restrooms" to "Restroom Search").forEach { (operation, label) ->
                    if (operation !in installation?.disabledOperations.orEmpty() && !dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog.validEndpoint(installation?.endpoints?.get(operation).orEmpty())) add("$label endpoint required")
                }
            } else if (installation?.ready(entry) != true) {
                add("${entry.preset.name}: complete required settings")
            }
        }
        connections.forEach { connection ->
            if (connection.endpointUrl.isNullOrBlank()) add("${connection.name}: endpoint required")
            if (connection.authType != ToolConnectionAuthType.NONE && connection.secretRef == null) {
                add(if (connection.authType == ToolConnectionAuthType.OAUTH) "${connection.name}: sign in required" else "${connection.name}: API key required")
            }
        }
    }
}

// Keep paid creation behind a human review, outside the agent tool inventory.
internal val tripoPlugin = ToolServiceItem(
    ToolServiceDefinition(ToolPluginId.TRIPO, tripoEntry.title, "Create one 3D model from text or up to four Image Studio views. Requires a Tripo key and credits.", "tripo", usesNetwork = true),
    integrated = true,
    packages = emptyList(),
    connections = emptyList()
)

// Batch is an explicit account action. It must never be advertised as a profile tool.
internal val batchModePlugin = ToolServiceItem(
    ToolServiceDefinition(batchEntry.key, batchEntry.title, "Add Batch Mode to New Chat to submit separate prompts together at OpenRouter batch prices.", "batch", usesNetwork = true),
    integrated = true,
    packages = emptyList(),
    connections = emptyList()
)

/** Group by the same identity used by the resolver; connection IDs remain intact. */
internal fun toolServiceItems(connections: List<ToolConnection>, installations: Map<String, NativePluginInstallation>): List<ToolServiceItem> {
    val installed = installations.keys.mapNotNull(GitHubMarketplaceCatalog::find)
    val definitions = ToolServiceCatalog.integrated + installed.map(ToolServiceCatalog::forPackage) + connections.map(ToolServiceCatalog::forConnection)
    return definitions.distinctBy { it.id }.filterNot { it.id == ToolPluginId.MODEL_DELEGATION }.map { definition ->
        ToolServiceItem(
            definition,
            ToolServiceCatalog.integrated.any { it.id == definition.id },
            installed.filter { ToolServiceCatalog.forPackage(it).id == definition.id },
            connections.filter { ToolServiceCatalog.forConnection(it).id == definition.id }
        )
    }
}

internal enum class PluginPage(val title: String) {
    ALL("Plugins & Tools"),
    SEARCH("Web Search"),
    AMAZON("Amazon"),
    ASSIST("Virtual Assist")
}

/** Navigation only. Group membership never grants a provider or a tool. */
internal fun ToolServiceItem.pluginPage(): PluginPage {
    if (ToolServiceCatalog.isAmazonSource(id) || connections.any { it.type == ToolConnectionType.AMAZON_SERPAPI }) return PluginPage.AMAZON
    if (ToolServiceCatalog.isWebSource(id) || connections.any(ToolServiceCatalog::isWebConnection) || packages.any { ToolServiceCatalog.isSearchPreset(it.preset) }) return PluginPage.SEARCH
    return PluginPage.ALL
}

/** The top-level Research shortcut shares its switch and web access gate with Sources. */
internal fun ToolServiceItem.visibleOn(page: PluginPage): Boolean =
    pluginPage() == page || (page == PluginPage.ALL && id == ToolPluginId.DEEP_RESEARCH)

internal fun ToolServiceItem.pausedByWebAccess(features: AppFeatureSettings): Boolean =
    !features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) && pluginPage() == PluginPage.SEARCH

@Composable
internal fun PluginPageEntry(page: PluginPage, detail: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(
                when (page) {
                    PluginPage.SEARCH -> Icons.Rounded.Language
                    PluginPage.AMAZON -> Icons.Rounded.ShoppingCart
                    else -> Icons.Rounded.Psychology
                },
                null,
                Modifier.size(26.dp)
            )
            Column(Modifier.weight(1f)) {
                Text(page.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (page == PluginPage.ASSIST) PluginStage("ALPHA")
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            Text("›", style = MaterialTheme.typography.headlineSmall)
        }
    }
}

internal enum class ToolkitFilter(val label: String) { ALL("All"), ENABLED("Enabled"), PLUGINS("Plugins"), MCP("Remote MCP") }
internal enum class ToolkitSort(val label: String) { NAME("Name A–Z"), ENABLED("Enabled first"), SETUP("Needs setup first") }

internal enum class WorkspacePlugin(val title: String, val keywords: String) {
    GATEWAY("Gateway", "Windows PC pairing"),
    LOCAL("Local Models", "Local AI Engine on-device offline QNN LiteRT-LM LiteLM GGUF llama.cpp GenieX"),
    ULTRA("Ultra mode", "Multi-agent intelligence")
}

internal fun sortedWorkspacePlugins(
    features: AppFeatureSettings,
    engineAvailable: Boolean,
    query: String,
    filter: ToolkitFilter,
    sort: ToolkitSort
): List<WorkspacePlugin> {
    if (filter == ToolkitFilter.MCP) return emptyList()
    val words = query.trim().split(Regex("\\s+"))
    val matches = WorkspacePlugin.entries.filter { plugin ->
        val terms = "${plugin.title} ${plugin.keywords}"
        (filter != ToolkitFilter.ENABLED || plugin.enabled(features)) && words.all { terms.contains(it, ignoreCase = true) }
    }
    val names = compareBy<WorkspacePlugin> { it.title }
    fun needsSetup(plugin: WorkspacePlugin): Boolean = when (plugin) {
        WorkspacePlugin.GATEWAY -> features.gatewayPluginEnabled && features.gatewayVerifiedConnections.isEmpty()
        WorkspacePlugin.LOCAL -> features.localModelsEnabled && !engineAvailable
        WorkspacePlugin.ULTRA -> false
    }
    return when (sort) {
        ToolkitSort.NAME -> matches.sortedWith(names)
        ToolkitSort.ENABLED -> matches.sortedWith(compareByDescending<WorkspacePlugin> { it.enabled(features) }.then(names))
        ToolkitSort.SETUP -> matches.sortedWith(compareByDescending<WorkspacePlugin> { needsSetup(it) }.then(names))
    }
}

internal fun WorkspacePlugin.enabled(features: AppFeatureSettings): Boolean = when (this) {
    WorkspacePlugin.GATEWAY -> features.gatewayPluginEnabled
    WorkspacePlugin.LOCAL -> features.localModelsEnabled
    WorkspacePlugin.ULTRA -> features.ultraIntelligenceEnabled
}

internal fun sortedToolServices(
    services: List<ToolServiceItem>,
    query: String,
    filter: ToolkitFilter,
    sort: ToolkitSort,
    enabled: (ToolServiceItem) -> Boolean,
    needsSetup: (ToolServiceItem) -> Boolean
): List<ToolServiceItem> {
    val words = query.trim()
    val matching = services.filter { service ->
        val entry = when (service.id) {
            ToolPluginId.TRIPO -> tripoEntry
            batchEntry.key -> batchEntry
            ToolPluginId.DEEP_RESEARCH -> researchEntry
            else -> null
        }
        val synonyms = when (service.id) {
            ToolPluginId.TRIPO -> "Tripo 3D plugin Tripo API key multi-view mesh GLB 3D Studio"
            batchEntry.key -> "OpenRouter Batch Mode plugin Batch processing Batch plugin Batches"
            ToolPluginId.WEB_SEARCH -> "Web Search"
            ToolPluginId.DEEP_RESEARCH -> "Deep Research Mode plugin Research Chat Research plugin"
            ToolPluginId.CRAWLERS -> "Web Intelligence Crawl sites"
            ToolPluginId.READ_URL -> "Web Pages Read pages"
            ToolPluginId.AMAZON_FREE -> "Amazon Research Free"
            ToolPluginId.AMAZON_SEARCH -> "Amazon Search"
            else -> ""
        }
        val included = when (filter) {
            ToolkitFilter.ALL -> true
            ToolkitFilter.ENABLED -> enabled(service)
            ToolkitFilter.PLUGINS -> service.hasPlugin
            ToolkitFilter.MCP -> service.hasMcp
        }
        if (!included) return@filter false
        words.isEmpty() ||
            (entry != null && SettingsSearchRegistry.search(words, listOf(entry)).isNotEmpty()) ||
            (listOf(service.definition.displayName, service.definition.description, synonyms) + service.connections.map { "${it.name} ${it.alias}" } + service.packages.flatMap { it.preset.toolCapabilities }).any { it.contains(words, true) }
    }
    val names = compareBy<ToolServiceItem> { it.definition.displayName.lowercase(Locale.ROOT) }.thenBy { it.id }
    return when (sort) {
        ToolkitSort.NAME -> matching.sortedWith(names)
        ToolkitSort.ENABLED -> matching.sortedWith(compareByDescending<ToolServiceItem>(enabled).then(names))
        ToolkitSort.SETUP -> matching.sortedWith(compareByDescending<ToolServiceItem>(needsSetup).then(names))
    }
}

@Composable
internal fun ToolkitControls(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: ToolkitFilter,
    onFilterChange: (ToolkitFilter) -> Unit,
    sort: ToolkitSort,
    onSortChange: (ToolkitSort) -> Unit,
    showFilters: Boolean = true
) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            query,
            onQueryChange,
            label = { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_search_plugins)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (showFilters) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolkitFilter.entries.forEach { option ->
                    FilterChip(selected = option == filter, onClick = { onFilterChange(option) }, label = { Text(option.label) })
                }
            }
        }
        dev.chungjungsoo.gptmobile.presentation.common.DetailsSection(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_sort_filter)) {
            Box {
                OutlinedButton(onClick = { menu = true }) {
                    Icon(Icons.Rounded.Sort, null, Modifier.size(18.dp))
                    Text(sort.label, Modifier.padding(horizontal = 8.dp))
                    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    ToolkitSort.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(option.label) }, onClick = {
                            onSortChange(option)
                            menu = false
                        })
                    }
                }
            }
        }
    }
}

@Composable
internal fun ToolServiceIcon(definition: ToolServiceDefinition, modifier: Modifier = Modifier) {
    val icon = when (definition.iconName) {
        "voice" -> Icons.Rounded.Mic
        "delegation" -> Icons.Rounded.Psychology
        "memory" -> Icons.Rounded.Memory
        "schedule" -> Icons.Rounded.Schedule
        "calculator" -> Icons.Rounded.Calculate
        "folder" -> Icons.Rounded.FolderOpen
        "batch" -> Icons.Rounded.Layers
        "tripo" -> Icons.Rounded.ViewInAr
        "web" -> Icons.Rounded.Language
        "search", "perplexity" -> Icons.Rounded.Search
        "location", "refuge", "toronto", "tomtom", "arcgis", "foursquare", "openrouteservice" -> Icons.Rounded.LocationOn
        "mcp" -> Icons.Rounded.Hub
        "shopping" -> Icons.Rounded.ShoppingCart
        "news" -> Icons.Rounded.Newspaper
        "airbnb" -> Icons.Rounded.Home
        else -> Icons.Rounded.Extension
    }
    Surface(modifier.size(46.dp), shape = RoundedCornerShape(15.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val drawable = if (definition.iconName == "github") dev.chungjungsoo.gptmobile.R.drawable.ic_github_outline else McpBrandAssets.drawableFor(definition.iconName)
            if (drawable != null) {
                Icon(painterResource(drawable), null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
            } else {
                Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun ToolServiceCard(
    service: ToolServiceItem,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    status: String,
    required: List<String> = emptyList(),
    toggleEnabled: Boolean = true,
    showToggle: Boolean = true,
    content: @Composable () -> Unit
) {
    var expanded by rememberSaveable(service.id) { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = if (expanded) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolServiceIcon(service.definition, Modifier.clickable { expanded = !expanded })
                Column(Modifier.weight(1f).clickable { expanded = !expanded }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(service.definition.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    when (service.id) {
                        batchEntry.key, ToolPluginId.LOCAL_MEMORY -> PluginStage("BETA")
                        ToolPluginId.DEEP_RESEARCH -> PluginStage("ALPHA")
                    }
                    Text(status, style = MaterialTheme.typography.labelMedium, color = if (checked && toggleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (showToggle) {
                    Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = toggleEnabled, modifier = Modifier.semantics { contentDescription = service.definition.displayName })
                }
            }
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        expanded -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_close)
                        required.isNotEmpty() -> required.first()
                        else -> service.definition.description
                    },
                    Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (!expanded && required.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(48.dp)) {
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "Collapse ${service.definition.displayName}" else "Expand ${service.definition.displayName}")
                }
            }
            AnimatedVisibility(expanded) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(service.definition.description, style = MaterialTheme.typography.bodyMedium)
                    if (required.isNotEmpty()) Text(required.joinToString("\n"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    content()
                }
            }
        }
    }
}
