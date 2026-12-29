package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.CanonicalModelIdentity
import dev.chungjungsoo.gptmobile.data.delegation.DelegationBlockReason
import dev.chungjungsoo.gptmobile.data.delegation.DelegationFallback
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode
import dev.chungjungsoo.gptmobile.data.delegation.ModelIndependence
import dev.chungjungsoo.gptmobile.data.delegation.WorkerSelectionMode
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings

@Composable
internal fun UltraTeamMembers(
    config: ModelDelegationSettings,
    profiles: List<PlatformV2>,
    busy: Boolean,
    modelScores: Map<String, Int>,
    gatewayConnections: Set<String> = emptySet(),
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    var helpersOpen by rememberSaveable { mutableStateOf(false) }
    var reviewOpen by rememberSaveable { mutableStateOf(false) }
    val helper = profiles.firstOrNull { it.uid == config.targetProfileUid }
    val reviewer = profiles.firstOrNull { it.uid == config.reviewerProfileUid && config.reviewerEnabled }
    val automatic = stringResource(R.string.v0950_picker_automatic)
    val missing = stringResource(R.string.v0950_text_1cadbef7c7)
    // A pinned model is selected independently of the ordered pool of alternatives.
    val policy = remember(config) { config.copy(approvedWorkerUids = null) }
    val helperBlock = remember(policy, reviewer, gatewayConnections) {
        { candidate: PlatformV2 -> modelIssue(candidate, policy, gatewayConnections, reviewer = reviewer) }
    }
    val reviewerBlock = remember(policy, helper, gatewayConnections) {
        { candidate: PlatformV2 -> modelIssue(candidate, policy, gatewayConnections, helper = helper, reviewing = true) }
    }
    val missingFixedHelper = config.selectionMode == WorkerSelectionMode.FIXED && config.targetProfileUid.isBlank()
    val helperIssue = remember(helperBlock, helper, missingFixedHelper) {
        if (missingFixedHelper) "Select Automatic or choose a preferred helper." else helper?.let(helperBlock)
    }
    val reviewerIssue = remember(reviewerBlock, reviewer) { reviewer?.let(reviewerBlock) }
    val helperSummary = when {
        missingFixedHelper -> missing
        config.targetProfileUid.isBlank() && config.approvedWorkerUids?.isEmpty() == true -> "No approved helpers"
        config.targetProfileUid.isBlank() -> automatic
        helper == null -> missing
        helperIssue != null -> "${helper.name} · Unavailable"
        else -> helper.name
    }
    UltraSectionRow("Helper models", helperSummary, helpersOpen, { helpersOpen = !helpersOpen }, Modifier.testTag("ultra_helpers"))
    if (helpersOpen) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DelegateModelDropdown(
                profiles = profiles,
                selectedProfileUid = config.targetProfileUid,
                enabled = !busy,
                roleLabel = "Preferred helper",
                scores = modelScores,
                blockedReason = helperBlock,
                onSelected = { profile ->
                    onChange {
                        it.copy(
                            targetProfileUid = profile?.uid.orEmpty(),
                            selectionMode = if (profile == null) WorkerSelectionMode.AUTOMATIC else WorkerSelectionMode.FIXED
                        )
                    }
                }
            )
            helperIssue?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            HelperFallback(config, !busy, onChange)
            ApprovedHelpers(config, profiles, helperBlock, !busy, onChange)
        }
    }
    val reviewMode = if (config.reviewerEnabled) config.reviewMode else DelegationReviewMode.OFF
    val reviewerSummary = when {
        reviewMode == DelegationReviewMode.OFF -> "Off"
        config.reviewerProfileUid.isBlank() -> automatic
        reviewer == null -> missing
        reviewerIssue != null -> "${reviewer.name} · Unavailable"
        else -> reviewer.name
    }
    val required = reviewMode == DelegationReviewMode.REQUIRED
    UltraSectionRow(
        "Review",
        when {
            reviewOpen -> ""
            required -> "Required · $reviewerSummary"
            reviewMode == DelegationReviewMode.BEST_EFFORT -> "Best effort · $reviewerSummary"
            else -> reviewerSummary
        },
        reviewOpen,
        { reviewOpen = !reviewOpen },
        Modifier.testTag("ultra_review")
    )
    if (reviewOpen) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ReviewModeControls(config, reviewMode, !busy, onChange)
            if (reviewMode != DelegationReviewMode.OFF) {
                DelegateModelDropdown(
                    profiles = profiles,
                    selectedProfileUid = config.reviewerProfileUid,
                    enabled = !busy,
                    roleLabel = "Reviewer",
                    testTag = "ultra_reviewer_model",
                    scores = modelScores,
                    blockedReason = reviewerBlock,
                    onSelected = { profile -> onChange { it.copy(reviewerProfileUid = profile?.uid.orEmpty()) } }
                )
                reviewerIssue?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Text(
                    if (required) "Only reviewed results reach the main model. If review fails or times out, the draft is withheld." else "If no independent reviewer is available, evidence may remain unverified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ReviewLimits(config, !busy, onChange)
            }
        }
    }
}

private fun modelIssue(
    candidate: PlatformV2,
    policy: ModelDelegationSettings,
    gatewayConnections: Set<String>,
    helper: PlatformV2? = null,
    reviewer: PlatformV2? = null,
    reviewing: Boolean = false
): String? {
    if (reviewing && candidate.model.isBlank()) return "Choose a model for this profile."
    if (gatewayConnections.isNotEmpty() && GatewayChatProfilePolicy.explicitlyExclusive(candidate, gatewayConnections)) {
        return "Reserved for its Gateway chat"
    }
    val reasons = DelegationPolicyResolver.reasons(candidate, policy, primary = helper, reviewer = reviewer)
    if (reasons.isNotEmpty()) {
        return reasons.joinToString(" · ") {
            when (it) {
                DelegationBlockReason.DISABLED -> "Profile disabled"
                DelegationBlockReason.PRIMARY_CONFLICT -> "Already used by the helper"
                DelegationBlockReason.REVIEWER_CONFLICT -> "Reserved for review"
                DelegationBlockReason.PRIVACY_RESTRICTED -> "Blocked by profile privacy"
                DelegationBlockReason.CLOUD_DENIED -> "Remote specialists are off"
                DelegationBlockReason.LOCAL_RUNTIME_BUSY -> "Local runtime already in use"
                DelegationBlockReason.NOT_APPROVED -> "Profile not approved"
                DelegationBlockReason.MISSING_PROFILE -> "Missing profile"
                DelegationBlockReason.MISSING_MODEL -> "Choose a model for this profile."
                DelegationBlockReason.MODEL_INDEPENDENCE_UNKNOWN -> "Model identity unavailable for independent review."
            }
        }
    }
    // Even with automatic helper selection, reviewerEligible requires a known identity.
    if (reviewing && CanonicalModelIdentity.resolve(candidate).canonical == null) {
        return "Model identity unavailable for independent review."
    }
    if (helper != null && CanonicalModelIdentity.independence(candidate, helper) == ModelIndependence.UNKNOWN) {
        return "Cannot verify that this model differs from the helper."
    }
    return null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HelperFallback(
    config: ModelDelegationSettings,
    enabled: Boolean,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    val fallback = when {
        config.fallbackPolicy == DelegationFallback.ASK -> DelegationFallback.ASK
        DelegationPolicyResolver.allowsAutomaticFallback(config) -> DelegationFallback.APPROVED_ORDER
        else -> DelegationFallback.NONE
    }
    Text("If the helper is unavailable", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DelegationFallback.entries.forEach { choice ->
            val label = when (choice) {
                DelegationFallback.NONE -> "No switch"
                DelegationFallback.ASK -> "Ask first"
                DelegationFallback.APPROVED_ORDER -> "Use list order"
            }
            FilterChip(
                selected = choice == fallback,
                enabled = enabled,
                label = { Text(label) },
                onClick = { onChange { it.copy(fallbackPolicy = choice, fallbackToAnotherProfile = choice == DelegationFallback.APPROVED_ORDER) } }
            )
        }
    }
    val hint = when {
        config.fallbackPolicy == null -> "The selected rule applies to unattended runs. Chat may ask first until you choose a rule."
        fallback == DelegationFallback.ASK -> "Choose a replacement in chat when prompted. Otherwise, change Preferred helper here and retry."
        else -> null
    }
    if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ApprovedHelpers(
    config: ModelDelegationSettings,
    profiles: List<PlatformV2>,
    blockedReason: (PlatformV2) -> String?,
    enabled: Boolean,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    val approved = config.approvedWorkerUids
    val byUid = remember(profiles) { profiles.associateBy { it.uid } }
    val approvedIds = remember(approved) { approved.orEmpty().toSet() }
    val order = remember(approved, byUid) { approvedIds.toList() + byUid.keys.filterNot { it in approvedIds }.sorted() }
    Text("Approved helpers", style = MaterialTheme.typography.labelLarge)
    Text(
        when {
            approved == null -> "All eligible profiles are considered. Select one to start a custom list."
            approved.isEmpty() -> "No alternatives selected. A preferred helper can still run."
            else -> "Automatic selection follows this order. A preferred helper is separate."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (approved != null) {
        TextButton(
            enabled = enabled,
            onClick = { onChange { it.copy(approvedWorkerUids = null) } }
        ) { Text("Use all eligible helpers") }
    }
    order.forEachIndexed { index, uid ->
        val profile = byUid[uid]
        val name = profile?.name ?: stringResource(R.string.v0950_text_1cadbef7c7)
        val reason = remember(profile, blockedReason) { profile?.let(blockedReason) }
        val checked = uid in approvedIds
        // A disabled or deleted model can always be removed from a saved list.
        val editable = enabled && (checked || (profile != null && reason == null))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).testTag("ultra_approved_$uid")
                    .toggleable(checked, enabled = editable, role = Role.Checkbox) { include ->
                        onChange { current ->
                            val ids = current.approvedWorkerUids.orEmpty()
                            current.copy(approvedWorkerUids = if (include) (ids + uid).distinct() else ids.filterNot { it == uid })
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Checkbox(checked, onCheckedChange = null, enabled = editable)
                Column(Modifier.weight(1f)) {
                    Text(if (checked) "${index + 1}. $name" else name, style = MaterialTheme.typography.bodyMedium)
                    if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (checked && index > 0) {
                IconButton(
                    enabled = enabled,
                    modifier = Modifier.testTag("ultra_move_up_$uid"),
                    onClick = {
                        onChange { current ->
                            val ids = current.approvedWorkerUids?.distinct()?.toMutableList() ?: return@onChange current
                            val position = ids.indexOf(uid)
                            if (position > 0) ids.add(position - 1, ids.removeAt(position))
                            current.copy(approvedWorkerUids = ids)
                        }
                    }
                ) {
                    Icon(Icons.Rounded.ArrowUpward, "Move $name up")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewModeControls(
    config: ModelDelegationSettings,
    mode: DelegationReviewMode,
    enabled: Boolean,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    val fixed = config.processingOwnership == 0
    Text("The reviewer receives the task and the helper’s draft. It must use a different model from both the helper and the main profile.", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DelegationReviewMode.entries.forEach { choice ->
            val label = when (choice) {
                DelegationReviewMode.OFF -> "Off"
                DelegationReviewMode.BEST_EFFORT -> "Best effort"
                DelegationReviewMode.REQUIRED -> "Required"
            }
            FilterChip(
                selected = mode == choice,
                enabled = enabled && (!fixed || (mode != DelegationReviewMode.OFF && choice != DelegationReviewMode.OFF)),
                label = { Text(label) },
                onClick = {
                    onChange {
                        it.copy(
                            reviewerEnabled = choice != DelegationReviewMode.OFF,
                            reviewMode = choice
                        )
                    }
                }
            )
        }
    }
    if (fixed) Text("Set Helper preference below 100% in Research to turn review on or off.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ReviewLimits(
    config: ModelDelegationSettings,
    enabled: Boolean,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    UltraNumberRow("Review time (seconds)", config.reviewTimeoutSeconds, 15..120, 15, enabled, stringResource(R.string.v0950_text_728ba059a7)) { value ->
        onChange { it.copy(reviewTimeoutSeconds = value) }
    }
    UltraNumberRow("Review output (tokens)", config.reviewerOutputTokens, 128..1024, 64, enabled, stringResource(R.string.v0950_text_3880f8f654)) { value ->
        onChange { it.copy(reviewerOutputTokens = value) }
    }
    UltraNumberRow("Minimum score", config.reviewerMinimumScore, 0..100, 5, enabled, stringResource(R.string.v0950_text_c0abd23f65)) { value ->
        onChange { it.copy(reviewerMinimumScore = value) }
    }
    UltraNumberRow("Review retries", config.reviewerRetryLimit, 0..5, 1, enabled, stringResource(R.string.v0950_text_e39c1d939f)) { value ->
        onChange { it.copy(reviewerRetryLimit = value) }
    }
    UltraSwitchRow("Apply corrections", config.reviewerAutoCorrect, enabled, "Replace the draft with accepted corrections.") { value ->
        onChange { it.copy(reviewerAutoCorrect = value) }
    }
}
