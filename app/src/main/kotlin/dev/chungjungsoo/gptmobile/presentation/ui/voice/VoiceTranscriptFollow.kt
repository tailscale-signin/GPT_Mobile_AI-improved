package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionCursor
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import kotlinx.coroutines.flow.StateFlow

/** The message slot, including a historical revision, is assigned by the transcript itself. */
internal val LocalSpokenMessage = compositionLocalOf<VoiceMessageIdentity?> { null }
internal val LocalVoiceTranscript = compositionLocalOf<VoiceTranscriptReader?> { null }

internal class VoiceTranscriptReader(
    val message: VoiceMessageIdentity,
    val presentationId: Long,
    val cursor: StateFlow<VoiceCaptionCursor>,
    val session: State<VoiceState>
) {
    var detached by mutableStateOf(false)
    var viewport by mutableStateOf<LazyListState?>(null)
    val speaking get() = session.value.phase == VoicePhase.SPEAKING
}

/** No playback state is written to the chat, retained after leaving, or shared with Voice. */
@Composable
internal fun VoiceTranscriptFollow(session: VoiceState, controls: VoiceMessageControls, cursor: StateFlow<VoiceCaptionCursor>?, content: @Composable () -> Unit) {
    val current = rememberUpdatedState(session)
    val id = session.captionPresentationId
    // Playback releases active on completion. Only this presentation may retain the last word.
    var heard by remember(cursor, id) { mutableStateOf<VoiceMessageIdentity?>(null) }
    val active = controls.active
    if (session.phase == VoicePhase.SPEAKING && active != null && !session.readingDetails) {
        SideEffect { heard = active }
    }
    val owner = when {
        session.readingDetails -> null
        session.phase == VoicePhase.SPEAKING -> active
        session.phase == VoicePhase.PAUSED && session.followUpsReady && (active == null || active == heard) -> heard
        else -> null
    }
    val reader = remember(cursor, id, owner) {
        if (cursor != null && owner != null) VoiceTranscriptReader(owner, id, cursor, current) else null
    }
    CompositionLocalProvider(LocalVoiceTranscript provides reader, content = content)
}

/** Take viewport ownership only for a loaded reply. The ordinary generation follower yields. */
@Composable
internal fun rememberVoiceScrollOwner(
    list: LazyListState,
    messages: List<List<MessageV2>>,
    firstTurn: Int,
    headers: Int,
    revealingRunId: String?,
    ready: Boolean,
    dragging: Boolean
): VoiceTranscriptReader? {
    val reader = LocalVoiceTranscript.current ?: return null
    if (!reader.speaking || !ready) return null
    val turn = remember(messages, reader.message) {
        messages.indexOfLast { row -> row.any { it.voiceIdentity() == reader.message } }
    }
    if (turn < firstTurn) return null
    LaunchedEffect(reader, dragging) {
        if (dragging) reader.detached = true
    }
    // Keep playing and marking words. Yield only list movement until the
    // prompt return and the one-shot sweep finish, including cancellation.
    if (reader.message.runId == revealingRunId) return reader
    val index = turn - firstTurn + headers
    DisposableEffect(reader, list) {
        reader.viewport = list
        onDispose { reader.viewport = null }
    }
    // A browsed-away row may have been removed from composition. Restore its list
    // item first, then let the measured text bring just the active line into view.
    LaunchedEffect(reader, index, list, reader.detached, dragging) {
        val info = list.layoutInfo
        if (!reader.detached && !dragging && index in 0 until info.totalItemsCount && info.visibleItemsInfo.none { it.index == index }) {
            list.scrollToItem(index)
        }
    }
    return reader
}

@Composable
internal fun VoiceFollowButton(reader: VoiceTranscriptReader) {
    if (reader.detached) {
        FilledTonalButton(onClick = { reader.detached = false }, modifier = Modifier.testTag("voice_transcript_follow")) {
            Text("Follow")
        }
    }
}
