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
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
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

/** A search snippet can end inside a reasoning tag. Never render its raw first frame. */
internal fun favoriteSnippet(value: String, limit: Int = 240): String {
    val source = ConversationSubject.withoutMetadata(value.take(limit))
    val visible = if ('<' in source) VoiceSpeechText.richDetails(source, final = false) else source
    return UiDemoProjection.readable(visible).take(240)
}

/** A GitHub ticker or the search index's archive placeholder is not proof of a readable answer. */
internal fun MessageV2.hasImmediateFavoriteText(github: Boolean): Boolean =
    !github &&
        activeRevisionIndex < 0 &&
        content != "Saved reply · open to read" &&
        favoriteSnippet(content).isNotBlank() &&
        ResponseStatusPolicy.permitsAggregateHighlight(timeline)

private fun List<AssistantTimelineItem>.answerText(): String =
    filter(ResponseStatusPolicy::permitsHighlight).joinToString("") { it.content }

private fun List<AssistantTimelineItem>.matchesText(text: String): Boolean {
    var offset = 0
    for (part in this) {
        if (!text.startsWith(part.content, offset)) return false
        offset += part.content.length
    }
    return offset == text.length
}

/** An intentionally empty Voice projection must never fall back to the stored answer. */
internal fun favoriteCopyText(presentation: FavoritePresentation, voice: FavoriteVoiceDetails?, markdown: Boolean): String {
    if (presentation.progressOnly) return ""
    val visible = voice?.text ?: presentation.text.ifBlank {
        if (presentation.hasHighlightableContent) presentation.timeline.answerText() else ""
    }
    val source = UiDemoProjection.readable(visible)
    return if (markdown) source else favoritePlainText(source)
}

/** Voice transcripts render rich details as a single cleaned answer, even across tool calls. */
internal fun MessageV2.favoriteVoiceDetails(): FavoriteVoiceDetails? {
    if (effectiveCombinedManifest() != null || effectiveCombinedSources().isNotEmpty() || effectiveRunId()?.startsWith("combined-synthesis:") == true) return null
    val aggregate = ConversationSubject.withoutMetadata(effectiveContent())
    val timeline = effectiveTimeline()
    val parts = timeline.filter { it.type == AssistantTimelineItemType.TEXT }
    val raw = aggregate.ifBlank {
        if (!ResponseStatusPolicy.hasTimelineAnswer(timeline)) return null
        parts.answerText()
    }
    val rich = VoiceSpeechText.richDetails(raw)
    if (rich.isBlank()) return FavoriteVoiceDetails("", false)
    if (rich == raw && (aggregate.isBlank() || parts.isEmpty() || parts.singleOrNull()?.content == raw)) return null
    // Earlier readers annotated the original timeline. Only retry that layout
    // when its entire text is verified and no hidden reasoning can reappear.
    val original = VoiceSpeechText.withoutReasoning(raw)
    val allowOriginal = raw.length <= INLINE_RESPONSE_RENDER_CHARACTERS &&
        (if (parts.isEmpty()) raw == original else parts.matchesText(original))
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
    val manifest: CombinedManifestReference?,
    val progressOnly: Boolean = false,
    private val permitsTextHighlights: Boolean = ResponseStatusPolicy.permitsAggregateHighlight(timeline)
) {
    private val hasText = text.isNotBlank() || ResponseStatusPolicy.hasTimelineAnswer(timeline)
    val hasHighlightableContent = !progressOnly && (manifest != null || hasText && permitsTextHighlights)

    fun actions(voice: FavoriteVoiceDetails?, source: CombinedOriginalSourceReader?): FavoriteActions {
        val readable = voice?.text?.isNotBlank()
        return FavoriteActions(
            highlight = source != null || (hasHighlightableContent && readable != false),
            copy = !progressOnly && (readable ?: hasText)
        )
    }
}

internal data class FavoriteActions(val highlight: Boolean, val copy: Boolean)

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
    val text = projected?.text ?: visible
    val parts = events.filter { it.type == AssistantTimelineItemType.TEXT || it.type == AssistantTimelineItemType.LEGACY_ORDER }
    val progressOnly = projected?.progressOnly == true

    // Keep the original control flags even when the cleaned answer needs a single fallback paragraph.
    fun cleaned(answer: String, verified: List<AssistantTimelineItem>) =
        FavoritePresentation(answer, verified, combined, manifest, progressOnly, ResponseStatusPolicy.permitsAggregateHighlight(parts))

    // A stale timeline can still contain the original reasoning, even when the
    // aggregate has been cleaned. Inspect split tags together before rendering.
    val safe = if ('<' in text) VoiceSpeechText.withoutReasoning(text) else text
    if (parts.any { it.type == AssistantTimelineItemType.LEGACY_ORDER }) {
        return FavoritePresentation(safe, parts.filter { it.type == AssistantTimelineItemType.LEGACY_ORDER }, combined, manifest, progressOnly)
    }
    if (safe != text) {
        // Keep verified public text in its original parts so saved page ordinals still match.
        val verified = parts.takeIf { safe.isNotBlank() && it.matchesText(safe) }.orEmpty()
        return cleaned(safe, verified)
    }
    if (parts.any { '<' in it.content }) {
        val joined = parts.joinToString("") { it.content }
        if (VoiceSpeechText.withoutReasoning(joined) != joined) {
            val answer = if (safe.isBlank() && ResponseStatusPolicy.hasTimelineAnswer(parts)) VoiceSpeechText.withoutReasoning(parts.answerText()) else safe
            return cleaned(answer, emptyList())
        }
    }
    return FavoritePresentation(safe, parts, combined, manifest, progressOnly)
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
