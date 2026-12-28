package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.voice.VoiceMessageIdentity
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSession
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TranslationLine(val answer: MessageV2, val original: String, val target: String, val text: String)

/** Only project persisted translation turns. Ordinary conversation must never appear in an export. */
internal fun translationHistory(roomId: Int, messages: ChatViewModel.GroupedMessages): List<TranslationLine> {
    val prompts = messages.userMessages.filter { it.chatId == roomId }.associateBy { it.id }
    return messages.assistantMessages.asSequence().flatten().mapNotNull { answer ->
        if (answer.chatId != roomId || answer.platformType == null) return@mapNotNull null
        val user = prompts[answer.linkedMessageId] ?: return@mapNotNull null
        val policy = user.timeline.lastOrNull { it.voiceResponsePolicy != null }?.voiceResponsePolicy ?: return@mapNotNull null
        if (!policy.translationOnly || answer.timeline.any { it.profileFailure != null }) return@mapNotNull null
        val tag = policy.targetLanguageTag ?: return@mapNotNull null
        val text = ConversationSubject.withoutMetadata(answer.content).trim()
        if (text.isEmpty()) return@mapNotNull null
        TranslationLine(answer, user.content, tag, text)
    }.toList()
}

internal fun bilingualExport(lines: List<TranslationLine>): String = lines.joinToString("\n\n") {
    "Original\n${it.original}\n${it.target}\n${it.text}"
}

@Composable
internal fun rememberTranslationExport(lines: List<TranslationLine>, allowed: Boolean): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<List<TranslationLine>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val snapshot = pending
        pending = null
        if (uri != null && allowed && snapshot != null) {
            scope.launch {
                val success = withContext(Dispatchers.IO) {
                    try {
                        val stream = context.contentResolver.openOutputStream(uri, "wt") ?: return@withContext false
                        stream.bufferedWriter().use { it.write(bilingualExport(snapshot)) }
                        true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                }
                Toast.makeText(context, if (success) "Translations saved" else "Could not save translations", Toast.LENGTH_SHORT).show()
            }
        }
    }
    return {
        if (allowed && lines.isNotEmpty()) {
            pending = lines
            try {
                launcher.launch("Nexus-translations.txt")
            } catch (_: ActivityNotFoundException) {
                pending = null
                Toast.makeText(context, "No document picker available", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
internal fun TranslationTimeline(
    lines: List<TranslationLine>,
    model: ChatViewModel,
    state: VoiceState,
    engine: VoiceSession,
    controls: VoiceMessageControls,
    showOriginal: Boolean,
    captionOwner: VoiceMessageIdentity?,
    stableRoom: Boolean,
    canEdit: Boolean,
    edit: (String) -> Unit,
    show: (TranslationLine) -> Unit,
    modifier: Modifier = Modifier
) {
    val scroll = rememberLazyListState()
    val older by model.olderHistoryAvailable.collectAsStateWithLifecycle()
    val newer by model.newerHistoryAvailable.collectAsStateWithLifecycle()
    val latest = lines.lastOrNull()?.answer?.id
    LaunchedEffect(latest) {
        if (latest != null && scroll.firstVisibleItemIndex <= 1) scroll.scrollToItem(0)
    }
    val active = controls.active
    LazyColumn(modifier, state = scroll, reverseLayout = true) {
        if (newer) item { TextButton(onClick = { model.returnToLatest() }) { Text("Latest translations") } }
        if (lines.isEmpty()) {
            item {
                Text("Speak or type in either language.", Modifier.fillMaxWidth().padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
        items(lines.asReversed(), key = { it.answer.id }) { line ->
            val live = line.answer.voiceIdentity() == active
            TranslationTurn(
                line,
                engine,
                state,
                live,
                showOriginal,
                line.answer.voiceIdentity() == captionOwner,
                stableRoom,
                canEdit,
                { edit(line.original) },
                { show(line) },
                { model.toggleMessageFavorite(line.answer.chatId, line.answer.id) },
                { if (live) controls.stop() else controls.read(line.answer, line.text) }
            )
        }
        if (older) item { TextButton(onClick = { model.loadOlderMessages() }) { Text("Load earlier translations") } }
    }
}

@Composable
private fun TranslationTurn(
    line: TranslationLine,
    engine: VoiceSession,
    state: VoiceState,
    live: Boolean,
    showOriginal: Boolean,
    captions: Boolean,
    stableRoom: Boolean,
    canEdit: Boolean,
    edit: () -> Unit,
    show: () -> Unit,
    favourite: () -> Unit,
    speak: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = edit, enabled = canEdit, modifier = Modifier.weight(1f)) {
                Text("→  " + languageName(line.target, line.target.startsWith("pt-")), Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge)
            }
            IconButton(onClick = speak) {
                if (live) Icon(Icons.Rounded.Stop, "Stop reading") else Icon(Icons.Rounded.VolumeUp, "Replay translation")
            }
            IconButton(onClick = show) { Icon(Icons.Rounded.Fullscreen, "Show translation") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Translation actions") }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Copy translation") },
                        onClick = {
                            menu = false
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Translation", line.text))
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Edit original or direction") },
                        enabled = canEdit,
                        onClick = {
                            menu = false
                            edit()
                        }
                    )
                    if (stableRoom) {
                        DropdownMenuItem(
                            text = { Text(if (line.answer.isFavorite) "Remove from favourites" else "Add to favourites") },
                            onClick = {
                                menu = false
                                favourite()
                            }
                        )
                    }
                }
            }
        }
        if (showOriginal) Text(line.original, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        val style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
        if (captions) {
            VoiceSpokenText(
                line.text,
                engine.captionCursors,
                Modifier.padding(vertical = 8.dp),
                style,
                state.captionPresentationId,
                speaking = state.phase == VoicePhase.SPEAKING
            )
        } else {
            Text(line.text, Modifier.padding(vertical = 8.dp), style = style)
        }
        HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.outlineVariant)
    }
}
