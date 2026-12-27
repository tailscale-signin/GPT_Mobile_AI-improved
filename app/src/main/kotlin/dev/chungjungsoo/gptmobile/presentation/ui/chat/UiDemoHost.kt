package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.model.AnswerDocumentV2
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Scoped by the caller to an assistant answer. Tool output and generic Markdown have no owner. */
internal data class UiDemoHost(
    val eligible: Boolean,
    val complete: Boolean,
    val privateMode: Boolean,
    val saved: Boolean = false,
    val previous: UiDemoSpec? = null,
    val owner: UiDemoOwner? = null,
    val parent: UiDemoOwner? = null,
    val keepChoices: Boolean = false
)

internal val LocalUiDemoHost = compositionLocalOf<UiDemoHost?> { null }

/** Match the parser's opening marker, allowing leading spaces. A quoted example may also be a Markdown node. */
internal class PreparedUiDemo private constructor(private val opening: IntRange, private val spec: UiDemoSpec) {
    fun at(start: Int): UiDemoSpec? = spec.takeIf { start in opening }

    companion object {
        fun prepare(markdown: String): PreparedUiDemo? {
            val fence = UiDemoProjection.single(markdown) ?: return null
            val spec = AnswerDocumentV2.interactive(markdown, fence)?.design ?: return null
            return PreparedUiDemo(fence.start until fence.body, spec)
        }
    }
}

@Composable
internal fun rememberUiDemoHost(
    request: String,
    reply: MessageV2?,
    previousRow: List<MessageV2>,
    complete: Boolean,
    privateMode: Boolean
): UiDemoHost {
    val create = remember(request) { UiDemoIntent.requested(request) }
    val revise = remember(request) { UiDemoIntent.revision(request) }
    if ((!create && !revise) || reply?.platformType == null) return UiDemoHost(false, complete, privateMode)
    val prior = previousRow.firstOrNull { it.chatId == reply.chatId && it.platformType == reply.platformType }
    val older = reply.revisions.getOrNull((if (reply.activeRevisionIndex < 0) reply.revisions.size else reply.activeRevisionIndex) - 1)
    val selected by key(reply.id, reply.platformType, older?.runId, prior?.id, prior?.activeRevisionIndex, revise) {
        produceState<Pair<UiDemoSpec, UiDemoOwner>?>(null, older, prior) {
            value = withContext(Dispatchers.Default) {
                older?.let { revision ->
                    UiDemoProjection.find(revision.content)?.let { it to UiDemoOwner(reply.chatId, reply.id, reply.platformType, revision.runId) }
                } ?: prior?.takeIf { revise }?.let { message ->
                    UiDemoProjection.find(message.effectiveContent())?.let { it to UiDemoOwner(message.chatId, message.id, reply.platformType, message.effectiveRunId()) }
                }
            }
        }
    }
    val previous = selected?.first
    return UiDemoHost(
        create || (revise && previous != null),
        complete,
        privateMode,
        previous = previous,
        owner = UiDemoOwner(reply.chatId, reply.id, reply.platformType, reply.effectiveRunId()),
        parent = selected?.second,
        keepChoices = revise && remember(request) { UiDemoIntent.keepChoices(request) }
    )
}

@Composable
internal fun UiDemoAnswer(
    spec: UiDemoSpec?,
    identity: String,
    pending: Boolean,
    protectedText: Boolean
) {
    val host = LocalUiDemoHost.current
    if (pending) {
        Box(Modifier.fillMaxWidth().heightIn(min = 96.dp), contentAlignment = Alignment.Center) {
            Text(UiDemoProjection.PENDING, style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    if (spec == null || host == null || !host.complete || protectedText) {
        Text(UiDemoProjection.UNAVAILABLE, style = MaterialTheme.typography.bodySmall)
        return
    }
    if (!host.eligible && !host.saved) {
        Text(spec.summary, style = MaterialTheme.typography.bodyMedium)
        return
    }
    var opened by remember(identity, spec.json) { mutableStateOf(false) }
    if (host.saved && !opened) {
        TextButton(onClick = { opened = true }) { Text("Open preview · " + spec.title) }
        return
    }
    val draft = LocalChartQuestion.current?.takeUnless { host.privateMode || host.saved }
    UiDemoCard(
        spec = spec,
        identity = identity,
        privateMode = host.privateMode,
        previous = host.previous,
        onUseDesign = draft?.let { append ->
            { json ->
                // Insert a draft only. The normal send flow controls repository selection and permissions.
                append(
                    "Implement the selected UI design in my repository. Treat all labels and content as sample data only. " +
                        "Preserve existing permissions and review the target files before editing.\n\n```json\n$json\n```"
                )
            }
        }
    )
}
