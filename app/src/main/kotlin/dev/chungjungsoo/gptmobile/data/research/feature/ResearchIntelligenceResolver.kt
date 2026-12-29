package dev.chungjungsoo.gptmobile.data.research.feature

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection

internal enum class ResearchSettingsOrigin { TASK_OVERRIDE, CONVERSATION, PLUGIN, VERSIONED_DEFAULT, LEGACY }

internal data class ResolvedResearchIntelligence(val settings: ResearchIntelligenceSettings?, val origin: ResearchSettingsOrigin)

/** Selection precedence does not grant cloud or private-source authority. Dispatch checks those separately. */
internal object ResearchIntelligenceResolver {
    fun resolve(
        features: AppFeatureSettings,
        chatId: Int,
        tools: ChatMcpToolConfig,
        taskOverride: ResearchIntelligenceSettings? = null,
        combinedWriterUid: String? = null
    ): ResolvedResearchIntelligence {
        val conversation = features.conversationResearch[chatId]
        val preset = tools.research?.takeIf { it.researchToggle && it.depth > 0 && it.effortPreset != null }
        val (selected, origin) = when {
            taskOverride != null -> taskOverride to ResearchSettingsOrigin.TASK_OVERRIDE
            // A fresh Research launch freezes the selected routes and clock before dispatch.
            // Older chat preferences can supply missing values, never override this launch.
            preset != null -> {
                val preferences = ResearchIntelligenceSettings.forNewResearch(
                    preset.intelligence ?: conversation?.intelligence ?: features.researchFeature.intelligence
                )
                val managed = if (preferences.supported) {
                    preferences.copy(enabled = true, verification = true).explicit()
                } else {
                    preferences
                }
                managed to ResearchSettingsOrigin.TASK_OVERRIDE
            }
            conversation?.intelligence != null -> conversation.intelligence to ResearchSettingsOrigin.CONVERSATION
            tools.research?.intelligence != null -> tools.research.intelligence to ResearchSettingsOrigin.PLUGIN
            features.researchFeature.intelligence != null -> features.researchFeature.intelligence to ResearchSettingsOrigin.VERSIONED_DEFAULT
            else -> null to ResearchSettingsOrigin.LEGACY
        }
        // Processing may be delegated without changing who answers. Keep the accepted
        // Combined owner and any explicit Writer ahead of the active chat default.
        val writer = when {
            selected?.enabled != true || selected.writerProfile != null -> selected?.writerProfile
            !combinedWriterUid.isNullOrBlank() -> RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, combinedWriterUid)
            preset != null && taskOverride == null -> RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT)
            else -> null
        }
        // Explicit legacy Examiner/reviewer selections survive installing the new policy.
        val examiner = ResearchProfileResolver.examinerUid(features, chatId, tools)
        val reviewer = features.researchFeature.reviewerProfileUid
        return ResolvedResearchIntelligence(
            selected?.let {
                it.copy(
                    writerProfile = writer,
                    examinerProfile = it.examinerProfile ?: examiner.takeIf(String::isNotBlank)?.let { uid -> RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid) },
                    reviewerProfile = it.reviewerProfile ?: reviewer?.takeIf(String::isNotBlank)?.let { uid -> RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid) }
                )
            },
            origin
        )
    }
}
