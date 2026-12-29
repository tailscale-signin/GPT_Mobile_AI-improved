package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.common.DetailsSection

internal enum class WebSection(val title: String) {
    OVERVIEW("Overview"),
    ULTRA("Ultra search"),
    CRAWLING("Crawling"),
    SOURCES("Sources")
}

@Composable
private fun PluginHeader(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(
            Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainerHigh)),
            RoundedCornerShape(26.dp)
        ).toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(summary, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(checked, null)
    }
}

@Composable
private fun SearchChoice(label: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, null)
    }
}

@Composable
internal fun WebSearchPage(
    features: AppFeatureSettings,
    viewModel: ToolConnectionsViewModel,
    test: ToolConnectionHealth?,
    section: WebSection,
    onSection: (WebSection) -> Unit,
    onConfigure: (String) -> Unit,
    onAmazon: () -> Unit,
    onCatalog: () -> Unit
) {
    val access = features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS)
    val search = features.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()
    val crawler = features.pluginExecution[ToolPluginId.CRAWLERS] ?: PluginExecutionSettings()
    val read = features.savedToolPluginState(ToolPluginId.READ_URL)
    val crawl = features.savedToolPluginState(ToolPluginId.CRAWLERS)
    PluginHeader(
        "Use Web Search",
        if (access) {
            "Controls search, page reading, crawlers, Deep Research, News, Airbnb and Google Places across profiles. Amazon and GitHub have separate controls."
        } else {
            "Web sources are paused across profiles. Your choices are saved. Amazon and GitHub have separate controls."
        },
        access
    ) { viewModel.setPluginEnabled(ToolPluginId.WEB_ACCESS, it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WebSection.entries.forEach { tab ->
            FilterChip(tab == section, onClick = { onSection(tab) }, label = { Text(tab.title) })
        }
    }
    when (section) {
        WebSection.OVERVIEW -> {
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchChoice("Built-in DuckDuckGo", "Connected search engines have separate switches.", features.savedToolPluginState(ToolPluginId.WEB_SEARCH)) {
                        viewModel.setPluginEnabled(ToolPluginId.WEB_SEARCH, it)
                    }
                    SearchChoice(
                        "Free photo search",
                        "Search Brave, Google Images, Bing, DuckDuckGo, Google Custom Search and Qwant using public keywords. No API key or paid fallback.",
                        search.freePhotoSearch
                    ) {
                        viewModel.changePluginOption(ToolPluginId.WEB_SEARCH) { config -> config.copy(freePhotoSearch = it) }
                    }
                    SearchChoice("Read pages", "Open links and extract text", read) { viewModel.setPluginEnabled(ToolPluginId.READ_URL, it) }
                    SearchChoice("Crawl sites", "Follow links and collect evidence", crawl) { viewModel.setPluginEnabled(ToolPluginId.CRAWLERS, it) }
                    AnimatedVisibility(crawl && !read) {
                        Text("The built-in crawler needs Read pages. An approved external reader can still be used.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Text("SafeSearch", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchSafeSearch.entries.forEach { mode ->
                    FilterChip(
                        search.searchSafeSearch == mode,
                        onClick = { viewModel.changePluginOption(ToolPluginId.WEB_SEARCH) { it.copy(searchSafeSearch = mode) } },
                        label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    )
                }
            }
            Text("Strict skips engines that cannot filter results. Each profile controls its own sources.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { onConfigure(ToolPluginId.WEB_SEARCH) }, modifier = Modifier.fillMaxWidth()) {
                Text("Search preferences · ${search.searchResults} results per engine")
            }
            TextButton(onClick = { onConfigure(ToolPluginId.READ_URL) }) { Text("Page reading and links") }
            OutlinedButton(
                onClick = viewModel::testBuiltInWebSearch,
                enabled = features.isToolPluginEnabled(ToolPluginId.WEB_SEARCH) && test?.status != ToolConnectionHealthStatus.CHECKING
            ) { Text("Test Web Search") }
            Text(test?.message ?: "Sends a sample search for Toronto Public Library to DuckDuckGo.", style = MaterialTheme.typography.bodySmall)
        }
        WebSection.ULTRA -> {
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchPowerPreview(search, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA)
                    OutlinedButton(onClick = { onConfigure(ToolPluginId.WEB_SEARCH) }) { Text("Search settings") }
                    OutlinedButton(onClick = { onConfigure(ToolPluginId.CRAWLERS) }) { Text("Readers and limits") }
                }
            }
        }
        WebSection.CRAWLING -> {
            Text("Crawl limits", style = MaterialTheme.typography.titleMedium)
            Text("Up to ${crawler.crawlerMaxPages} pages · Link depth ${crawler.crawlerMaxDepth}", style = MaterialTheme.typography.bodyLarge)
            Text("Individual profiles may have lower limits. Select permitted readers and a processing profile before starting a crawl.", style = MaterialTheme.typography.bodySmall)
            SearchChoice("Built-in reader", "HTML, PDF and Office files", crawler.crawlerNative) {
                viewModel.changePluginOption(ToolPluginId.CRAWLERS) { current -> current.copy(crawlerNative = it) }
            }
            if (!read && crawler.crawlerNative) {
                TextButton(onClick = { viewModel.setPluginEnabled(ToolPluginId.READ_URL, true) }) { Text("Enable page reading for the built-in reader") }
            }
            OutlinedButton(onClick = { onConfigure(ToolPluginId.CRAWLERS) }, modifier = Modifier.fillMaxWidth()) { Text("Readers, Gateway and limits") }
            CrawlerJobsPanel()
        }
        WebSection.SOURCES -> {
            Text("Sources and connections", style = MaterialTheme.typography.titleMedium)
            Text("Choose engines for each AI profile. Amazon has separate access and can work without a key.", style = MaterialTheme.typography.bodySmall)
            PluginPageEntry(PluginPage.AMAZON, "Products, prices and saved history", onAmazon)
            OutlinedButton(onClick = onCatalog, modifier = Modifier.fillMaxWidth()) { Text("Browse more sources") }
        }
    }
}

@Composable
internal fun AmazonPluginPage(
    features: AppFeatureSettings,
    state: ToolConnectionsViewModel.ToolConnectionsUiState,
    viewModel: ToolConnectionsViewModel,
    onConfigure: (String) -> Unit,
    onAddKey: () -> Unit,
    onAddMcp: () -> Unit
) {
    val free = features.isToolPluginEnabled(ToolPluginId.AMAZON_FREE)
    val automatic = features.isToolPluginEnabled(ToolPluginId.AMAZON_SEARCH)
    val enabled = features.isToolPluginEnabled(ToolPluginId.AMAZON_ACCESS)
    val savedKey = state.connections.any {
        it.type == ToolConnectionType.AMAZON_SERPAPI &&
            !it.secretRef.isNullOrBlank() &&
            features.isToolPluginEnabled(ToolPluginId.connection(it.connectionUid))
    }
    val config = features.pluginExecution[ToolPluginId.AMAZON_FREE] ?: PluginExecutionSettings()
    PluginHeader(
        "Use Amazon",
        when {
            automatic && !free -> "Connected providers only. Select Automatic to allow free fallback."
            automatic && savedKey -> "SerpApi connection saved · Public pages if the key is unavailable"
            free -> "Free public search · No API key needed"
            features.savedToolPluginState(ToolPluginId.AMAZON_SEARCH) -> "Off · Turning on resumes your connected providers. Provider charges may apply."
            else -> "Off · Start with free public pages. Choose which AI profiles can use Amazon separately."
        },
        enabled,
        viewModel::setAmazonEnabled
    )
    if (enabled) {
        Text("Search method", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(automatic && free, onClick = { viewModel.setAmazonMethod(true) }, label = { Text("Automatic") })
            FilterChip(free && !automatic, onClick = { viewModel.setAmazonMethod(false) }, label = { Text("Free only") })
        }
        Text("Automatic may use your SerpApi allowance. Without an available key, approved public pages are used. Choose Amazon in each AI profile to grant access.", style = MaterialTheme.typography.bodySmall)
        if (free) {
            OutlinedButton(onClick = { onConfigure(ToolPluginId.AMAZON_FREE) }, modifier = Modifier.fillMaxWidth()) {
                Text("Public store · ${config.amazonMarketplace} · ${config.amazonDailyRequests} requests/day")
            }
            val health = state.connectionHealth[ToolPluginId.AMAZON_FREE]
            TextButton(onClick = viewModel::testAmazonFreeSearch, enabled = health?.status != ToolConnectionHealthStatus.CHECKING) {
                Text("Test free search")
            }
            Text(health?.message ?: "Public pages may be blocked. Your saved prices remain available in product history.", style = MaterialTheme.typography.bodySmall)
        }
    }
    DetailsSection("Optional connections") {
        Text("SerpApi and Amazon MCP servers require Automatic and separate profile permission. Individual store overrides are preserved.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onAddKey) { Text("Add SerpApi key") }
        TextButton(onClick = onAddMcp) { Text("Connect Jan Nafta MCP") }
        TextButton(onClick = { onConfigure(ToolPluginId.AMAZON_SEARCH) }) { Text("Connected store and freshness") }
    }
}
