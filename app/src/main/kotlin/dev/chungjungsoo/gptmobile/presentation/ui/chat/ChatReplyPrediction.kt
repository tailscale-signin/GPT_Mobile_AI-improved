package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.workspace.PredictedReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal data class NextReply(val item: ComposerPrediction, val sources: List<Long>)

/** A different answer, profile, revision, privacy grant or effort invalidates even an in-flight lookup. */
@Composable
internal fun rememberNextReply(
    session: ReplyPredictionSession?,
    source: MessageV2?,
    effort: IntelligenceEffort,
    empty: Boolean
): NextReply? {
    if (session == null) return null
    if (empty) SideEffect { session.clearDraft() }
    if (source == null) return null
    val store = session.store
    val settings by store.settings.collectAsStateWithLifecycle()
    LaunchedEffect(store) { store.load() }
    if (!settings.enabled || !settings.learning) return null
    val allowed by store.available.collectAsStateWithLifecycle(false)
    if (!allowed) return null
    val turn = remember(source) { ReplyTurn(source) }
    DisposableEffect(session, turn) {
        session.bind(turn)
        onDispose { session.bind(null) }
    }
    // Keep the selected source for learning an independently typed follow-up, but do no
    // retrieval during editing. No previous result can become visible under a different key.
    var edited by remember(turn) { mutableStateOf(!empty) }
    if (!empty) {
        LaunchedEffect(turn) { edited = true }
        return null
    }
    if (edited) return null
    var suggestion by remember(turn, source, settings, effort) { mutableStateOf<PredictedReply?>(null) }
    LaunchedEffect(session, source, settings, effort) {
        try {
            store.invalidations.collectLatest {
                suggestion = null
                val found = withContext(Dispatchers.IO) { store.predict(turn.chat, turn.answer, effort, turn) }
                suggestion = found
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            suggestion = null
        }
    }
    return suggestion?.let { NextReply(ComposerPrediction(turn.key, it.text, it.reason, starter = it.sourceIds.isEmpty()), it.sourceIds) }
}

@Composable
internal fun RememberSentWording(session: ReplyPredictionSession?, chat: Int, latest: Int?) {
    session ?: return
    val item by session.offer.collectAsStateWithLifecycle()
    val current = item?.takeIf { it.turn.chat == chat && it.reply == latest } ?: return
    val settings by session.store.settings.collectAsStateWithLifecycle()
    val allowed by session.store.available.collectAsStateWithLifecycle(false)
    if (!allowed || !settings.learning || !settings.enabled || settings.revision != current.revision) return
    if (current.grant != session.store.learningGrant()) return
    Row(Modifier.fillMaxWidth().testTag("next_reply_remember"), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { session.finish(current, false) }) { Text("Dismiss") }
        TextButton(onClick = { session.finish(current, true) }) { Text("Remember wording") }
    }
}
