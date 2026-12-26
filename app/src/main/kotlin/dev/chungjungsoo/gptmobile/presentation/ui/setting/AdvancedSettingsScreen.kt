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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.presentation.common.LocalSettingSearchFocus
import dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.designsystem.AppShapes
import dev.chungjungsoo.gptmobile.presentation.designsystem.AppSpacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedSettingsScreen(
    viewModel: SettingViewModelV2,
    onNavigationClick: () -> Unit,
    modifier: Modifier = Modifier,
    initialFocus: String = ""
) {
    val settings by viewModel.featureSettings.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val groups = remember { AppFeature.entries.filterNot { it in setOf(AppFeature.OPENROUTER_BATCH, AppFeature.LOCAL_ASSIST) }.groupBy(SettingsSearchRegistry::group) }
    val categories = remember { listOf("Privacy & Storage", "Performance", "Questions", "New Chat", "Visual Intelligence") + groups.keys }
    var category by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val back = { if (category.isEmpty()) onNavigationClick() else category = "" }
    androidx.activity.compose.BackHandler(enabled = category.isNotEmpty(), onBack = back)
    val labels = mapOf(
        "Privacy & Storage" to "Device lock, screenshots and cleanup",
        "Questions" to "How often Nexus asks for clarification",
        "Performance" to "Smart Readiness and model warmup",
        "New Chat" to "Model pricing and discovery",
        "Visual Intelligence" to "Charts, diagrams, gestures and accessibility"
    )
    LaunchedEffect(initialFocus) {
        category = when {
            initialFocus.startsWith("privacy") -> "Privacy & Storage"
            initialFocus == "question-frequency" -> "Questions"
            initialFocus == "visual-intelligence" -> "Visual Intelligence"
            initialFocus == "smart-readiness" -> "Performance"
            else -> AppFeature.entries.firstOrNull { it.name == initialFocus }?.let(SettingsSearchRegistry::group) ?: category
        }
    }
    LaunchedEffect(category, initialFocus) {
        val index = groups[category].orEmpty().indexOfFirst { it.name == initialFocus }.coerceAtLeast(0)
        listState.scrollToItem(index)
    }
    CompositionLocalProvider(LocalSettingSearchFocus provides initialFocus.substringAfter(':', "")) {
        Scaffold(modifier = modifier.fillMaxSize(), topBar = {
            TopAppBar(title = { Text(category.ifEmpty { stringResource(R.string.settings_advanced) }) }, navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.go_back)) }
            })
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (category.isEmpty()) {
                    androidx.compose.material3.OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpacing.large),
                        singleLine = true,
                        shape = AppShapes.card,
                        label = { Text("Find a setting") }
                    )
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(AppSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.small)
                ) {
                    when (category) {
                        "" -> {
                            val matches = categories.distinct().filter { group ->
                                val content = group + " " + labels[group].orEmpty() + " " + groups[group].orEmpty().joinToString(" ") { it.title + " " + it.description }
                                query.trim().split(" ").all { content.contains(it, ignoreCase = true) }
                            }
                            if (matches.isEmpty()) item { Text("No settings found. Try a shorter search.") }
                            matches.forEachIndexed { index, group ->
                                item(key = group) {
                                    Card(onClick = { category = group }, shape = AppShapes.card, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                                        Row(Modifier.fillMaxWidth().padding(AppSpacing.large), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.large)) {
                                            Text((index + 1).toString().padStart(2, '0'), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                            Column(Modifier.weight(1f)) {
                                                Text(group, style = MaterialTheme.typography.titleMedium)
                                                Text(labels[group] ?: groups[group].orEmpty().take(2).joinToString(" · ") { it.title }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text("›", style = MaterialTheme.typography.titleLarge)
                                        }
                                    }
                                }
                            }
                        }
                        "Privacy & Storage" -> item(key = "privacy") { SettingsPanel("Privacy & Storage") { PrivacyStoragePanel(embedded = true) } }
                        "Questions" -> item(key = "question-frequency") {
                            QuestionFrequencyPanel(settings.questionFrequency, viewModel::updateQuestionFrequency)
                        }
                        "Performance" -> item(key = "smart-readiness") { SmartReadinessPanel(settings.readiness, viewModel) }
                        "Visual Intelligence" -> item(key = "visual-intelligence") { VisualIntelligenceSettingsPanel() }
                        "New Chat" -> item(key = "price-actions") { SettingsPanel("Pricing & Discovery") { NewChatInsightsSettingsPanel() } }
                        else -> groups[category].orEmpty().forEach { feature ->
                            item(key = feature.name) {
                                Card(
                                    modifier = Modifier.fillMaxWidth().testTag("setting_${feature.name}"),
                                    shape = AppShapes.card,
                                    colors = CardDefaults.cardColors(containerColor = if (initialFocus == feature.name) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                                ) {
                                    Row(Modifier.padding(AppSpacing.large), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
                                        Column(Modifier.weight(1f)) {
                                            Text(feature.title, style = MaterialTheme.typography.bodyLarge)
                                            Text(feature.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Switch(
                                            checked = settings.withFeature(feature, true) == settings,
                                            onCheckedChange = { viewModel.updateFeature(feature, it) },
                                            enabled = feature != AppFeature.PARALLEL_SEARCH,
                                            modifier = Modifier.semantics { contentDescription = feature.title }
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

@Composable
private fun SmartReadinessPanel(settings: dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings, viewModel: SettingViewModelV2) {
    var expanded by remember { mutableStateOf(false) }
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
