package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalResponseHighlights
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseDocument
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponsePage
import dev.chungjungsoo.gptmobile.presentation.ui.chat.chatAnswerFeedback
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGhostText
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGhostWriter
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberGitHubTextLayout
import dev.chungjungsoo.gptmobile.presentation.ui.chat.rememberPrivacyProtectedText
import dev.chungjungsoo.gptmobile.presentation.ui.chat.sharedHighlightPageKey

/** The visible voice answer uses the exact speech projection; richer content stays explicitly available. */
@Composable
internal fun VoiceAnswerPresentation(
    text: String,
    richText: String,
    identity: Any,
    isLoading: Boolean,
    privacyProtectedValues: List<String>,
    enabled: Boolean = true,
    hasAdditionalDetails: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onSurface,
    animateResponse: Boolean = true,
    details: @Composable () -> Unit
) {
    // Keep the same details slot when GitHub clears its delivery hold.
    // Remounting it would drop the last few fades and reparse the whole answer.
    if (LocalVoiceMessageControls.current == null) {
        SavedSpokenHighlights(if (enabled) text else "", identity, privacyProtectedValues, details)
        return
    }
    if (!enabled) {
        details()
        return
    }
    val speech = remember(text, isLoading) { VoiceSpeechText.project(text, final = !isLoading) }
    val marks = LocalResponseHighlights.current?.marks.orEmpty()
    val hasRichMarks = remember(marks, speech) {
        marks.isNotEmpty() && sharedHighlightPageKey(SPOKEN_PAGE, speech).let { key -> marks.any { it.page != key } }
    }
    val hasDetails = hasAdditionalDetails || hasRichMarks || richText.isNotBlank() && (richText != speech || VoiceSpeechText.hasDetails(text))
    var expanded by rememberSaveable(identity, hasRichMarks) { mutableStateOf(hasRichMarks) }
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (LocalSpokenMessage.current == null) {
            Text("Spoken answer", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (speech.isNotBlank()) {
            SpokenPassage(speech, text, identity, privacyProtectedValues, color, isLoading, animateResponse)
        } else if (!isLoading && hasDetails) {
            Text("This response contains visual details. Open them below.", style = MaterialTheme.typography.bodyMedium)
        } else if (!isLoading) {
            Text("No spoken answer is available for this response.", style = MaterialTheme.typography.bodyMedium)
        }
        if (isLoading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("voice_answer_generating"))
        if (hasDetails) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.testTag("voice_answer_details_toggle").semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            ) {
                Text(if (expanded) "Hide details" else "Show details")
            }
            if (expanded) details()
        }
    }
}

private const val SPOKEN_PAGE = "voice:spoken"

/** Spoken text can omit URLs and markup. Its character offsets never apply to raw Markdown. */
@Composable
private fun SpokenPassage(speech: String, text: String, identity: Any, privacyValues: List<String>, color: Color, streaming: Boolean = false, animate: Boolean = false) {
    val writer = rememberGhostWriter(identity, speech, streaming, animate && LocalReadingMotionEnabled.current && !LocalReadingComfort.current.reduceDecorativeEffects)
    val ghost = rememberGhostText(0, speech.length, writer)
    val lineLayout = rememberGitHubTextLayout(identity to SPOKEN_PAGE, firstAppearanceAddsLines = streaming)
    val annotated = rememberPrivacyProtectedText(AnnotatedString(speech), values = privacyValues, sourceText = text)
    val style = MaterialTheme.typography.bodyLarge.copy(color = color)
    val surface = Modifier.testTag("voice_spoken_answer").chatAnswerFeedback()
    val row = LocalSpokenMessage.current
    val reader = LocalVoiceTranscript.current?.takeIf { it.message == row }
    if (LocalResponseHighlights.current == null) {
        SelectionContainer {
            VoiceInlineText(annotated, surface.then(ghost.modifier), style, reader) {
                ghost.layout(it)
                lineLayout(it)
            }
        }
    } else {
        ResponseDocument(identity) {
            ResponsePage(SPOKEN_PAGE, annotated, style) { value, ink, layout ->
                VoiceInlineText(value, surface.then(ink).then(ghost.modifier), style, reader) {
                    ghost.layout(it)
                    lineLayout(it)
                    layout(it)
                }
            }
        }
    }
}

/** A voice mark must keep its original speech projection when a saved reply opens in a text reader. */
@Composable
internal fun SavedSpokenHighlights(
    text: String,
    identity: Any,
    privacyProtectedValues: List<String>,
    content: @Composable () -> Unit
) {
    val marks = LocalResponseHighlights.current?.marks.orEmpty()
    if (marks.isEmpty()) {
        content()
        return
    }
    val source = remember(text) { ConversationSubject.withoutMetadata(text) }
    val spoken = remember(source) { VoiceSpeechText.project(source) }
    val page = remember(spoken) { sharedHighlightPageKey(SPOKEN_PAGE, spoken) }
    if (marks.none { it.matches(page, spoken) }) {
        content()
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Spoken answer", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SpokenPassage(spoken, source, identity, privacyProtectedValues, MaterialTheme.colorScheme.onSurface)
        }
        if (spoken != source || marks.any { it.page != page }) content()
    }
}
