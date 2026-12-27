package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.DelegationWorkloadPreset
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.model.withWorkloadPreset
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.ui.setting.toolstatistics.ToolStatisticsPanel

@Composable
fun ModelDelegationSettingsPanel(
    viewModel: LocalToolsViewModel = hiltViewModel(),
    settings: AppFeatureSettings? = null
) {
    val saved by viewModel.teamSettings.collectAsStateWithLifecycle()
    val features = saved ?: settings
    val config = remember(features?.delegation) { features?.delegation?.normalized() ?: ModelDelegationSettings() }
    val access = features?.isToolPluginEnabled(ToolPluginId.MODEL_DELEGATION)
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val modelScores by viewModel.modelScores.collectAsStateWithLifecycle()
    ModelDelegationSettingsContent(
        config = config,
        profiles = profiles,
        busy = busy || access == null,
        error = error,
        onChange = viewModel::update,
        onReset = viewModel::resetDelegationDefaults,
        specialistAccess = access,
        onAccessChange = viewModel::setSpecialistAccess,
        modelScores = modelScores,
        settings = features,
        memoryControl = { UltraCloudRecall() }
    )
}

// Resolve the vault only when someone opens Permissions.
@Composable
private fun UltraCloudRecall(model: FactVaultViewModel = hiltViewModel()) {
    val vault by model.vault.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    UltraRecallSwitch(vault.settings.allowCloudRecall, busy, model::setCloudRecall)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun UltraRecallSwitch(allowed: Boolean, busy: Boolean, update: (Boolean) -> Unit) {
    UltraSwitchRow(
        "Cloud memory recall",
        allowed,
        !busy,
        "Applies app-wide. Cloud requests can include relevant saved memories.",
        update
    )
}

@Composable
internal fun ModelDelegationSettingsContent(
    config: ModelDelegationSettings,
    profiles: List<PlatformV2>,
    busy: Boolean,
    error: String?,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit,
    onReset: () -> Unit,
    modelScores: Map<String, Int> = emptyMap(),
    specialistAccess: Boolean? = null,
    onAccessChange: (Boolean) -> Unit = {},
    settings: AppFeatureSettings? = null,
    memoryControl: @Composable () -> Unit = {}
) {
    var permissions by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    val adjusted = remember(config) { UltraLimits.all.filter { it.changed(config) } }
    val accessSummary = when {
        specialistAccess == false -> "Requests blocked"
        !config.orchestrationEnabled -> "Runs paused"
        settings != null && config.enabled -> ultraTeamSummary(settings.copy(delegation = config))
        config.remoteWorkersAllowed() -> "Cloud helpers allowed"
        else -> "Device and private servers"
    }
    val teamHint = when {
        specialistAccess == false -> "Allow requests in Permissions to use specialists."
        !config.orchestrationEnabled -> "Resume specialist runs in Permissions."
        !config.enabled -> "Your selected model can answer on its own."
        profiles.isEmpty() -> "Add an AI profile to use specialists."
        settings != null &&
            profiles.none {
                it.enabled &&
                    !it.excludesMemory() &&
                    !it.disableAllTools &&
                    !it.disableLocalTools &&
                    settings.profileBehavior[it.uid]?.delegationEnabled == true &&
                    settings.isToolPluginEnabledForProfile(it.uid, ToolPluginId.MODEL_DELEGATION)
            } -> "Enable a participating AI profile in Profiles → Ultra."
        settings != null -> "Your selected model writes the answer."
        else -> "Global defaults for participating profiles."
    }
    val delegated = !busy && config.orchestrationEnabled
    Column(
        Modifier.fillMaxWidth().then(if (settings == null) Modifier.padding(16.dp) else Modifier).testTag("ultra_inline_team"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        UltraGroup {
            UltraSwitchRow("Specialist team", config.enabled, delegated && (specialistAccess != false || config.enabled), teamHint) { value ->
                onChange { it.copy(enabled = value) }
            }
            UltraDivider()
            UltraTeamMembers(config, profiles, !delegated, modelScores, settings?.gatewayExclusiveConnections.orEmpty(), onChange)
            UltraSectionRow("Permissions", accessSummary, permissions, { permissions = !permissions }, Modifier.testTag("ultra_permissions"))
            if (permissions) {
                specialistAccess?.let {
                    UltraSwitchRow("Allow specialist requests", it, !busy, "Individual profiles can still block requests.", onAccessChange)
                }
                UltraSwitchRow("Run specialists", config.orchestrationEnabled, !busy) { value ->
                    if (value) onChange { it.copy(orchestrationEnabled = true) } else confirmStop = true
                }
                UltraSwitchRow("Allow cloud helpers", config.remoteWorkersAllowed(), !busy, "Remote providers receive task content and may charge for it.") { value ->
                    onChange { it.withRemoteWorkersAllowed(value) }
                }
                memoryControl()
            }
        }
        UltraGroup {
            Text("Limits", Modifier.padding(top = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            UltraHint("Global maximums. Profiles can set lower limits.")
            UltraLimitControls(config, !busy, onChange)
            TextButton(onClick = { confirmReset = true }, enabled = !busy && adjusted.isNotEmpty(), modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Reset limits")
            }
        }
        UltraOptions(config, profiles, busy, specialistAccess, settings, modelScores, onChange)
    }
    if (confirmReset) {
        val count = if (adjusted.size == 1) "1 limit" else "${adjusted.size} limits"
        UltraConfirmation(
            "Reset $count?",
            "Your models, plans, review settings and permissions will stay the same.",
            "Reset limits",
            enabled = !busy && adjusted.isNotEmpty(),
            dismiss = { confirmReset = false },
            details = {
                adjusted.forEach { limit ->
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(limit.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${limit.unit.display(limit.read(config))} → ${limit.unit.display(limit.defaultValue)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirm = onReset
        )
    }
    if (confirmStop) {
        UltraConfirmation(
            "Stop specialist runs?",
            "This blocks new runs and turns off the team, research and review. To keep those preferences, switch off Specialist team instead.",
            "Stop runs",
            !busy,
            { confirmStop = false }
        ) { onChange { it.copy(orchestrationEnabled = false) } }
    }
}

@Composable
private fun UltraGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), content = content)
    }
}

@Composable
private fun UltraHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun UltraDivider() {
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
internal fun UltraSwitchRow(label: String, checked: Boolean, enabled: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = label }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            hint?.let { UltraHint(it) }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun UltraSectionRow(title: String, summary: String, expanded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (summary.isNotBlank()) UltraHint(summary)
        }
        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UltraConfirmation(title: String, detail: String, action: String, enabled: Boolean, dismiss: () -> Unit, details: @Composable () -> Unit = {}, confirm: () -> Unit) {
    FadingAlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(detail)
                details()
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    confirm()
                    dismiss()
                },
                enabled = enabled,
                modifier = Modifier.testTag("ultra_confirm_action")
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.v0950_cancel_19766)) } }
    )
}

@Composable
private fun UltraOptions(
    config: ModelDelegationSettings,
    profiles: List<PlatformV2>,
    busy: Boolean,
    specialistAccess: Boolean?,
    settings: AppFeatureSettings?,
    modelScores: Map<String, Int>,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    var research by rememberSaveable { mutableStateOf(false) }
    var plan by rememberSaveable { mutableStateOf(false) }
    var activity by rememberSaveable { mutableStateOf(false) }
    val activePreset = DelegationWorkloadPreset.entries.firstOrNull { config.withWorkloadPreset(it) == config }
    val breadth = activePreset?.name?.lowercase()?.replaceFirstChar { it.titlecase() } ?: "Custom"
    UltraGroup {
        UltraSectionRow(
            "Research and workload",
            if (config.researchEnabled) "$breadth · ${config.maxSearchQueries} searches · ${config.maxPages} pages" else "Specialist research off",
            research,
            { research = !research },
            Modifier.testTag("ultra_research")
        )
        if (research) {
            UltraResearch(config, busy, activePreset, onChange)
        }
        UltraDivider()
        UltraSectionRow("Plan and templates", "Preview a profile or edit the steps", plan, { plan = !plan }, Modifier.testTag("ultra_plan"))
        if (plan) {
            UltraPlanPreview(config, profiles, settings, specialistAccess, busy, modelScores)
            val editingPolicy = remember(config, settings?.gatewayExclusiveConnections) {
                config.copy(reservedGatewayConnections = config.reservedGatewayConnections + settings?.gatewayExclusiveConnections.orEmpty())
            }
            DelegationPlanEditor(editingPolicy, profiles, enabled = !busy, onChange = onChange)
            DelegationTemplatePanel(config, onChange, enabled = !busy)
        }
        UltraDivider()
        UltraSectionRow("Activity", "Active runs, history and statistics", activity, { activity = !activity }, Modifier.testTag("ultra_activity"))
        if (activity) {
            ToolStatisticsPanel(ToolPluginId.MODEL_DELEGATION, "Ultra mode", config.enabled)
            DelegationActivityPanel()
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun UltraResearch(
    config: ModelDelegationSettings,
    busy: Boolean,
    activePreset: DelegationWorkloadPreset?,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    val amount = 100 - config.processingOwnership
    val editable = !busy && config.orchestrationEnabled
    var engine by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Who prepares the answer?", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Primary-led" to 25, "Shared" to 50, "Helper-led" to 100).forEach { (name, share) ->
                FilterChip(
                    selected = amount == share,
                    onClick = { onChange { it.withDelegationAmount(share) } },
                    enabled = editable,
                    label = { Text(name) }
                )
            }
        }
        UltraHint("The primary model writes the answer. Helper-led turns on automatic research and uses review unless review is off.")
        UltraNumberRow("Helper preference (%)", amount, 0..100, 5, editable, "A preference for preparation, not a cost estimate.") { value ->
            onChange { it.withDelegationAmount(value) }
        }
        UltraSwitchRow("Specialist web research", config.researchEnabled, editable && amount < 100) { value ->
            onChange { it.copy(researchEnabled = value) }
        }
        UltraSwitchRow("Research before answering", config.automaticResearch, editable && config.researchEnabled && amount < 100) { value ->
            onChange { it.copy(automaticResearch = value) }
        }
        Text("Search breadth", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DelegationWorkloadPreset.entries.forEach { preset ->
                FilterChip(
                    selected = activePreset == preset,
                    onClick = { onChange { it.withWorkloadPreset(preset) } },
                    enabled = !busy,
                    label = { Text(preset.name.lowercase().replaceFirstChar { it.titlecase() }) }
                )
            }
        }
        UltraHint("Changing breadth replaces search and page limits. Model choices and permissions stay the same.")
        UltraNumberRow("Search breadth (%)", config.strategy, 0..100, 5, !busy, "Higher values allow more searches and pages.") { value ->
            onChange { it.withStrategy(value) }
        }
        UltraSwitchRow("Compress tool results", config.compactToolResults, !busy) { value ->
            onChange { it.copy(compactToolResults = value) }
        }
        UltraSwitchRow("Shorten history for the writer", config.compressRemoteSynthesisHistory, !busy, "After research, send excerpts of earlier turns. Original messages stay saved.") { value ->
            onChange { it.copy(compressRemoteSynthesisHistory = value) }
        }
        UltraSectionRow("Research engine", "Sources, report style and access", engine, { engine = !engine })
        if (engine) {
            DeepResearchSettingsCard(config.deepResearch, !busy) { value -> onChange { it.copy(deepResearch = value) } }
        }
    }
}

@Composable
private fun UltraPlanPreview(
    config: ModelDelegationSettings,
    profiles: List<PlatformV2>,
    settings: AppFeatureSettings?,
    specialistAccess: Boolean?,
    busy: Boolean,
    modelScores: Map<String, Int>
) {
    var previewUid by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(false) }
    DelegateModelDropdown(
        profiles = profiles,
        selectedProfileUid = previewUid,
        enabled = !busy,
        onSelected = { previewUid = it?.uid.orEmpty() },
        roleLabel = "Preview for primary profile",
        automaticLabel = "Global defaults",
        testTag = "ultra_preview_profile",
        scores = modelScores
    )
    TextButton(onClick = { show = true }, enabled = !busy) { Text("Preview plan") }
    if (show) {
        val detail = remember(config, profiles, previewUid, settings, specialistAccess) {
            val primary = profiles.firstOrNull { it.uid == previewUid }
            val excluded = profiles.filter { GatewayChatProfilePolicy.explicitlyExclusive(it, settings?.gatewayExclusiveConnections.orEmpty()) }.map { it.uid }.toSet()
            val eligible = profiles.filterNot { it.uid in excluded }
            when {
                specialistAccess == false -> "Specialist requests are blocked in Permissions."
                previewUid.isNotEmpty() && primary == null -> "That profile is no longer available."
                primary != null && primary.uid in excluded -> "Use this Gateway through its exclusive conversation."
                primary == null || settings == null -> DelegationPolicyResolver.preview(config, eligible, primary)
                !primary.enabled ||
                    primary.excludesMemory() ||
                    primary.disableAllTools ||
                    primary.disableLocalTools ||
                    !settings.isToolPluginEnabledForProfile(primary.uid, ToolPluginId.MODEL_DELEGATION) -> "Enable specialist requests for this profile."
                else -> {
                    val scoped = settings.copy(delegation = config).delegationFor(primary.uid)
                    val resolved = UltraAgentPolicy.resolve(scoped, settings.profileBehavior[primary.uid]?.ultra, primary, profiles, exclusiveProfiles = excluded)
                    resolved.problem ?: DelegationPolicyResolver.preview(resolved.policy, eligible, primary)
                }
            }
        }
        FadingAlertDialog(
            onDismissRequest = { show = false },
            title = { Text("Preview plan") },
            text = { Text(detail, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { show = false }) { Text(stringResource(R.string.close)) } }
        )
    }
}
