package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.conversation.ResponseHighlightStore
import dev.chungjungsoo.gptmobile.data.conversation.ResponseMark
import dev.chungjungsoo.gptmobile.data.conversation.highlightEditIndex
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedManifest
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidents
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues
import dev.chungjungsoo.gptmobile.presentation.ui.chat.INLINE_RESPONSE_RENDER_CHARACTERS
import dev.chungjungsoo.gptmobile.presentation.ui.chat.chatRenderCacheRetentionAllowed
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class FavoriteInk(val color: Int, val label: String, val count: Int)

internal data class FavoriteHighlights(
    val inks: List<FavoriteInk> = emptyList(),
    val preview: MessageV2? = null,
    val voiceDetails: FavoriteVoiceDetails? = null
) {
    fun includes(color: Int?): Boolean = color == null || inks.any { it.color == color }
}

internal data class FavoriteInkResults(val messages: List<MessageV2>, val filter: Int?, val pending: Boolean)

internal fun favoriteInkResults(
    messages: List<MessageV2>,
    highlights: Map<Int, FavoriteHighlights>,
    filter: Int?
): FavoriteInkResults {
    if (filter == null) return FavoriteInkResults(messages, null, false)
    // A refreshed page loads one chat at a time. Unknown replies must not become tap targets.
    val pending = messages.any { it.id > 0 && it.chatId > 0 && it.id !in highlights }
    val matching = messages.filter { highlights[it.id]?.includes(filter) == true }
    return if (matching.isEmpty() && !pending) {
        FavoriteInkResults(messages, null, false)
    } else {
        FavoriteInkResults(matching, filter, pending)
    }
}

internal fun MessageV2.favoriteResponseIdentity(): String =
    "$id:${platformType.orEmpty()}:${effectiveRunId().orEmpty()}:$activeRevisionIndex:"

// Opacity and custom display names can differ for the same ink. Isolation is by colour.
internal fun favoritePalette(inks: List<FavoriteInk>): List<FavoriteInk> =
    inks.groupBy { it.color }.values.map { group -> group.first().copy(count = group.sumOf { it.count }) }

internal fun summarizeFavoriteHighlights(
    snippet: MessageV2,
    reply: FavoritePreview?,
    loadMarks: (MessageV2) -> List<ResponseMark>
): FavoriteHighlights {
    val full = reply?.message ?: return FavoriteHighlights()
    if (!reply.persistHighlights ||
        reply.voiceDetails?.text?.isBlank() == true ||
        !full.matchesFavoriteVersion(snippet) ||
        full.effectivePrivacyProtectedValues().isNotEmpty()
    ) {
        return FavoriteHighlights()
    }

    // Reading a legacy file may migrate it. Only a verified owner may claim it.
    val marks = loadMarks(full)
    if (marks.isEmpty()) return FavoriteHighlights()
    val inks = favoritePalette(
        marks.map {
            val name = it.label.trim().ifBlank { "#" + (it.color and 0xffffff).toString(16).padStart(6, '0').uppercase() }
            FavoriteInk(it.color, name, 1)
        }
    )
    // Large replies still expose all their colours. Only the inline rendering is bounded.
    val timeline = full.effectiveTimeline()
    val withinPreviewBudget = full.effectiveCombinedManifest() == null &&
        reply.originalSource == null &&
        full.effectiveContent().length <= INLINE_RESPONSE_RENDER_CHARACTERS &&
        timeline.size <= 32 &&
        timeline.sumOf { it.content.length.toLong() } <= INLINE_RESPONSE_RENDER_CHARACTERS
    return FavoriteHighlights(inks, full.takeIf { withinPreviewBudget }, reply.voiceDetails.takeIf { withinPreviewBudget })
}

private val favoriteInkDispatcher = Dispatchers.IO.limitedParallelism(2)

internal suspend fun readFavoriteHighlights(
    root: File,
    message: MessageV2,
    load: suspend (MessageV2) -> FavoritePreview?
): FavoriteHighlights {
    if (message.id <= 0 || message.chatId <= 0 || !chatRenderCacheRetentionAllowed()) return FavoriteHighlights()
    return try {
        // Latest snippets can skip the full read when no mark file exists. Historical
        // snippets lack the selected run, so resolve their owner before any lookup.
        if (message.activeRevisionIndex < 0) {
            val candidate = ResponseHighlightStore.forResponse(root, message.chatId, message.favoriteResponseIdentity(), message.currentRunId, editIndex = 0)
            if (!candidate.hasSavedFile()) return FavoriteHighlights()
        }
        val full = load(message)
        if (!chatRenderCacheRetentionAllowed()) return FavoriteHighlights()
        summarizeFavoriteHighlights(message, full) { owner ->
            ResponseHighlightStore.forResponse(root, owner.chatId, owner.favoriteResponseIdentity(), owner.effectiveRunId(), owner.highlightEditIndex()).load()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // One unreadable annotation file must not hide the saved reply or its neighbours.
        FavoriteHighlights()
    }
}

/** Only the current page is observed. Drop annotations as soon as the privacy boundary changes. */
@Composable
internal fun rememberFavoriteHighlights(
    messages: List<MessageV2>,
    load: suspend (MessageV2) -> FavoritePreview?
): Map<Int, FavoriteHighlights> {
    val context = LocalContext.current.applicationContext
    val privateSession by IssueReportIncidents.privateSession.collectAsStateWithLifecycle()
    val allowed = !privateSession && chatRenderCacheRetentionAllowed()
    val latestLoad by rememberUpdatedState(load)
    // Disabled annotation access is a completed, empty result, even for a restored filter.
    if (!allowed) return remember(messages) { messages.associate { it.id to FavoriteHighlights() } }
    val results = remember(messages, allowed) { mutableStateMapOf<Int, FavoriteHighlights>() }
    LaunchedEffect(messages, allowed) {
        if (messages.isEmpty()) return@LaunchedEffect
        val root = withContext(favoriteInkDispatcher) { context.noBackupFilesDir }
        messages.filter { it.id > 0 && it.chatId > 0 }.groupBy { it.chatId }.forEach { (chatId, replies) ->
            launch {
                ResponseHighlightStore.changes(root, chatId).collectLatest {
                    val loader = latestLoad
                    val summaries = withContext(favoriteInkDispatcher) {
                        replies.associate { it.id to readFavoriteHighlights(root, it, loader) }
                    }
                    if (chatRenderCacheRetentionAllowed()) results.putAll(summaries)
                }
            }
        }
    }
    return results
}
