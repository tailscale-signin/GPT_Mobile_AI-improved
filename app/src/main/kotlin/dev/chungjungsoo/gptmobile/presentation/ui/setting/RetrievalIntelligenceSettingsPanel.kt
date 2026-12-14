package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.input.KeyboardType
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import kotlin.math.roundToInt

@Composable
internal fun RetrievalIntelligenceSettingsPanel(
    title: String,
    settings: RetrievalIntelligenceSettings,
    profiles: List<PlatformV2>,
    onChange: (RetrievalIntelligenceSettings) -> Unit,
    onValidityChange: (Boolean) -> Unit,
    maxPageLimit: Int = 200,
    privateDocumentEvidence: Boolean = false
) {
    val profileItems = remember(profiles) { profiles.map { RetrievalProfileItem(it.uid, it.name, it.model, it.enabled) } }
    val choices = remember(profileItems) { retrievalProfileChoices(profileItems, allowNone = false) }
    val fallbacks = remember(profileItems) { retrievalProfileChoices(profileItems, allowNone = true) }
    var budgetText by remember { mutableStateOf(settings.cloudBudgetUsd()) }
    var strategyMenu by remember { mutableStateOf(false) }
    val validBudget = RetrievalIntelligenceSettings.parseCloudBudgetUsd(budgetText) != null
    val differentFallback = settings.fallbackProfile == null || settings.fallbackProfile != settings.defaultProfile
    LaunchedEffect(settings.cloudBudgetMicros) {
        if (RetrievalIntelligenceSettings.parseCloudBudgetUsd(budgetText) != settings.cloudBudgetMicros) budgetText = settings.cloudBudgetUsd()
    }
    LaunchedEffect(validBudget, differentFallback) { onValidityChange(validBudget && differentFallback) }
    SettingsPanel(title) {
        RetrievalSwitch("Enable retrieval intelligence", settings.enabled) { onChange(settings.copy(enabled = it)) }
        Text("Prepare evidence with the selected helper when available. Authorized search and page acquisition can still return sources if the helper is unavailable. The active chat profile writes the final reply.", style = MaterialTheme.typography.bodySmall)
        if (privateDocumentEvidence) {
            Text("Document extraction requires an eligible private model connection, such as Gateway or a model on this device. Cloud profiles are unavailable for this work.", style = MaterialTheme.typography.bodySmall)
        }
        RetrievalProfileDropdown("Default AI profile", settings.defaultProfile, choices) { selected ->
            if (selected != null) {
                onValidityChange(validBudget && settings.fallbackProfile != selected)
                onChange(settings.copy(defaultProfile = selected))
            }
        }
        RetrievalProfileDropdown("Fallback profile", settings.fallbackProfile, fallbacks) {
            onValidityChange(validBudget && it != settings.defaultProfile)
            onChange(settings.copy(fallbackProfile = it))
        }
        if (!differentFallback) Text("Choose a different fallback profile.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Text("No fallback is selected automatically. Existing connection and cloud permissions still apply.", style = MaterialTheme.typography.bodySmall)
        Box {
            TextButton(onClick = { strategyMenu = true }) { Text("Search strategy · ${settings.strategy.label()}") }
            DropdownMenu(expanded = strategyMenu, onDismissRequest = { strategyMenu = false }) {
                RetrievalStrategy.entries.forEach { strategy ->
                    DropdownMenuItem(text = { Text(strategy.label()) }, onClick = {
                        strategyMenu = false
                        onChange(settings.copy(strategy = strategy))
                    })
                }
            }
        }
        Text(
            when (settings.strategy) {
                RetrievalStrategy.FAST -> "Keep straightforward searches brief."
                RetrievalStrategy.ADAPTIVE -> "Search in smaller rounds and check whether more evidence is needed."
                RetrievalStrategy.DEEP -> "Investigate more query variants in each round, within task and profile limits."
            },
            style = MaterialTheme.typography.bodySmall
        )
        RetrievalSlider("Acquisition workers · maximum", settings.acquisitionWorkers, 1..32) { onChange(settings.copy(acquisitionWorkers = it)) }
        RetrievalSlider("AI inference slots · maximum", settings.inferenceSlots, 1..8) { onChange(settings.copy(inferenceSlots = it)) }
        Text("Actual parallel calls can be lower when memory is limited or interactive chats need capacity.", style = MaterialTheme.typography.bodySmall)
        RetrievalSlider("Maximum pages", settings.maxPages, 1..maxPageLimit) { onChange(settings.copy(maxPages = it)) }
        Text("Everyday adaptive search starts with up to two workers, five sources and two page reads. Explicit deeper work can expand within profile and task ceilings.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = budgetText,
            onValueChange = { value ->
                budgetText = value
                val amount = RetrievalIntelligenceSettings.parseCloudBudgetUsd(value)
                onValidityChange(amount != null && differentFallback)
                if (amount != null) onChange(settings.copy(cloudBudgetMicros = amount))
            },
            label = { Text("Retrieval AI helper budget · USD per task") },
            supportingText = { Text(if (validBudget) "0–100 USD for authorized cloud helper inference only. Search/crawler API fees and the main chat model are separate. A positive budget does not grant cloud permission; zero disables cloud helper inference." else "Enter 0–100 USD with at most six decimal places.") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            isError = !validBudget,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        RetrievalSwitch("Reuse fresh evidence", settings.caching) { onChange(settings.copy(caching = it)) }
        RetrievalSwitch("Verify claims against sources", settings.verification) { onChange(settings.copy(verification = it)) }
    }
}

@Composable
private fun RetrievalProfileDropdown(
    label: String,
    selection: RetrievalProfileSelection?,
    choices: List<RetrievalProfileChoice>,
    onSelect: (RetrievalProfileSelection?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Box {
            TextButton(onClick = { expanded = true }) { Text("$label · ${retrievalProfileLabel(selection, choices)}") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                choices.forEach { choice ->
                    DropdownMenuItem(text = { Text(choice.label) }, enabled = choice.selectable, onClick = {
                        expanded = false
                        onSelect(choice.selection)
                    })
                }
            }
        }
        retrievalProfileIssue(selection, choices)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun RetrievalSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onChange)
    }
}

@Composable
private fun RetrievalSlider(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column {
        Text("$label · $value", style = MaterialTheme.typography.labelLarge)
        Slider(value.coerceIn(range).toFloat(), { onChange(it.roundToInt().coerceIn(range)) }, valueRange = range.first.toFloat()..range.last.toFloat())
    }
}

private fun RetrievalStrategy.label(): String = when (this) {
    RetrievalStrategy.FAST -> "Fast"
    RetrievalStrategy.ADAPTIVE -> "Adaptive"
    RetrievalStrategy.DEEP -> "Deep"
}
