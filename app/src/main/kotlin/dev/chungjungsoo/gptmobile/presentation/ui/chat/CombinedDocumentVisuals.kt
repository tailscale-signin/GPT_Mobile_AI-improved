package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.compositionLocalOf
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalCombinedDocumentVisuals = compositionLocalOf { CombinedDocumentVisuals() }

/** Keep the Markdown tree and its source offsets intact for highlights, citations and search. */
internal data class CombinedDocumentVisuals(
    val skipLeading: Boolean = false,
    val trailingPayload: String? = null,
    val trailingDemo: UiDemoSpec? = null,
    val syntheticOpening: Boolean = false,
    val syntheticClosing: Boolean = false
) {
    fun codeFor(fragment: String, start: Int, end: Int, length: Int): String? = when {
        start == 0 && skipLeading -> null
        end == length && trailingPayload != null -> trailingPayload
        else -> fragment
    }
}

// Match the inline visual budget. Limit page reads separately for unusually short storage blocks.
private const val MAX_FENCE_CHARACTERS = 32768 + 256
private const val MAX_NEIGHBORS = 9

private fun String.visualFenceLanguage(): String? {
    if (length !in 3..256) return null
    val line = trimStart(' ')
    if (length - line.length > 3) return null
    val marker = line.firstOrNull() ?: return null
    if (marker != '`' && marker != '~') return null
    val size = line.takeWhile { it == marker }.length
    if (size < 3) return null
    return line.drop(size).trim().takeIf { it.isEmpty() || it.equals("json", true) || it.equals(UiDemoProjection.LANGUAGE, true) || AnswerDataset.isVisualFence(it) }
}

private fun CombinedDocumentBlock.mayContinueVisual(): Boolean =
    closingFence.isNotEmpty() && (openingFence.visualFenceLanguage() != null || text.lineSequence().any { it.visualFenceLanguage() != null })

/**
 * Saved Combined replies and original tabs can be opened at any block. Resolve either edge
 * independently from the same verified page loader. Only the real opening block owns the card.
 */
internal suspend fun combinedDocumentVisuals(
    block: CombinedDocumentBlock,
    count: Int,
    read: suspend (Int) -> CombinedDocumentBlock
): CombinedDocumentVisuals {
    if (count < 2 || block.openingFence.isEmpty() && block.closingFence.isEmpty()) return CombinedDocumentVisuals()
    return withContext(Dispatchers.Default) {
        val pages = ArrayDeque<CombinedDocumentBlock>()
        pages.add(block)
        suspend fun neighbor(index: Int): CombinedDocumentBlock? = try {
            read(index).takeIf { it.sequence == index }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing adjacent page must not hide readable text on this page.
            null
        }
        while (pages.first().openingFence.visualFenceLanguage() != null) {
            val first = pages.first()
            if (first.sequence == 0 || block.sequence - first.sequence >= MAX_NEIGHBORS || block.start - first.start >= MAX_FENCE_CHARACTERS) break
            val previous = neighbor(first.sequence - 1) ?: break
            if (previous.start + previous.text.length != first.start || previous.closingFence.isEmpty()) break
            pages.addFirst(previous)
        }
        while (pages.last().mayContinueVisual()) {
            val last = pages.last()
            val after = last.start + last.text.length - (block.start + block.text.length)
            if (last.sequence >= count - 1 || last.sequence - block.sequence >= MAX_NEIGHBORS || after >= MAX_FENCE_CHARACTERS) break
            val next = neighbor(last.sequence + 1) ?: break
            if (next.start != last.start + last.text.length || next.openingFence.visualFenceLanguage() == null) break
            pages.addLast(next)
        }
        if (pages.size == 1) return@withContext CombinedDocumentVisuals()
        val prefix = pages.first().openingFence
        val source = pages.joinToString("", prefix = prefix) { it.text }
        val from = prefix.length + block.start - pages.first().start
        val to = from + block.text.length
        var skipLeading = false
        var trailingPayload: String? = null
        AnswerDatasetProjection.scan(source, includeJson = true) { start, end, body, close ->
            if (start < prefix.length || close < 0 || end - start > MAX_FENCE_CHARACTERS) return@scan
            val leading = start < from && end > from
            val trailing = start in from until to && end > to
            if (!leading && !trailing) return@scan
            val language = source.substring(start, body).visualFenceLanguage() ?: return@scan
            val payload = source.substring(body, close).trimEnd('\r', '\n')
            if (VisualFenceAdapter.parse(language, payload) == null) return@scan
            if (leading) skipLeading = true
            if (trailing) trailingPayload = payload
        }
        var demo: UiDemoSpec? = null
        UiDemoProjection.single(source)?.let { fence ->
            if (fence.start >= prefix.length) {
                val leading = fence.start < from && fence.end > from
                val trailing = fence.start in from until to && fence.end > to
                if (leading || trailing) {
                    fence.decode(source)?.let { valid ->
                        if (leading) skipLeading = true
                        if (trailing) {
                            trailingPayload = valid.json
                            demo = valid
                        }
                    }
                }
            }
        }
        CombinedDocumentVisuals(skipLeading, trailingPayload, demo)
    }
}
