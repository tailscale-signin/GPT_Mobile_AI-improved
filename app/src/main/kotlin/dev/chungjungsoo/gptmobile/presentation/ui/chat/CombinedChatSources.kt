package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val combinedReference = Regex("""(?i)https?://[^\s<>"`\\]+|\bPMID\s*:?\s*(\d{5,9})\b""")

/** Keep only references between pages. A URL or PMID can straddle a document block. */
internal suspend fun combinedChatSources(
    answer: String,
    events: List<ToolEvent>,
    sources: List<CombinedModelResponse>,
    manifest: CombinedManifestReference?,
    finalAnswer: Boolean,
    loadAnswer: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock>,
    loadSource: suspend (CombinedManifestReference, CombinedModelResponse, Int, Int) -> List<CombinedDocumentBlock>,
    onAnswerLinks: (String) -> Unit = {}
): ChatSources {
    val links = linkedSetOf<String>()
    fun collect(text: String) {
        combinedReference.findAll(text).forEach {
            val pmid = it.groupValues[1]
            links += if (pmid.isEmpty()) it.value else "https://pubmed.ncbi.nlm.nih.gov/$pmid/"
        }
    }
    suspend fun pages(count: Int, fallback: String, load: suspend (Int, Int) -> List<CombinedDocumentBlock>) {
        if (count == 0) return collect(fallback)
        var tail = ""
        var first = 0
        while (first < count) {
            val batch = try {
                load(first, minOf(4, count - first))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (batch.isEmpty()) return collect(fallback)
            for (block in batch) {
                if (block.sequence != first) return collect(fallback)
                val text = tail + block.text
                first++
                // Retain a possible split identifier without buffering a long single-line reply.
                val split = if (first == count) {
                    text.length
                } else {
                    text.lastIndexOfAny(
                        charArrayOf(' ', '\n', '\r', '\t'),
                        startIndex = (text.length - 32).coerceAtLeast(0)
                    ).coerceAtLeast(0)
                }
                collect(text.substring(0, split))
                tail = text.substring(split)
            }
        }
    }
    if (finalAnswer && manifest != null && !manifest.materialized) {
        pages(manifest.blockCount, answer) { start, size -> loadAnswer(manifest, start, size) }
    } else {
        collect(answer)
    }
    // References offered by contributors are not necessarily cited in the synthesis.
    if (finalAnswer) onAnswerLinks(links.joinToString("\n"))
    sources.forEach { source ->
        val document = source.originalDocument
        if (manifest != null && document != null && source.content.isEmpty()) {
            pages(document.blockCount, "") { start, size -> loadSource(manifest, source, start, size) }
        } else {
            collect(source.content)
        }
    }
    if (!finalAnswer) onAnswerLinks(links.joinToString("\n"))
    sources.forEach { source -> source.evidenceRefs.forEach(::collect) }
    return collectChatSources(links.joinToString("\n"), events)
}

@Composable
internal fun CombinedChatSourcePicker(
    identity: String,
    answer: String,
    events: List<ToolEvent>,
    sources: List<CombinedModelResponse>,
    manifest: CombinedManifestReference?,
    finalAnswer: Boolean,
    loadAnswer: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock>,
    loadSource: suspend (CombinedManifestReference, CombinedModelResponse, Int, Int) -> List<CombinedDocumentBlock>,
    modifier: Modifier = Modifier,
    invocationsByRun: Map<String, List<ModelInvocation>> = emptyMap()
) {
    key(identity, manifest?.revisionId) {
        val collected by produceState(ChatSources(emptyList(), emptyList()) to "", answer, events, sources, manifest, finalAnswer) {
            value = withContext(Dispatchers.IO) {
                var displayedLinks = ""
                val all = combinedChatSources(answer, events, sources, manifest, finalAnswer, loadAnswer, loadSource) {
                    displayedLinks = it
                }
                all to displayedLinks
            }
        }
        val invocations = events.map { it.runId }.distinct().flatMap { invocationsByRun[it].orEmpty() }
        ChatSourcePicker(collected.first, identity, modifier, showEmpty = !finalAnswer, review = sourceReviewInput(collected.second, events, invocations))
    }
}
