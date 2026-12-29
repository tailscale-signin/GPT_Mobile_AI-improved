package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy
import dev.chungjungsoo.gptmobile.data.model.minimumResearchMinutes
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchMenu
import kotlin.math.roundToInt

@Composable
internal fun ResearchIntelligenceSettingsPanel(
    settings: ResearchIntelligenceSettings?,
    profiles: List<PlatformV2>,
    enabled: Boolean,
    onChange: (ResearchIntelligenceSettings) -> Unit,
    onValidityChange: (Boolean) -> Unit
) {
    if (settings == null) {
        SettingsPanel("Research intelligence") {
            Text("Your existing Research routing is preserved. Accepted tasks keep their original settings.")
            Text("New research uses the AI profile chosen in New Chat for processing and answers. It allows up to 8 source readers, 2 AI calls at once, 100 page attempts and $0.50 in cloud costs.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { onChange(ResearchIntelligenceSettings.forNewResearch().explicit()) }, enabled = enabled) { Text("Use Research intelligence defaults") }
        }
        return
    }
    if (!settings.supported) {
        SettingsPanel("Research intelligence · update required") {
            Text("These settings were saved by a newer application. They are preserved unchanged. Update the application to start a task with this policy.")
        }
        return
    }
    val items = remember(profiles) { profiles.map { RetrievalProfileItem(it.uid, it.name, it.model, it.enabled) } }
    val choices = remember(items) { retrievalProfileChoices(items, false) }
    val optional = remember(items) { retrievalProfileChoices(items, true) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var budget by rememberSaveable { mutableStateOf(settings.cloudBudgetUsd()) }
    var strategyMenu by remember { mutableStateOf(false) }
    var reviewMenu by remember { mutableStateOf(false) }
    val validBudget = RetrievalIntelligenceSettings.parseCloudBudgetUsd(budget) != null
    val validFallback = settings.fallbackProfile == null || settings.fallbackProfile != settings.defaultProfile
    LaunchedEffect(validBudget, validFallback) { onValidityChange(validBudget && validFallback) }
    LaunchedEffect(settings.cloudBudgetMicros) {
        if (RetrievalIntelligenceSettings.parseCloudBudgetUsd(budget) != settings.cloudBudgetMicros) budget = settings.cloudBudgetUsd()
    }
    fun change(value: ResearchIntelligenceSettings) = onChange(value.explicit())
    SettingsPanel("Research intelligence") {
        ResearchIntelligenceSwitch("Enable Research intelligence", settings.enabled, enabled) { change(settings.copy(enabled = it)) }
        Text("One accepted policy covers collection, examination, verification and writing. New settings apply to new tasks.", style = MaterialTheme.typography.bodySmall)
        ResearchRouteChoice("Default Research profile", settings.defaultProfile, choices, enabled) { it?.let { route -> change(settings.copy(defaultProfile = route)) } }
        ResearchRouteChoice("Fallback", settings.fallbackProfile, optional, enabled) { change(settings.copy(fallbackProfile = it)) }
        if (!validFallback) Text("Choose a different fallback profile.", color = MaterialTheme.colorScheme.error)
        Text("Gateway requires a verified local processing capability. No fallback keeps unavailable work paused without sending it to another profile.", style = MaterialTheme.typography.bodySmall)
        Box {
            TextButton(onClick = { strategyMenu = true }, enabled = enabled) { Text("Strategy · ${settings.strategy.name.lowercase().replaceFirstChar(Char::titlecase)}") }
            ResearchMenu("Research strategy", strategyMenu, { strategyMenu = false }) {
                RetrievalStrategy.entries.forEach { strategy ->
                    DropdownMenuItem(text = { Text(strategy.name.lowercase().replaceFirstChar(Char::titlecase)) }, onClick = {
                        strategyMenu = false
                        change(settings.copy(strategy = strategy))
                    })
                }
            }
        }
        Text("${settings.acquisitionWorkers} source readers · ${settings.inferenceSlots} shared AI slots · ${settings.pageAttemptLimit} page attempts · $${settings.cloudBudgetUsd()} cloud limit", style = MaterialTheme.typography.labelLarge)
        Text("Page attempts include failed reads and retries. The source goal stays separate; reaching a limit can leave a partial report.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced Research settings" else "Advanced Research settings") }
        if (advanced) {
            ResearchRouteChoice("Examiner", settings.examinerProfile, optional, enabled, "Research profile") { change(settings.copy(examinerProfile = it)) }
            ResearchRouteChoice("Independent reviewer", settings.reviewerProfile, optional, enabled) { change(settings.copy(reviewerProfile = it)) }
            ResearchRouteChoice("Writer", settings.writerProfile, optional, enabled, "Who answers") { change(settings.copy(writerProfile = it)) }
            Text("The examiner follows Processing. The writer follows Who answers unless you choose a different writer. Independent review requires a different model.", style = MaterialTheme.typography.bodySmall)
            Box {
                TextButton(onClick = { reviewMenu = true }, enabled = enabled) { Text("Verification · ${settings.reviewRequirement.label()}") }
                ResearchMenu("Verification", reviewMenu, { reviewMenu = false }) {
                    ResearchReviewRequirement.entries.forEach { requirement ->
                        DropdownMenuItem(text = { Text(requirement.label()) }, onClick = {
                            reviewMenu = false
                            val next = settings.copy(reviewRequirement = requirement)
                            change(next.copy(wallDeadlineSeconds = maxOf(next.wallDeadlineSeconds, next.minimumResearchMinutes * 60)))
                        })
                    }
                }
            }
            if (settings.reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT && settings.reviewerProfile == null) {
                Text("Choose a distinct reviewer. Research cannot start while a required reviewer is unavailable.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            ResearchIntelligenceLimit("Maximum source readers", settings.acquisitionWorkers, 1..8, enabled) { change(settings.copy(acquisitionWorkers = it)) }
            ResearchIntelligenceLimit("Maximum shared AI calls", settings.inferenceSlots, 1..2, enabled) { change(settings.copy(inferenceSlots = it)) }
            ResearchIntelligenceLimit("Maximum page attempts", settings.pageAttemptLimit, 1..200, enabled) { change(settings.copy(pageAttemptLimit = it)) }
            OutlinedTextField(
                budget,
                { value ->
                    budget = value
                    val amount = RetrievalIntelligenceSettings.parseCloudBudgetUsd(value)
                    onValidityChange(amount != null && validFallback)
                    if (amount != null) change(settings.copy(cloudBudgetMicros = amount))
                },
                label = { Text("All Research cloud calls · USD per task") },
                supportingText = { Text(if (validBudget) "Includes retries, repairs, reviewer, examiner and writer. Unknown price blocks dispatch. Zero permits verified local processing only." else "Enter 0–100 USD with at most six decimal places.") },
                isError = !validBudget,
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
            ResearchIntelligenceLimit("Wall deadline · minutes", settings.wallDeadlineSeconds / 60, settings.minimumResearchMinutes..120, enabled) { change(settings.copy(wallDeadlineSeconds = it * 60)) }
            ResearchIntelligenceLimit("Completion reserve · percent", settings.completionReservePercent, 1..90, enabled) { change(settings.copy(completionReservePercent = it)) }
            Text("The initial 15-minute deadline and 20% reserve are tunable limits. Completion still requires enough admitted time, tokens, money and storage for a report.", style = MaterialTheme.typography.bodySmall)
            ResearchIntelligenceSwitch("Reuse matching captured evidence", settings.caching, enabled) { change(settings.copy(caching = it)) }
            ResearchIntelligenceSwitch("Verify claims outside presets", settings.verification, enabled) { change(settings.copy(verification = it)) }
            Text("Instant through Ultra always check claims against captured passages.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ResearchRouteChoice(label: String, selection: RetrievalProfileSelection?, choices: List<RetrievalProfileChoice>, enabled: Boolean, inheritedLabel: String = "None", onSelect: (RetrievalProfileSelection?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Box {
            TextButton(onClick = { expanded = true }, enabled = enabled) { Text("$label · ${if (selection == null) inheritedLabel else retrievalProfileLabel(selection, choices)}") }
            ResearchMenu(label, expanded, { expanded = false }) {
                choices.forEach { choice ->
                    DropdownMenuItem(text = { Text(if (choice.selection == null) inheritedLabel else choice.label) }, enabled = choice.selectable, onClick = {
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
private fun ResearchIntelligenceSwitch(label: String, value: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun ResearchIntelligenceLimit(label: String, value: Int, range: IntRange, enabled: Boolean, onChange: (Int) -> Unit) {
    Column {
        Text("$label · $value", style = MaterialTheme.typography.labelLarge)
        Slider(value.coerceIn(range).toFloat(), { onChange(it.roundToInt().coerceIn(range)) }, enabled = enabled, valueRange = range.first.toFloat()..range.last.toFloat(), modifier = Modifier.semantics { contentDescription = label })
    }
}

private fun ResearchReviewRequirement.label(): String = when (this) {
    ResearchReviewRequirement.REQUIRED_INDEPENDENT -> "Require independent review"
    ResearchReviewRequirement.PREFERRED_INDEPENDENT -> "Prefer independent review"
    ResearchReviewRequirement.PASSAGE_CHECK_ONLY -> "Passage checks"
}
