package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import dev.chungjungsoo.gptmobile.data.agent.CombinedDocumentBlock
import dev.chungjungsoo.gptmobile.data.agent.CombinedPayload
import dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A compact Combined row holds only a preview. It can end inside a sentence or fence. */
@Composable
internal fun rememberCombinedReplyBody(
    identity: Any,
    displayedText: String,
    manifest: CombinedManifestReference?,
    eligible: Boolean,
    loadBlocks: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock>
): String {
    if (manifest == null || manifest.materialized) return displayedText
    if (!eligible) return ""
    val loader by rememberUpdatedState(loadBlocks)
    val answer by key(identity, manifest) {
        produceState("") {
            value = combinedReplyBody(manifest, loader)
        }
    }
    return answer
}

/** Only the published answer text may inform suggestions. Reject partial and inconsistent reads. */
internal suspend fun combinedReplyBody(
    manifest: CombinedManifestReference,
    loadBlocks: suspend (CombinedManifestReference, Int, Int) -> List<CombinedDocumentBlock>
): String = withContext(Dispatchers.Default) {
    val limit = ChatResponseActionParser.MAX_ANSWER
    // A page normally ends at a paragraph break in its second half. Bound both characters and queries.
    if (manifest.bodyLength !in 1..limit || manifest.blockCount !in 1..(2 * limit / CombinedPayload.PAGE_CHARACTERS)) return@withContext ""
    val body = StringBuilder(manifest.bodyLength)
    var first = 0
    while (first < manifest.blockCount) {
        currentCoroutineContext().ensureActive()
        val count = minOf(CombinedPayload.PAGE_BATCH, manifest.blockCount - first)
        val pages = try {
            loadBlocks(manifest, first, count)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext ""
        }
        if (pages.size != count) return@withContext ""
        for (page in pages) {
            if (page.sequence != first ||
                page.start != body.length ||
                page.text.length !in 1..CombinedPayload.PAGE_CHARACTERS ||
                body.length + page.text.length > manifest.bodyLength
            ) {
                return@withContext ""
            }
            body.append(page.text)
            first++
        }
    }
    val answer = body.toString()
    if (answer.length != manifest.bodyLength || researchHash(answer) != manifest.bodyDigest) return@withContext ""
    combinedVisibleAnswer(AnswerProjection.text(answer), debugMode = false)
}
