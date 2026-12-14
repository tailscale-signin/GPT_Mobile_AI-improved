package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerProfileResolver
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.CrawlerProcessingStrategy
import dev.chungjungsoo.gptmobile.data.model.effectiveCrawlerIntelligence
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.pricing.PriceFreshness
import dev.chungjungsoo.gptmobile.data.pricing.formatRate
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

@Composable
internal fun CrawlerIntelligenceSettingsPanel(
    settings: CrawlerIntelligenceSettings,
    features: AppFeatureSettings,
    onChange: (CrawlerIntelligenceSettings) -> Unit,
    primaryUid: String? = null,
    limits: CrawlerIntelligenceSettings? = null,
    onValidityChanged: (Boolean) -> Unit = {},
    viewModel: CrawlerIntelligenceSettingsViewModel = hiltViewModel()
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val profileChoices = remember(profiles) { crawlerSavedProfileChoices(profiles.map { RetrievalProfileItem(it.uid, it.name, it.model, it.enabled) }) }
    val choicesByUid = remember(profileChoices) { profileChoices.associateBy { it.selection?.profileUid } }
    val pickerProfiles = remember(profiles, profileChoices) {
        profileChoices.mapNotNull { choice ->
            val uid = choice.selection?.profileUid ?: return@mapNotNull null
            profiles.firstOrNull { it.uid == uid }?.copy(name = choice.label)
        }
    }
    val prices by viewModel.pricing.state.collectAsStateWithLifecycle()
    val connections by viewModel.connections.collectAsStateWithLifecycle()
    val draft = settings.normalized()
    val current = limits?.let { effectiveCrawlerIntelligence(it, draft) } ?: draft
    val primary = profiles.firstOrNull { it.uid == primaryUid }
    val selected = CrawlerProfileResolver.resolve(current, profiles, primary)
    val editable = current.isSupported
    val maxWorkers = limits?.acquisitionWorkers?.coerceIn(1, 8) ?: 8
    val maxSlots = limits?.inferenceSlots?.coerceIn(1, 2) ?: 2
    val maxPages = limits?.maxPages?.coerceIn(1, 100) ?: 100
    var budgetText by remember { mutableStateOf(crawlerUsd(current.cloudBudgetMicros).removePrefix("$")) }
    var publishedBudget by remember { mutableStateOf(current.cloudBudgetMicros) }
    LaunchedEffect(current.cloudBudgetMicros) {
        if (current.cloudBudgetMicros != publishedBudget) budgetText = crawlerUsd(current.cloudBudgetMicros).removePrefix("$")
        publishedBudget = current.cloudBudgetMicros
    }
    val parsedBudget = crawlerBudgetMicros(budgetText)
    val validBudget = parsedBudget != null && (limits == null || parsedBudget <= limits.cloudBudgetMicros)
    LaunchedEffect(validBudget) { onValidityChanged(validBudget) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            Modifier.fillMaxWidth().background(
                Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primaryContainer.copy(alpha = .75f), MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .35f))),
                RoundedCornerShape(20.dp)
            ).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.TravelExplore, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Crawler Intelligence", style = MaterialTheme.typography.titleMedium)
                Text("Dedicated research processing", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(current.enabled, { onChange(draft.copy(enabled = it)) }, enabled = editable && limits?.enabled != false, modifier = Modifier.testTag("crawler_intelligence_enabled"))
        }
        if (!editable) {
            Text("These crawler settings require a newer app. They are preserved and inactive.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        SettingsPanel("AI configuration") {
            CrawlerSettingSwitch("Deterministic processing only", "Extract text and retain sources without AI inference.", current.deterministicOnly, editable && limits?.deterministicOnly != true) { onChange(draft.copy(deterministicOnly = it)) }
            DelegateModelDropdown(
                profiles = pickerProfiles,
                selectedProfileUid = current.defaultProfileUid.orEmpty(),
                enabled = editable && current.enabled && !current.deterministicOnly,
                onSelected = { onChange(draft.copy(defaultProfileUid = it?.uid)) },
                roleLabel = "Default AI profile",
                automaticLabel = selected.worker?.takeIf { current.defaultProfileUid == null }?.let { "Gateway · ${it.name}" } ?: "Gateway · saved profile",
                testTag = "crawler_default_profile",
                blockedReason = { profile ->
                    when {
                        !profile.enabled -> "Profile disabled"
                        choicesByUid[profile.uid]?.selectable != true -> "Saved profile identity is ambiguous"
                        profile.model.isBlank() -> "Choose a model in this profile"
                        !CrawlerProfileResolver.eligible(profile, current, primary) -> "Unavailable under the current crawler permissions"
                        else -> null
                    }
                }
            )
            selected.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            selected.worker?.let { profile ->
                Text("${profile.compatibleType.name.replace('_', ' ')} · ${profile.model}", style = MaterialTheme.typography.bodySmall)
                val price = viewModel.pricing.resolve(profile, features, prices.entries, System.currentTimeMillis())
                Text(
                    if (price == null) {
                        "Inference price unavailable. Paid processing requires a verified quote on the Gateway."
                    } else {
                        "${price.currency} ${formatRate(price.inputPerMillion)} input / ${formatRate(price.outputPerMillion)} output per million tokens" + if (price.freshness(System.currentTimeMillis()) == PriceFreshness.STALE) " · older saved quote" else ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!profile.isPrivateDestination()) Text("Paid processing uses this profile's matching registration and verified price on the Gateway.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            selected.gateway?.let { profile ->
                val observation = connections[profile.uid]?.takeIf { it.profile == profile }
                Text(observation?.message ?: "Connection not checked", style = MaterialTheme.typography.bodySmall)
                selected.worker?.takeIf { !it.isPrivateDestination() }?.let { worker ->
                    if (observation?.capabilitiesKnown == true) {
                        Text(if (worker.uid in observation.cloudProfiles) "Cloud profile registration observed. Generation remains unverified." else "This cloud profile is not registered on the selected Gateway.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                observation?.observedAt?.takeIf { it > 0 }?.let { time ->
                    Text("Checked ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(time))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { viewModel.checkConnection(profile) }, enabled = observation?.checking != true && editable) { Text("Check Gateway") }
            }
            DelegateModelDropdown(
                profiles = pickerProfiles,
                selectedProfileUid = current.fallbackProfileUid.orEmpty(),
                enabled = editable && current.enabled && !current.deterministicOnly,
                onSelected = { onChange(draft.copy(fallbackProfileUid = it?.uid)) },
                roleLabel = "Fallback AI profile",
                automaticLabel = "None",
                testTag = "crawler_fallback_profile",
                blockedReason = { profile ->
                    if (choicesByUid[profile.uid]?.selectable != true) {
                        "Saved profile is disabled or ambiguous"
                    } else if (profile.uid == selected.worker?.uid) {
                        "Already selected as the main crawler profile"
                    } else if (!CrawlerProfileResolver.eligible(profile, current, primary)) {
                        "Unavailable under the current crawler permissions"
                    } else {
                        null
                    }
                }
            )
            Text("Only an explicitly selected fallback may be used. A disconnected Gateway never selects a cloud model.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsPanel("Processing strategy") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CrawlerProcessingStrategy.entries.forEach { strategy ->
                    FilterChip(selected = current.strategy == strategy, onClick = { onChange(draft.copy(strategy = strategy)) }, label = { Text(crawlerStrategyLabel(strategy)) }, enabled = editable, modifier = Modifier.weight(1f).testTag("crawler_strategy_${strategy.name}"))
                }
            }
            Text(crawlerStrategyDescription(current.strategy), style = MaterialTheme.typography.bodySmall)
            Text("This choice is independent of the chat's Instant–Pro setting.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsPanel("Performance") {
            CrawlerSettingSlider("Acquisition workers", current.acquisitionWorkers.coerceAtMost(maxWorkers), maxWorkers, editable) { onChange(draft.copy(acquisitionWorkers = it)) }
            CrawlerSettingSlider("Inference slots", current.inferenceSlots.coerceAtMost(maxSlots), maxSlots, editable) { onChange(draft.copy(inferenceSlots = it)) }
            CrawlerSettingSlider("Maximum pages", current.maxPages.coerceAtMost(maxPages), maxPages, editable) { onChange(draft.copy(maxPages = it)) }
            Text("These are shared ceilings. Routine reads default to two workers and ten selected pages. Explicit deep crawling follows links within saved permissions.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CrawlerSettingSwitch("Stop when evidence is sufficient", "The page limit is a ceiling; useful coverage can finish earlier.", current.adaptiveEarlyStopping, editable) { onChange(draft.copy(adaptiveEarlyStopping = it)) }
        }
        SettingsPanel("Budget and evidence") {
            OutlinedTextField(
                value = budgetText,
                onValueChange = { value ->
                    budgetText = value.take(16)
                    crawlerBudgetMicros(budgetText)?.takeIf { limits == null || it <= limits.cloudBudgetMicros }?.let {
                        publishedBudget = it
                        onChange(draft.copy(cloudBudgetMicros = it))
                    }
                },
                label = { Text("Crawler AI helper budget · USD per research request") },
                supportingText = { Text(if (validBudget) "Shared helper inference and pending reservations on this Gateway. Search/crawler API fees, the main chat model and Retrieval Intelligence budgets are separate. Cloud processing also requires permission." else "Enter an amount from 0 to ${crawlerUsd(limits?.cloudBudgetMicros ?: 500_000)}.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                enabled = editable,
                isError = !validBudget,
                modifier = Modifier.fillMaxWidth().testTag("crawler_cloud_budget")
            )
            CrawlerSettingSwitch("Allow the selected cloud profile", "Requires current authorization, known pricing and remaining budget.", current.allowCloudProcessing, editable && limits?.allowCloudProcessing != false) { onChange(draft.copy(allowCloudProcessing = it)) }
            CrawlerSettingSwitch("Intelligent caching", "Reuse unchanged evidence within its freshness and permission scope.", current.caching, editable && limits?.caching != false) { onChange(draft.copy(caching = it)) }
            CrawlerSettingSwitch("Evidence verification", "Retain supporting passages, source identity and conflicts.", current.verification, editable && limits?.verification != true) { onChange(draft.copy(verification = it)) }
            Text("Interactive chat keeps priority. Interrupted jobs retain their checkpoints, subject to the conversation's privacy settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CrawlerSettingSwitch(title: String, detail: String, value: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange, enabled = enabled)
    }
}

@Composable
private fun CrawlerSettingSlider(label: String, value: Int, maximum: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    Column {
        Text("$label · $value", style = MaterialTheme.typography.labelLarge)
        if (maximum > 1) Slider(value.toFloat(), { onChange(kotlin.math.round(it).toInt()) }, enabled = enabled, valueRange = 1f..maximum.toFloat(), steps = maximum - 2)
    }
}
