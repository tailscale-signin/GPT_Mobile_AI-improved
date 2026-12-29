package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.presentation.common.LocalSettingSearchFocus
import dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.designsystem.AppShapes
import dev.chungjungsoo.gptmobile.presentation.designsystem.AppSpacing

internal fun visibleAdvancedKeys(settings: AppFeatureSettings): Set<String> = buildSet {
    addAll(listOf("privacy", "appearance", "glass", "question-frequency", "visual-intelligence", "price-actions"))
    addAll(
        listOf(
            AppFeature.DEVICE_LOCATION, AppFeature.COMPACT_CHAT_LIST, AppFeature.SMOOTH_STREAMING,
            AppFeature.CENTER_UNREAD, AppFeature.MESSAGE_TIMESTAMPS, AppFeature.QUEUED_FOLLOW_UPS,
            AppFeature.AUTOMATIC_TITLES, AppFeature.SHOW_REASONING, AppFeature.SMART_SUGGESTIONS,
            AppFeature.BACKGROUND_GENERATION, AppFeature.RESPONSE_NOTIFICATIONS
        ).map { it.name }
    )
    if (settings.ultraIntelligenceEnabled) add("ultra")
}

private data class AdvancedSection(val title: String, val summary: String, val icon: ImageVector)

private val advancedSections = listOf(
    AdvancedSection("Privacy & storage", "Device lock, screenshots and tool access", Icons.Rounded.Security),
    AdvancedSection("Reading & appearance", "Themes, charts and motion", Icons.Rounded.Palette),
    AdvancedSection("Conversations", "New chats, questions, scores and prices", Icons.Rounded.ChatBubble),
    AdvancedSection("Background & alerts", "Background generation and notifications", Icons.Rounded.Notifications),
    AdvancedSection("Performance & models", "Ultra mode and agent profiles", Icons.Rounded.Memory),
    AdvancedSection("Search & research", "Engines, results and GitHub requests", Icons.Rounded.Search),
    AdvancedSection("Diagnostics", "Troubleshooting and runtime metrics", Icons.Rounded.Tune)
)

internal data class AdvancedTarget(
    val key: String,
    val title: String,
    val section: Int,
    val keywords: String,
    val feature: AppFeature? = null
)

internal val advancedTargets = buildList {
    add(AdvancedTarget("privacy", "Privacy & storage", 0, "biometric device lock screenshots cleanup storage"))
    add(AdvancedTarget("appearance", "Appearance", 1, "theme colours dark light gallery"))
    add(AdvancedTarget("glass", "Menus and popups", 1, "theme background blur transparent glass windows display"))
    add(AdvancedTarget("visual-intelligence", "Visual answers", 1, "visual intelligence graphs charts diagrams automatic frequency"))
    add(AdvancedTarget("question-frequency", "Question frequency", 2, "questions clarification prompts choices balanced"))
    add(AdvancedTarget("price-actions", "Pricing & discovery", 2, "new chat scores prices benchmark"))
    add(AdvancedTarget("ultra", "Ultra mode", 4, "Ultra 1.0 slider intelligence"))
    add(AdvancedTarget("smart-readiness", "Smart Readiness", 4, "preload cache memory typing latency warmup metered"))
    for (feature in AppFeature.entries) {
        val section = when (feature) {
            AppFeature.OPENROUTER_BATCH, AppFeature.LOCAL_ASSIST -> continue
            AppFeature.DEVICE_LOCATION, AppFeature.REMOTE_MCP, AppFeature.SHARED_TOOL_CALLS -> 0
            AppFeature.COMPACT_CHAT_LIST, AppFeature.SMOOTH_STREAMING, AppFeature.CENTER_UNREAD,
            AppFeature.RESPONSE_ANIMATION, AppFeature.EDGE_FADES, AppFeature.MESSAGE_TIMESTAMPS -> 1
            AppFeature.BACKGROUND_GENERATION, AppFeature.RESPONSE_NOTIFICATIONS -> 3
            AppFeature.LOCAL_MODEL_CACHE, AppFeature.QNN_AUTO_FALLBACK -> 4
            AppFeature.PARALLEL_SEARCH, AppFeature.DEDUPLICATE_SEARCH, AppFeature.REUSE_SEARCH,
            AppFeature.DEDUPLICATE_SEARCH_CONTENT, AppFeature.GITHUB_BLOB_CACHE, AppFeature.GITHUB_CONDITIONAL_READS -> 5
            AppFeature.DIAGNOSTICS, AppFeature.LOCAL_NATIVE_METRICS -> 6
            else -> 2
        }
        add(AdvancedTarget(feature.name, feature.title, section, feature.description + " " + SettingsSearchRegistry.group(feature), feature))
    }
}

internal fun advancedResults(query: String): List<AdvancedTarget> {
    val words = query.trim().split(Regex("\\s+"))
    return advancedTargets.filter { target ->
        val text = "${target.title} ${target.keywords} ${advancedSections[target.section].title}"
        words.all { text.contains(it, ignoreCase = true) }
    }.sortedByDescending { it.title.startsWith(query.trim(), ignoreCase = true) }
}

@Composable
private fun AdvancedLink(title: String, detail: String, icon: ImageVector, modifier: Modifier = Modifier, action: () -> Unit) {
    Card(onClick = action, modifier = modifier, shape = AppShapes.card, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(AppSpacing.large), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedSettingsScreen(
    viewModel: SettingViewModelV2,
    onNavigationClick: () -> Unit,
    modifier: Modifier = Modifier,
    initialFocus: String = "",
    ultraTeamContent: @Composable (AppFeatureSettings) -> Unit = { ModelDelegationSettingsPanel(settings = it) }
) {
    val settings by viewModel.featureSettings.collectAsStateWithLifecycle()
    val indexState = rememberLazyListState()
    val directUltra = initialFocus.substringBefore(':') == "ultra"
    var ultraOpen by rememberSaveable(initialFocus) { mutableStateOf(directUltra) }
    var focus by rememberSaveable(initialFocus) { mutableStateOf(if (directUltra) "" else initialFocus) }
    var query by rememberSaveable(initialFocus) { mutableStateOf(if (initialFocus == "overview") "Show overview" else "") }
    var appearanceTab by rememberSaveable { mutableStateOf<Int?>(null) }
    val visibleKeys = remember(settings.ultraIntelligenceEnabled) { visibleAdvancedKeys(settings) }
    val available = remember(visibleKeys) { advancedTargets.filter { it.key in visibleKeys } }
    val target = available.firstOrNull { it.key == focus.substringBefore(':') }
    val section = target?.section ?: focus.removePrefix("section-").toIntOrNull()?.takeIf { index -> available.any { it.section == index } }
    val back = { if (section == null) onNavigationClick() else focus = "" }
    androidx.activity.compose.BackHandler(enabled = section != null, onBack = back)
    val open: (String) -> Unit = { key ->
        when (key) {
            "ultra" -> ultraOpen = true
            "appearance" -> appearanceTab = 0
            "glass" -> appearanceTab = 2
            else -> focus = key
        }
    }
    val searchState = androidx.compose.runtime.key(query) { rememberLazyListState() }
    val sectionState = androidx.compose.runtime.key(section) {
        val controls = available.filter { it.section == section }
        rememberLazyListState(initialFirstVisibleItemIndex = controls.indexOf(target).coerceAtLeast(0))
    }
    // The page holds the only switch in Advanced settings. It stays open when the user turns Ultra off there.
    if (ultraOpen) {
        val close: () -> Unit = { if (directUltra) onNavigationClick() else ultraOpen = false }
        UltraIntelligenceScreen(settings, viewModel::setUltraIntelligenceEnabled, close, modifier) {
            ultraTeamContent(settings)
        }
        return
    }
    appearanceTab?.let { tab -> ThemeSettingsScreen(onDismiss = { appearanceTab = null }, initialTab = tab) }
    CompositionLocalProvider(LocalSettingSearchFocus provides focus.substringAfter(':', "")) {
        Scaffold(modifier = modifier.fillMaxSize(), topBar = {
            TopAppBar(title = { Text(if (section == null) stringResource(R.string.settings_advanced) else advancedSections[section].title) }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.go_back)) }
            })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (section == null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpacing.large),
                        singleLine = true,
                        shape = AppShapes.card,
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = if (query.isBlank()) {
                            null
                        } else {
                            { IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Clear search") } }
                        },
                        placeholder = { Text("Find a setting") }
                    )
                    // The lists leave Ultra out until it is on. A search by name still leads to its switch.
                    val matches = remember(query, visibleKeys) { advancedResults(query).filter { it.key in visibleKeys || it.key == "ultra" && query.contains("ult", ignoreCase = true) } }
                    LazyColumn(
                        state = if (query.isBlank()) indexState else searchState,
                        contentPadding = PaddingValues(AppSpacing.large),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.small)
                    ) {
                        if (query.isBlank()) {
                            item {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    listOf("appearance", "visual-intelligence").forEach { key ->
                                        val shortcut = advancedTargets.first { it.key == key }
                                        Card(onClick = { open(key) }, modifier = Modifier.weight(1f), shape = AppShapes.card, colors = CardDefaults.cardColors(containerColor = if (key == "appearance") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer)) {
                                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Icon(if (key == "appearance") Icons.Rounded.Palette else Icons.Rounded.BarChart, null)
                                                Text(shortcut.title, style = MaterialTheme.typography.titleSmall)
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "overview") { OverviewControl(settings.showSettingsOverview, viewModel::updateOverview) }
                            item { Text("On this device", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp)) }
                            advancedSections.forEachIndexed { index, group ->
                                if (available.any { it.section == index }) item(key = group.title) { AdvancedLink(group.title, group.summary, group.icon) { focus = "section-$index" } }
                            }
                        } else {
                            if (matchesOverview(query)) {
                                item(key = "overview") { OverviewControl(settings.showSettingsOverview, viewModel::updateOverview) }
                            } else if (matches.isEmpty()) {
                                item { Text("No settings found. Try a shorter search.") }
                            }
                            matches.forEach { match ->
                                val group = advancedSections[match.section]
                                item(key = match.key) { AdvancedLink(match.title, group.title, group.icon, Modifier.testTag("result_${match.key}")) { open(match.key) } }
                            }
                        }
                    }
                } else {
                    val controls = remember(section, available) { available.filter { it.section == section } }
                    LazyColumn(state = sectionState, contentPadding = PaddingValues(AppSpacing.large), verticalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
                        controls.forEach { control ->
                            item(key = control.key) {
                                when (control.key) {
                                    "privacy" -> SettingsPanel("Privacy & Storage") { PrivacyStoragePanel(embedded = true) }
                                    "question-frequency" -> QuestionFrequencyPanel(settings.questionFrequency, viewModel::updateQuestionFrequency)
                                    "smart-readiness" -> SmartReadinessPanel(settings.readiness, viewModel)
                                    "ultra" -> AdvancedLink(control.title, stringResource(R.string.ultra_slider_enable_hint), Icons.Rounded.Memory) { open(control.key) }
                                    "visual-intelligence" -> VisualIntelligenceSettingsPanel()
                                    "price-actions" -> SettingsPanel("Pricing & Discovery") { NewChatInsightsSettingsPanel() }
                                    "appearance" -> AdvancedLink(control.title, "Themes and colours", Icons.Rounded.Palette) { open(control.key) }
                                    "glass" -> AdvancedLink(control.title, "Glass, blur and transparency", Icons.Rounded.Tune) { open(control.key) }
                                    else -> {
                                        val feature = checkNotNull(control.feature)
                                        val checked = settings.withFeature(feature, true) == settings
                                        Card(
                                            modifier = Modifier.fillMaxWidth().testTag("setting_${feature.name}"),
                                            shape = AppShapes.card,
                                            colors = CardDefaults.cardColors(containerColor = if (target == control) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                                        ) {
                                            Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = feature != AppFeature.PARALLEL_SEARCH, role = Role.Switch, onValueChange = { viewModel.updateFeature(feature, it) }).padding(AppSpacing.large), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(feature.title, style = MaterialTheme.typography.titleMedium)
                                                    Text(feature.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                if (feature == AppFeature.PARALLEL_SEARCH) {
                                                    Text("Always on", style = MaterialTheme.typography.labelMedium)
                                                } else {
                                                    Switch(checked = checked, onCheckedChange = null)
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
        }
    }
}

@Composable
private fun SmartReadinessPanel(settings: dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings, viewModel: SettingViewModelV2) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SettingsPanel("Smart Readiness") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Prepare selected models", Modifier.weight(1f))
            SettingsHelpIcon("Balanced mode starts preparing selected provider connections when you open a saved chat. Minimal mode waits for typing before warming connections. Draft text stays on your device.", title = "Smart Readiness")
            Switch(settings.enabled, { enabled -> viewModel.updateReadiness { it.copy(enabled = enabled) } })
        }
        androidx.compose.material3.TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide options" else "Options") }
        if (expanded) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Predict memory while typing", Modifier.weight(1f))
                SettingsHelpIcon("Read-only, on-device lexical preview. Drafts are not sent to a model or saved by readiness. Existing memory privacy still applies.", title = "Memory preview")
                Switch(settings.predictMemory, { enabled -> viewModel.updateReadiness { it.copy(predictMemory = enabled) } }, enabled = settings.enabled)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("OpenAI prompt cache routing", Modifier.weight(1f))
                SettingsHelpIcon("Send a temporary, random routing key with supported OpenAI requests so repeated prefixes in a saved chat can share a cache. Private and temporary chats are excluded. This leaves provider retention settings unchanged.", title = "OpenAI prompt cache routing")
                Switch(settings.routeOpenAiPromptCache, { enabled -> viewModel.updateReadiness { it.copy(routeOpenAiPromptCache = enabled) } }, enabled = settings.enabled)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Warm on metered networks", Modifier.weight(1f))
                Switch(settings.warmMeteredNetworks, { enabled -> viewModel.updateReadiness { it.copy(warmMeteredNetworks = enabled) } }, enabled = settings.enabled)
            }
            dev.chungjungsoo.gptmobile.data.readiness.PreparationStrategy.entries.forEach { strategy ->
                androidx.compose.material3.FilterChip(settings.strategy == strategy, { viewModel.updateReadiness { it.copy(strategy = strategy) } }, label = { Text(if (strategy == dev.chungjungsoo.gptmobile.data.readiness.PreparationStrategy.BALANCED) "Balanced" else "Minimal resources") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Discover remote tools when needed", Modifier.weight(1f))
                Switch(settings.lazyCatalogues, { enabled -> viewModel.updateReadiness { it.copy(lazyCatalogues = enabled) } })
            }
            androidx.compose.material3.TextButton(onClick = { viewModel.updateReadiness { it.copy(cacheGeneration = it.cacheGeneration + 1) } }) { Text("Clear readiness cache") }
        }
    }
}

@Composable
internal fun QuestionFrequencyPanel(value: QuestionFrequency, onChange: (QuestionFrequency) -> Unit) {
    SettingsPanel("Question frequency") {
        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
            QuestionFrequency.entries.forEach { choice ->
                androidx.compose.material3.FilterChip(
                    selected = choice == value,
                    onClick = { onChange(choice) },
                    label = { Text(choice.label) },
                    modifier = Modifier.testTag("questions_${choice.name}")
                )
            }
            Text(value.summary, style = MaterialTheme.typography.bodyMedium)
            Text("Required approvals stay on for every setting.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun matchesOverview(query: String): Boolean =
    query.isNotBlank() && query.trim().split(Regex("\\s+")).all { "Show overview settings home summary dashboard".contains(it, ignoreCase = true) }

@Composable
private fun OverviewControl(enabled: Boolean, update: (Boolean) -> Unit) {
    SettingsPanel("Settings") {
        Row(
            Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = update).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Show overview", style = MaterialTheme.typography.titleMedium)
                Text("Show a customizable summary at the top of Settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = enabled, onCheckedChange = null)
        }
    }
}
