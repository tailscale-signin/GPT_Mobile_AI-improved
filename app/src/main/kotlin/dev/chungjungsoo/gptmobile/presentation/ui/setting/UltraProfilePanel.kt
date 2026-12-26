package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission
import dev.chungjungsoo.gptmobile.data.delegation.UltraAgentPolicy
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ProfileBehaviorSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.excludesMemory

@Composable
internal fun UltraProfilePanel(
    primary: PlatformV2,
    profiles: List<PlatformV2>,
    features: AppFeatureSettings,
    behavior: ProfileBehaviorSettings,
    update: ((ProfileBehaviorSettings) -> ProfileBehaviorSettings) -> Unit
) {
    val team = behavior.ultra.normalized()
    val editable = primary.enabled && !primary.excludesMemory()
    val policy = features.delegationFor(primary.uid).normalized()
    val exclusive = remember(profiles, features.gatewayExclusiveConnections) {
        profiles.filter { dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.explicitlyExclusive(it, features.gatewayExclusiveConnections) }.map { it.uid }.toSet()
    }
    val preview = remember(policy, team, primary, profiles, exclusive) { UltraAgentPolicy.resolve(policy, team, primary, profiles, exclusiveProfiles = exclusive) }
    val blockedLabel = stringResource(R.string.ultra_blocked)
    var showGlobal by rememberSaveable(primary.uid) { mutableStateOf(false) }
    fun edit(change: (UltraAgentSettings) -> UltraAgentSettings) = update { it.copy(ultra = change(it.ultra)) }
    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("ultra_profile"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPanel(stringResource(R.string.ultra_profile_title)) {
            Text(stringResource(R.string.ultra_description, primary.name), style = MaterialTheme.typography.bodyMedium)
            PreferenceListSwitch(
                title = stringResource(R.string.ultra_participate),
                description = stringResource(R.string.ultra_participate_hint),
                icon = Icons.Rounded.AutoAwesome,
                enabled = editable,
                isChecked = behavior.delegationEnabled,
                onCheckedChange = { enabled -> update { it.copy(delegationEnabled = enabled) } }
            )
            val globalAccess = features.isToolPluginEnabled(ToolPluginId.MODEL_DELEGATION)
            val profileAccess = features.isToolPluginSelected(primary.uid, ToolPluginId.MODEL_DELEGATION)
            LocalToolToggle("Allow specialist requests for this profile", profileAccess, editable && (globalAccess || profileAccess)) { enabled ->
                update { current ->
                    current.copy(toolPluginStates = current.toolPluginStates + (ToolPluginId.MODEL_DELEGATION to enabled))
                }
            }
            if (!globalAccess) Text("Specialist requests are blocked in global Ultra settings.", color = MaterialTheme.colorScheme.error)
            PreferenceListSwitch(
                title = stringResource(R.string.v0950_profile_private_helpers),
                description = stringResource(R.string.v0950_profile_private_helpers_description),
                icon = Icons.Rounded.Build,
                enabled = editable,
                isChecked = behavior.delegationCloudPermission == ScopedPermission.DENY,
                onCheckedChange = { privateOnly ->
                    update { it.copy(delegationCloudPermission = if (privateOnly) ScopedPermission.DENY else ScopedPermission.INHERIT) }
                }
            )
            TextButton(onClick = { showGlobal = true }) { Text(stringResource(R.string.ultra_global)) }
        }
        SettingsPanel(stringResource(R.string.ultra_assignments)) {
            PreferenceListSwitch(
                modifier = Modifier.testTag("ultra_team"),
                title = stringResource(R.string.ultra_team),
                description = stringResource(R.string.ultra_team_hint),
                icon = Icons.Rounded.AutoAwesome,
                enabled = editable,
                isChecked = team.enabled,
                onCheckedChange = { enabled -> edit { it.copy(enabled = enabled) } }
            )
            if (team.enabled) {
                PreferenceListSwitch(
                    modifier = Modifier.testTag("ultra_selected"),
                    title = stringResource(R.string.ultra_selected),
                    description = stringResource(R.string.ultra_selected_hint),
                    icon = Icons.Rounded.AutoAwesome,
                    enabled = editable,
                    isChecked = team.useSelectedForUnassigned,
                    onCheckedChange = { enabled -> edit { it.copy(useSelectedForUnassigned = enabled) } }
                )
                if (team.useSelectedForUnassigned) Text(stringResource(R.string.ultra_self_check, primary.name), style = MaterialTheme.typography.bodySmall)
                val roles = listOf(
                    Triple("planner", R.string.ultra_planner, team.plannerUid),
                    Triple("researcher", R.string.ultra_researcher, team.researcherUid),
                    Triple("crawler", R.string.ultra_crawler, team.crawlerUid),
                    Triple("tools", R.string.ultra_tools_agent, team.toolUid),
                    Triple("analyst", R.string.ultra_analyst, team.analystUid),
                    Triple("code_review", R.string.ultra_code_review, team.codeReviewUid),
                    Triple("resolver", R.string.ultra_resolver, team.resolverUid),
                    Triple("critic", R.string.ultra_critic, team.criticUid)
                )
                roles.forEach { (role, label, selected) ->
                    DelegateModelDropdown(
                        profiles = profiles,
                        selectedProfileUid = selected,
                        enabled = editable,
                        automaticLabel = when {
                            team.useSelectedForUnassigned && role != "resolver" -> stringResource(R.string.ultra_default_model, primary.name)
                            role in setOf("analyst", "critic") -> stringResource(R.string.ultra_choose)
                            else -> stringResource(R.string.ultra_skip)
                        },
                        roleLabel = stringResource(label),
                        testTag = "ultra_" + role,
                        blockedReason = { candidate ->
                            blockedLabel.takeIf {
                                candidate.model.isBlank() ||
                                    candidate.uid in exclusive ||
                                    DelegationPolicyResolver.reasons(candidate, policy, primary).isNotEmpty() ||
                                    policy.reviewerEnabled &&
                                    DelegationPolicyResolver.sameModel(candidate, profiles.firstOrNull { it.uid == policy.reviewerProfileUid }) ||
                                    roles.any { other ->
                                        other.first != role && DelegationPolicyResolver.sameModel(candidate, profiles.firstOrNull { it.uid == other.third })
                                    }
                            }
                        },
                        onSelected = { candidate ->
                            val uid = candidate?.uid.orEmpty()
                            edit {
                                when (role) {
                                    "planner" -> it.copy(plannerUid = uid)
                                    "researcher" -> it.copy(researcherUid = uid)
                                    "crawler" -> it.copy(crawlerUid = uid)
                                    "tools" -> it.copy(toolUid = uid)
                                    "code_review" -> it.copy(codeReviewUid = uid)
                                    "resolver" -> it.copy(resolverUid = uid)
                                    "analyst" -> it.copy(analystUid = uid)
                                    else -> it.copy(criticUid = uid)
                                }
                            }
                        }
                    )
                }
                PreferenceListSwitch(
                    modifier = Modifier.testTag("ultra_reads"),
                    title = stringResource(R.string.ultra_reads),
                    icon = Icons.Rounded.Build,
                    enabled = editable,
                    isChecked = team.allowReadOnlyTools,
                    onCheckedChange = { enabled -> edit { it.copy(allowReadOnlyTools = enabled) } }
                )
                Text(stringResource(R.string.ultra_privacy), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.ultra_inherited), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (team.enabled) {
            SettingsPanel(stringResource(R.string.ultra_limits)) {
                val counts = (2..8).toList()
                Text(stringResource(R.string.ultra_agent_count), style = MaterialTheme.typography.labelLarge)
                SettingsTabs(counts.map { it.toString() }, counts.indexOf(team.maxAgents), editable) { index -> edit { it.copy(maxAgents = counts[index]) } }
                val tokens = listOf(128, 256, 512, 1024, 2048, 4096)
                val times = listOf(30, 60, 120, 180, 300, 600)
                Text(stringResource(R.string.ultra_tokens), style = MaterialTheme.typography.labelLarge)
                SettingsTabs(tokens.map { it.toString() }, tokens.indexOf(team.outputTokens), editable) { index -> edit { it.copy(outputTokens = tokens[index]) } }
                Text(stringResource(R.string.ultra_duration), style = MaterialTheme.typography.labelLarge)
                SettingsTabs(times.map { it.toString() }, times.indexOf(team.timeoutSeconds), editable) { index -> edit { it.copy(timeoutSeconds = times[index]) } }
                val issue = when {
                    !editable || primary.disableAllTools || primary.disableLocalTools -> stringResource(R.string.ultra_tools)
                    !features.isToolPluginEnabledForProfile(primary.uid, ToolPluginId.MODEL_DELEGATION) -> stringResource(R.string.ultra_tools)
                    !features.delegation.enabled -> stringResource(R.string.ultra_master_off)
                    !behavior.delegationEnabled -> stringResource(R.string.ultra_profile_off)
                    else -> preview.problem
                }
                val resolved = preview.policy
                Text(
                    issue ?: stringResource(R.string.ultra_preview, resolved.maxLocalModelCalls, resolved.maxOutputTokens, resolved.preparationTimeoutSeconds),
                    color = if (issue == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
    if (showGlobal) LocalToolConfigurationDialog(section = "delegation", onDismiss = { showGlobal = false })
}
