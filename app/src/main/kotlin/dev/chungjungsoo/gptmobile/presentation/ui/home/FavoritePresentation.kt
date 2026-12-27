package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.github.GitHubDesignChecklist
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedOriginalSourceReader
import dev.chungjungsoo.gptmobile.presentation.ui.chat.INLINE_RESPONSE_RENDER_CHARACTERS
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseStatusPolicy
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedVisibleAnswer
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedVisibleTimeline
import dev.chungjungsoo.gptmobile.presentation.ui.chat.gitHubResponsePresentation
import dev.chungjungsoo.gptmobile.presentation.ui.chat.sourceMessage

internal data class FavoritePreview(
    val message: MessageV2,
    val persistHighlights: Boolean,
    val originalSource: CombinedOriginalSourceReader? = null,
    val voiceDetails: FavoriteVoiceDetails? = null
)

internal data class FavoriteVoiceDetails(val text: String, val allowOriginal: Boolean)

/** Voice transcripts render rich details as a single cleaned answer, even across tool calls. */
internal fun MessageV2.favoriteVoiceDetails(): FavoriteVoiceDetails? {
    if (effectiveCombinedManifest() != null || effectiveCombinedSources().isNotEmpty() || effectiveRunId()?.startsWith("combined-synthesis:") == true) return null
    val raw = ConversationSubject.withoutMetadata(effectiveContent())
    val rich = VoiceSpeechText.richDetails(raw)
    if (rich.isBlank()) return if (raw.isBlank()) null else FavoriteVoiceDetails("", false)
    val parts = effectiveTimeline().filter { it.type == AssistantTimelineItemType.TEXT }
    if (rich == raw && (parts.isEmpty() || parts.singleOrNull()?.content == raw)) return null
    // Earlier readers annotated the original timeline. Only retry that layout
    // when its entire text is verified and no hidden reasoning can reappear.
    val allowOriginal = raw.length <= INLINE_RESPONSE_RENDER_CHARACTERS &&
        raw == VoiceSpeechText.withoutReasoning(raw) &&
        (parts.isEmpty() || parts.sumOf { it.content.length.toLong() } == raw.length.toLong() && parts.joinToString("") { it.content } == raw)
    return FavoriteVoiceDetails(rich, allowOriginal)
}

/** The visible page is rechecked for privacy and ownership while the reader is open. */
internal fun FavoritePreview.isCurrentFavorite(request: MessageV2, visible: List<MessageV2>): Boolean =
    request.isFavorite && message.isFavorite && message.matchesFavoriteVersion(request) && request in visible

/** A retry can replace the latest run without changing its message ID or selected index. */
internal fun MessageV2.matchesFavoriteVersion(request: MessageV2): Boolean =
    chatId == request.chatId &&
        id == request.id &&
        platformType == request.platformType &&
        activeRevisionIndex == request.activeRevisionIndex &&
        currentRunId == request.currentRunId &&
        (activeRevisionIndex < 0 || hasHistoricalRevisionSelected()) &&
        (!request.hasHistoricalRevisionSelected() || request.effectiveRunId() == effectiveRunId())

internal data class FavoritePresentation(
    val text: String,
    val timeline: List<AssistantTimelineItem>,
    val combined: Boolean,
    val manifest: CombinedManifestReference?
) {
    val hasHighlightableContent: Boolean
        get() = text.isNotBlank() || manifest != null || ResponseStatusPolicy.hasTimelineAnswer(timeline)
}

/** Mirror the saved answer shown by ChatScreen and ChatBubble before Markdown offsets are computed. */
internal fun MessageV2.favoritePresentation(github: Boolean): FavoritePresentation {
    val manifest = effectiveCombinedManifest()
    val combined = manifest != null || effectiveCombinedSources().isNotEmpty() || effectiveRunId()?.startsWith("combined-synthesis:") == true
    val raw = ConversationSubject.withoutMetadata(effectiveContent())
    val timeline = effectiveTimeline()
    val visible = when {
        manifest != null -> raw
        combined -> combinedVisibleAnswer(raw, debugMode = false)
        github -> raw.trimStart('\n', '\r').let { GitHubDesignChecklist.visibleText(it) }
        else -> raw
    }
    val projected = if (github && !combined) gitHubResponsePresentation(visible, timeline) else null
    val events = when {
        projected != null -> projected.timeline
        combined && raw != visible -> combinedVisibleTimeline(timeline, visible)
        else -> timeline
    }
    return FavoritePresentation(projected?.text ?: visible, events.filter { it.type == AssistantTimelineItemType.TEXT }, combined, manifest)
}

/** Only a local, explicitly starred reply can be shown outside the Gateway history. */
internal fun ChatRoomV2.permitsAttachedFavorite(): Boolean =
    id > 0 && !isTemporary && !privacyModeEnabled && !privacyModeLocked

internal fun List<MessageV2>.visibleFavorites(attached: Set<Int>, rooms: List<ChatRoomV2>): List<MessageV2> {
    val allowed = rooms.filter { it.permitsAttachedFavorite() }.mapTo(mutableSetOf()) { it.id }
    return filter { it.isFavorite && it.platformType != null && (it.chatId !in attached || it.chatId in allowed) }
}

/** A source tab can point at an older attempt retained by the synthesis.
 * Only a contributor whose stored row owns that exact reply can reuse its document.
 */
internal fun MessageV2.favoriteContributor(synthesis: MessageV2): CombinedModelResponse? {
    if (chatId != synthesis.chatId || id == synthesis.id || linkedMessageId <= 0 || linkedMessageId != synthesis.linkedMessageId) return null
    val source = synthesis.effectiveCombinedSources().firstOrNull { it.platformUid == platformType && it.originalDocument != null } ?: return null
    return source.takeIf { sourceMessage(this, it).effectiveRunId() == effectiveRunId() }
}
