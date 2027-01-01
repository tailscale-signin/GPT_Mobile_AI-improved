package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup

internal fun AssistantTimelineItem.isPhotoReport(): Boolean =
    type == AssistantTimelineItemType.TEXT && outputLineage?.origin == OutputOrigin.APPLICATION_REPORT && photoGroups.isNotEmpty()

internal fun List<AssistantTimelineItem>.displayPhotoGroups(): List<PhotoGroup> =
    asSequence().filter { it.isPhotoReport() }.flatMap { it.photoGroups }.take(6).toList()

/** A row the model asked for, and how many text parts of the answer came before it. */
internal data class AnswerPhotos(val afterParts: Int, val group: PhotoGroup)

/** Only the app writes tool items, so model text can never introduce a photo row. */
internal fun List<AssistantTimelineItem>.answerPhotos(): List<AnswerPhotos> {
    if (none { it.type == AssistantTimelineItemType.TOOL && it.photoGroups.isNotEmpty() }) return emptyList()
    var parts = 0
    return buildList {
        for (item in this@answerPhotos) {
            if (item.type == AssistantTimelineItemType.TEXT) parts++
            if (item.type == AssistantTimelineItemType.TOOL) item.photoGroups.filter { it.photos.isNotEmpty() }.forEach { add(AnswerPhotos(parts, it)) }
        }
    }.distinctBy { it.group }.take(6)
}

/** A dedicated app reply may occupy any profile slot. Never project a contributor into a synthesis. */
internal fun primaryPhotoReplyIndex(prompt: MessageV2, replies: List<MessageV2>): Int? {
    var selected: Int? = null
    for ((index, reply) in replies.withIndex()) {
        if (reply.isCombinedSynthesis()) return null
        if (reply.platformType == null || reply.chatId != prompt.chatId || reply.linkedMessageId != prompt.id) continue
        if (reply.effectiveTimeline().any { it.isPhotoReport() || it.profileFailure?.category?.startsWith("PHOTO_") == true }) {
            if (selected != null) return null
            selected = index
        } else if (!reply.currentRunId.isNullOrBlank() || reply.content.isNotBlank()) {
            return null
        }
    }
    return selected
}

internal fun photoFailureMessage(category: String?): String? = when (category) {
    "PHOTO_SEARCH_UNAVAILABLE" -> "Check Web access, Free photo search and your search filters before trying again."
    "PHOTO_SUBJECT_REQUIRED" -> "Enter a short public photo subject without private details or links."
    "PHOTO_PREVIEW_DENIED" -> "The source declined access to its previews. Try another collection."
    "PHOTO_SOURCE_LIMITED" -> "A source is limiting requests. Try another collection or wait before retrying."
    "PHOTO_RESULTS_EMPTY" -> "No photos were available. Try a shorter subject or search again later."
    "PHOTO_SEARCH_MODE_UNSUPPORTED" -> "Photo search is unavailable in this mode. Open a regular chat to search for photos."
    else -> null
}
