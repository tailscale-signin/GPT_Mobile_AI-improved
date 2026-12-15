package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import java.util.UUID

/** Identity captured by an open composer editor; never a reference to the current mutable room. */
internal data class IntelligenceComposerOwner(val chatId: Int, val identity: String, val temporary: Boolean) {
    fun canApply(current: IntelligenceComposerOwner, ready: Boolean, preparingSend: Boolean): Boolean =
        ready && !preparingSend && identity.isNotBlank() && this == current
}

/** Pure transitions shared by repository writes, migration, and lifecycle tests. */
object ConversationCombinedLifecycle {
    fun ensureIdentity(current: AppFeatureSettings, chatId: Int, preferredIdentity: String? = null): AppFeatureSettings {
        require(chatId > 0) { "Persist the conversation before saving its settings." }
        if (!current.conversationIdentities[chatId].isNullOrBlank()) return current
        val identity = preferredIdentity?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
        check(identity !in current.conversationIdentities.values) { "Another conversation owns this identity." }
        return current.copy(conversationIdentities = current.conversationIdentities + (chatId to identity))
    }

    /** A queued preference write must still belong to the same live conversation. */
    fun saveIntelligenceEffort(
        current: AppFeatureSettings,
        chatId: Int,
        expectedIdentity: String,
        effort: IntelligenceEffort?
    ): AppFeatureSettings {
        require(chatId > 0 && expectedIdentity.isNotBlank())
        check(current.conversationIdentities[chatId] == expectedIdentity) { "The conversation identity changed." }
        check(chatId !in current.combinedSettingsDeletions) { "The conversation is being deleted." }
        return current.copy(
            conversationIntelligenceEffort = if (effort == null) current.conversationIntelligenceEffort - chatId else current.conversationIntelligenceEffort + (chatId to effort),
            deferredConversationIntelligenceEffort = current.deferredConversationIntelligenceEffort - expectedIdentity
        )
    }

    /** Save both controls under the same room identity and settings transaction. */
    fun saveComposerSettings(
        current: AppFeatureSettings,
        chatId: Int,
        expectedIdentity: String,
        effort: IntelligenceEffort?,
        detail: ResponseDetail?
    ): AppFeatureSettings {
        val updated = saveIntelligenceEffort(current, chatId, expectedIdentity, effort)
        return if (detail == null) updated else saveAnswerDetail(updated, chatId, expectedIdentity, detail)
    }

    const val DRAFT_PROFILE_DEFAULT = "PROFILE_DEFAULT"

    /** Temporary rooms never restore a persisted or saved-state effort preference. */
    fun restoreIntelligenceEffort(
        current: AppFeatureSettings,
        chatId: Int,
        temporary: Boolean,
        draftEffortName: String?
    ): IntelligenceEffort? = when {
        temporary -> IntelligenceEffort.BALANCED
        chatId > 0 -> current.conversationIntelligenceEffort[chatId]
        draftEffortName == DRAFT_PROFILE_DEFAULT -> null
        else -> IntelligenceEffort.entries.firstOrNull { it.name == draftEffortName } ?: IntelligenceEffort.BALANCED
    }

    fun saveAnswerDetail(current: AppFeatureSettings, chatId: Int, expectedIdentity: String, detail: ResponseDetail): AppFeatureSettings {
        require(chatId > 0 && expectedIdentity.isNotBlank())
        check(current.conversationIdentities[chatId] == expectedIdentity) { "The conversation identity changed." }
        check(chatId !in current.combinedSettingsDeletions) { "The conversation is being deleted." }
        return current.copy(
            conversationAnswerDetail = current.conversationAnswerDetail + (chatId to detail),
            deferredConversationAnswerDetail = current.deferredConversationAnswerDetail - expectedIdentity
        )
    }

    fun restoreAnswerDetail(current: AppFeatureSettings, chatId: Int, temporary: Boolean, draftDetailName: String?): ResponseDetail = when {
        temporary -> ResponseDetail.NORMAL
        chatId > 0 -> current.conversationAnswerDetail[chatId] ?: ResponseDetail.NORMAL
        else -> ResponseDetail.entries.firstOrNull { it.name == draftDetailName } ?: ResponseDetail.NORMAL
    }

    fun save(current: AppFeatureSettings, chatId: Int, settings: ConversationCombinedSettings, expectedRevision: Long): AppFeatureSettings {
        require(chatId > 0 && settings.isSupported)
        val previous = current.conversationCombined[chatId] ?: ConversationCombinedSettings()
        check(previous.isSupported) { "These settings require a newer app version." }
        check(previous.revision == expectedRevision) { "Conversation settings changed. Reopen settings before saving." }
        check(current.combinedSettingsJournal[chatId]?.let { !it.roomSettled && it.phase != CombinedSettingsSavePhase.COMMITTED } != true) { "A conversation settings save needs recovery." }
        return current.copy(conversationCombined = current.conversationCombined + (chatId to settings.normalized().copy(revision = Math.addExact(previous.revision, 1))))
    }

    fun copy(current: AppFeatureSettings, sourceId: Int, targetId: Int): AppFeatureSettings {
        require(sourceId != targetId && targetId > 0)
        val source = current.conversationCombined[sourceId]?.normalized()
        if (targetId in current.conversationCombined) {
            check(current.conversationCombined[targetId] == source && current.conversationIdentities[targetId] != current.conversationIdentities[sourceId]) { "Destination already owns different Combined settings." }
            return current
        }
        // Copy the preference only when establishing a new conversation identity.
        // A retried copy must not overwrite the destination's later selection.
        val sourceEffort = current.conversationIntelligenceEffort[sourceId]
        val copyEffort = sourceEffort != null &&
            sourceId !in current.combinedSettingsDeletions &&
            targetId !in current.combinedSettingsDeletions &&
            targetId !in current.conversationIdentities &&
            targetId !in current.conversationIntelligenceEffort
        val sourceDetail = current.conversationAnswerDetail[sourceId]
        val copyDetail = sourceDetail != null &&
            sourceId !in current.combinedSettingsDeletions &&
            targetId !in current.combinedSettingsDeletions &&
            targetId !in current.conversationIdentities &&
            targetId !in current.conversationAnswerDetail
        return current.copy(
            conversationCombined = if (source != null) current.conversationCombined + (targetId to source) else current.conversationCombined,
            conversationIntelligenceEffort = if (copyEffort) current.conversationIntelligenceEffort + (targetId to requireNotNull(sourceEffort)) else current.conversationIntelligenceEffort,
            conversationAnswerDetail = if (copyDetail) current.conversationAnswerDetail + (targetId to requireNotNull(sourceDetail)) else current.conversationAnswerDetail,
            conversationIdentities = current.conversationIdentities + (targetId to (current.conversationIdentities[targetId] ?: UUID.randomUUID().toString()))
        )
    }

    fun adopt(current: AppFeatureSettings, sourceId: Int, targetId: Int, expectedIdentity: String): AppFeatureSettings {
        require(targetId > 0)
        if (sourceId == targetId || current.conversationIdentities[targetId] == expectedIdentity) return current
        check(current.conversationIdentities[sourceId] == expectedIdentity) { "The draft belongs to another conversation." }
        check(targetId !in current.conversationCombined && targetId !in current.conversationIdentities) { "Destination conversation already has settings." }
        check(current.combinedSettingsJournal[sourceId]?.roomSettled != false) { "Finish the settings save before adopting this identity." }
        val source = current.conversationCombined[sourceId]
        return current.copy(
            conversationCombined = (current.conversationCombined - sourceId).let { if (source == null) it else it + (targetId to source) },
            conversationIntelligenceEffort = (current.conversationIntelligenceEffort - sourceId).let { efforts -> current.conversationIntelligenceEffort[sourceId]?.let { efforts + (targetId to it) } ?: efforts },
            conversationAnswerDetail = (current.conversationAnswerDetail - sourceId).let { details -> current.conversationAnswerDetail[sourceId]?.let { details + (targetId to it) } ?: details },
            conversationIdentities = (current.conversationIdentities - sourceId) + (targetId to expectedIdentity),
            combinedSettingsJournal = current.combinedSettingsJournal - sourceId
        )
    }

    fun prepareDeletion(current: AppFeatureSettings, chatId: Int): AppFeatureSettings =
        current.copy(combinedSettingsDeletions = current.combinedSettingsDeletions + (chatId to current.conversationIdentities[chatId].orEmpty()))

    fun delete(current: AppFeatureSettings, chatId: Int): AppFeatureSettings {
        val expected = current.combinedSettingsDeletions[chatId]
        if (expected != null && current.conversationIdentities[chatId].orEmpty() != expected) return current.copy(combinedSettingsDeletions = current.combinedSettingsDeletions - chatId)
        val identity = current.conversationIdentities[chatId]
        return current.copy(
            conversationCombined = current.conversationCombined - chatId,
            conversationIntelligenceEffort = current.conversationIntelligenceEffort - chatId,
            conversationAnswerDetail = current.conversationAnswerDetail - chatId,
            conversationIdentities = current.conversationIdentities - chatId,
            deferredConversationCombined = if (identity == null) current.deferredConversationCombined else current.deferredConversationCombined - identity,
            deferredConversationIntelligenceEffort = if (identity == null) current.deferredConversationIntelligenceEffort else current.deferredConversationIntelligenceEffort - identity,
            deferredConversationAnswerDetail = if (identity == null) current.deferredConversationAnswerDetail else current.deferredConversationAnswerDetail - identity,
            combinedSettingsJournal = current.combinedSettingsJournal - chatId,
            combinedSettingsDeletions = current.combinedSettingsDeletions - chatId
        )
    }

    fun recoverDeletions(current: AppFeatureSettings, existingChatIds: Set<Int>): AppFeatureSettings =
        current.combinedSettingsDeletions.keys.fold(current) { state, id ->
            if (id in existingChatIds) state.copy(combinedSettingsDeletions = state.combinedSettingsDeletions - id) else delete(state, id)
        }
}
