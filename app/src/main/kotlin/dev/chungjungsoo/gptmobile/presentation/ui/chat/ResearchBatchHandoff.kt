package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.researchReadinessReason
import dev.chungjungsoo.gptmobile.data.openrouter.BatchResearchPlan
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.WebTurnBindings
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.presentation.ui.setting.acceptsBatchDraft
import dev.chungjungsoo.gptmobile.presentation.ui.setting.batchResearchEnabled

@Composable
internal fun ResearchBatchChoice(
    checked: Boolean,
    count: Int,
    blocked: String?,
    onChange: (Boolean) -> Unit
) {
    val enabled = checked || blocked == null
    Row(
        Modifier.fillMaxWidth().testTag("research_batch_mode")
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Batch Mode", style = MaterialTheme.typography.titleMedium)
            Text(
                blocked ?: if (checked) {
                    val prompts = if (count == 1) "1 prompt" else "$count prompts"
                    "$prompts · Auto searches and reads sources in the app before price review. " +
                        "Choose an OpenRouter model in Batch Mode. Gateway AI routing is skipped. " +
                        "You confirm before sending to the model."
                } else {
                    "Create one prompt per selected question."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Validate the same reviewed rows as a regular research send without arming a later chat send. */
internal fun ResearchReviewDraft.toBatchResearchPlan(
    currentQuestion: String,
    selection: MultiSearchResearchSelection,
    policy: ResearchIntelligenceSettings,
    profileUid: String,
    config: ChatMcpToolConfig
): BatchResearchPlan {
    require(open && valid && matchesQuestion(currentQuestion)) { "Review the current question and its tasks." }
    require(selection.researchToggle && selection.depth > 0 && profileUid.isNotBlank()) { "Select a research profile." }
    require(
        !config.allToolsDisabled &&
            config.maxTools != 0 &&
            config.maxToolCalls != 0 &&
            config.github == null &&
            config.voiceResponsePolicy?.translationOnly != true
    ) {
        "Check this chat’s tool permissions."
    }
    config.webSearch?.validationError()?.let { throw IllegalArgumentException(it) }
    val level = requireNotNull(selection.effortPreset)
    val rows = selected
    val reviewed = ReviewedResearchPlan.approve(prompt, rows, format.label)
    val accepted = selection.copy(intelligence = policy.validated(), continuation = null)
    return BatchResearchPlan(
        objective = prompt,
        tasks = rows,
        format = format.label,
        scope = accepted.scope,
        profileUid = profileUid,
        level = level.ordinal,
        seconds = policy.wallDeadlineSeconds,
        sourceLimit = requireNotNull(accepted.presetSourceTarget),
        selection = accepted,
        config = config.copy(
            intelligenceEffort = level,
            research = accepted,
            reviewedResearchPlan = reviewed,
            webLinks = if (config.webSearch?.mode == WebSearchMode.LINKS_ONLY) WebTurnBindings.messageLinks(prompt).toList() else emptyList()
        )
    )
}

internal fun ChatViewModel.prepareResearchBatch(
    draft: ResearchReviewDraft,
    selection: MultiSearchResearchSelection,
    participants: List<String>,
    features: AppFeatureSettings
): BatchResearchPlan {
    val room = chatRoom.value
    val startup = startupDestination && !startupFirstTurnAccepted.value
    val current = startupSelection.value
    val tools = chatToolConfig.value
    val settings = featureSettings.value
    require(
        room.acceptsBatchDraft() &&
            !PrivacyModeStore.active() &&
            (!startup || current.ready && !current.updating && !current.privacySelected) &&
            settings.batchResearchEnabled() &&
            !settings.spendBudget.enforced
    ) { "Check privacy and Batch Mode settings." }
    require(
        isLoaded.value &&
            roomLoadError.value == null &&
            !pendingResearchEffort.value &&
            sendPreparation.value.isEmpty() &&
            selectedAttachments.value.isEmpty()
    ) { "Finish preparing this question and remove any attachments." }
    val ultra = settings.ultraIntelligenceEnabled
    val latest = tools.research?.forResearchEditor(tools.intelligenceEffort?.availableWhen(ultra))?.availableForReview(ultra)
    val uids = if (startup) current.profileUids else activePlatformUids.value
    require(latest == selection && features == settings && participants == uids) { "Review the updated research settings." }
    val eligible = uids.filterNot { it in disabledPlatformUids.value }
    val uid = if (startup) eligible.firstOrNull() else nextMessageProfileUid.value ?: room.combinedPrimaryUid?.takeIf { it in eligible } ?: eligible.firstOrNull()
    val profile = requireNotNull(platformsInApp.value.singleOrNull { it.enabled && it.uid == uid && it.uid in eligible }) {
        "Choose an available research profile."
    }
    researchReadinessReason(selection, settings, profile.uid, !profile.disableAllTools && !profile.disableRemoteTools)
        ?.let { throw IllegalArgumentException(it) }
    val policy = ResearchIntelligenceSettings.forNewResearch(selection.intelligence ?: settings.researchFeature.intelligence)
    val web = composerWebSearch.value ?: tools.webSearch ?: settings.profileBehavior[profile.uid]?.webSearch
    return draft.toBatchResearchPlan(question.text.toString(), selection, policy, profile.uid, tools.copy(webSearch = web))
}
