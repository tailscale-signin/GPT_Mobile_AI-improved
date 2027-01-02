package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.os.Build
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** A turn-scoped suggestion. Its text is never part of the saved editor state until accepted. */
data class ComposerPrediction(val id: String, val text: String, val explanation: String, val starter: Boolean = false) {
    override fun toString() = "ComposerPrediction()"
}

@Composable
internal fun rememberComposerPrediction(
    input: TextFieldState,
    prediction: ComposerPrediction?,
    focused: () -> Boolean,
    onAccepted: (ComposerPrediction) -> Unit,
    onDismissed: (ComposerPrediction) -> Unit
): PredictionEditor {
    val latest by rememberUpdatedState(prediction)
    val hasFocus by rememberUpdatedState(focused)
    val accept by rememberUpdatedState(onAccepted)
    val dismiss by rememberUpdatedState(onDismissed)
    val editor = remember(input) { PredictionEditor(input, { latest }, { hasFocus() }, { accept(it) }, { dismiss(it) }) }
    // Includes paste, accessibility edits, dictation and drafts restored by the app.
    val occupied = input.text.isNotEmpty() || input.composition != null
    SideEffect { editor.observeDraft(prediction?.id, occupied) }
    return editor
}

internal class PredictionEditor(
    private val input: TextFieldState,
    private val current: () -> ComposerPrediction?,
    private val focused: () -> Boolean,
    private val accepted: (ComposerPrediction) -> Unit,
    private val dismissed: (ComposerPrediction) -> Unit
) {
    private var hiddenId by mutableStateOf<String?>(null)
    private var explainingId by mutableStateOf<String?>(null)
    private var handledKey: Key? = null
    private var lastShownId: String? = null
    var inserted by mutableStateOf(false)
        private set
    val visible: ComposerPrediction?
        get() = current()?.takeIf {
            it.id != hiddenId &&
                it.text.any { character -> !character.isWhitespace() && !character.isISOControl() && character.category != CharCategory.FORMAT } &&
                input.text.isEmpty() &&
                input.selection == TextRange.Zero &&
                input.composition == null
        }

    fun observeDraft(id: String?, occupied: Boolean) {
        // The owner withdraws the prediction when a draft appears. Remember just its turn ID
        // so clearing a paste or deleting an accepted draft cannot immediately resurrect it.
        if (occupied) {
            hide()
        } else {
            lastShownId = id
            inserted = false
            if (id != explainingId) explainingId = null
        }
    }

    fun hide() {
        hiddenId = current()?.id ?: lastShownId ?: hiddenId
        explainingId = null
    }

    fun explain(item: ComposerPrediction?) {
        explainingId = item?.id
    }

    fun explaining(item: ComposerPrediction): Boolean = item.id == explainingId

    fun dismiss(item: ComposerPrediction): Boolean {
        if (item != visible) return false
        hide()
        dismissed(item)
        return true
    }

    fun accept(item: ComposerPrediction): Boolean {
        if (item != visible || explaining(item) || !focused()) return false
        input.edit {
            append(item.text)
            selection = TextRange(length)
        }
        hide()
        inserted = true
        accepted(item)
        return true
    }

    fun onKey(event: KeyEvent): Boolean {
        if (event.type == KeyEventType.KeyUp) {
            if (event.key != handledKey) return false
            handledKey = null
            return true
        }
        if (event.type != KeyEventType.KeyDown) return false
        if (event.nativeKeyEvent.repeatCount > 0) return event.key == handledKey
        handledKey = null
        if (event.isAltPressed || event.isCtrlPressed || event.isShiftPressed || event.isMetaPressed) return false
        val item = visible ?: return false
        if (explaining(item) || !focused()) return false
        val handled = when (event.key) {
            Key.Spacebar -> accept(item)
            Key.Backspace, Key.Escape -> dismiss(item)
            else -> false
        }
        if (handled) handledKey = event.key
        return handled
    }

    fun imeCommit(text: CharSequence?, cursor: Int, commit: (CharSequence?) -> Boolean): Boolean {
        val item = visible
        if (item == null || !focused() || explaining(item)) return commit(text)
        if (text?.length == 1 && text[0] == ' ' && cursor == 1) {
            // Commit through the real connection so the IME owns the edit and its batch.
            if (!commit(item.text)) return false
            hide()
            inserted = true
            accepted(item)
            return true
        }
        if (!text.isNullOrEmpty()) hide()
        return commit(text)
    }

    fun imeBackspace(before: Int, after: Int): Boolean {
        val item = visible ?: return false
        return before == 1 && after == 0 && focused() && !explaining(item) && dismiss(item)
    }
}

/**
 * Keep one interceptor for the editor's lifetime. A suggestion arriving or disappearing
 * must not restart the keyboard. Observing a draft that happens to equal " " would
 * also convert pasting, restoring, or composing a literal space into an acceptance.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PredictionInput(editor: PredictionEditor, content: @Composable () -> Unit) {
    key(editor) {
        val interceptor = remember(editor) {
            PlatformTextInputInterceptor { request, next ->
                val session = currentCoroutineContext()
                // Android can restart the keyboard without ending this Compose input session.
                val owner = AtomicReference<PredictionConnection>()
                next.startInputMethod { info ->
                    PredictionConnection(request.createInputConnection(info), editor, owner) { session.isActive }.also(owner::set)
                }
            }
        }
        InterceptPlatformTextInput(interceptor, content)
    }
}

private class PredictionConnection(
    connection: InputConnection,
    private val editor: PredictionEditor,
    private val owner: AtomicReference<PredictionConnection>,
    private val sessionActive: () -> Boolean
) : InputConnectionWrapper(connection, false) {
    private fun active() = owner.get() === this && sessionActive()

    override fun closeConnection() {
        // Closing a retired connection must not invalidate its successor.
        owner.compareAndSet(this, null)
        super.closeConnection()
    }

    // Don't forward stale edits as literal input either. Both connections can point at the same draft.
    override fun sendKeyEvent(event: android.view.KeyEvent): Boolean = active() && super.sendKeyEvent(event)

    override fun performEditorAction(actionCode: Int): Boolean = active() && super.performEditorAction(actionCode)

    override fun setSelection(start: Int, end: Int): Boolean = active() && super.setSelection(start, end)

    override fun performContextMenuAction(id: Int): Boolean = active() && super.performContextMenuAction(id)

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        if (!active()) return false
        if (text.isNotEmpty()) editor.hide()
        return super.replaceText(start, end, text, newCursorPosition, textAttribute)
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
        active() && editor.imeCommit(text, newCursorPosition) { super.commitText(it, newCursorPosition) }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean =
        active() && editor.imeCommit(text, newCursorPosition) { super.commitText(it ?: text, newCursorPosition, textAttribute) }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active()) return false
        if (!text.isNullOrEmpty()) editor.hide()
        return super.setComposingText(text, newCursorPosition)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        if (!active()) return false
        if (text.isNotEmpty()) editor.hide()
        return super.setComposingText(text, newCursorPosition, textAttribute)
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        active() && (editor.imeBackspace(beforeLength, afterLength) || super.deleteSurroundingText(beforeLength, afterLength))

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        active() && (editor.imeBackspace(beforeLength, afterLength) || super.deleteSurroundingTextInCodePoints(beforeLength, afterLength))
}

internal fun Modifier.predictionDescription(item: ComposerPrediction?): Modifier = if (item == null) {
    this
} else {
    semantics { stateDescription = "Suggested reply. ${item.text}. Press Space to insert it or type your own message." }
}

@Composable
internal fun PredictionGhost(item: ComposerPrediction, style: TextStyle) {
    Text(
        item.text,
        modifier = Modifier.fillMaxWidth().testTag("prediction_ghost").clearAndSetSemantics { },
        style = style,
        color = style.color.copy(alpha = 0.4f),
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun PredictionGuide(item: ComposerPrediction?, editor: PredictionEditor, settings: (() -> Unit)?, requestFocus: () -> Unit) {
    if (item == null && !editor.inserted) return
    val colors = rememberComposerColors()
    val label = MaterialTheme.typography.labelMedium
    if (item == null) {
        Text(
            "Editable draft",
            Modifier.padding(horizontal = 6.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.accent,
            style = label
        )
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).testTag("prediction_why")
                .clickable(role = Role.Button) { editor.explain(item) }.padding(start = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp), tint = colors.accent)
            Text(if (item.starter) "Starter suggestion" else "Why this reply?", style = label, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).testTag("prediction_accept")
                .semantics { contentDescription = "Insert suggested reply as an editable draft" }
                .clickable(role = Role.Button) {
                    requestFocus()
                    editor.accept(item)
                },
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(shape = RoundedCornerShape(6.dp), color = colors.accent.copy(alpha = 0.10f), border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.26f))) {
                Text("Space", Modifier.padding(horizontal = 5.dp, vertical = 2.dp), style = label, color = colors.accent)
            }
            Text("to accept", style = label, color = colors.accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { editor.dismiss(item) }, modifier = Modifier.testTag("prediction_dismiss")) {
            Icon(Icons.Rounded.Close, "Dismiss suggested reply", Modifier.size(18.dp), tint = colors.text)
        }
    }
    if (editor.explaining(item)) {
        AlertDialog(
            onDismissRequest = { editor.explain(null) },
            title = { Text("Why this reply?") },
            text = { Text("“${item.text}”\n\n${item.explanation}", Modifier.verticalScroll(rememberScrollState())) },
            dismissButton = {
                TextButton(onClick = { editor.dismiss(item) }) { Text("Dismiss suggestion") }
                if (settings != null) {
                    TextButton(onClick = {
                        editor.explain(null)
                        settings()
                    }) { Text("Personalization") }
                }
            },
            confirmButton = { TextButton(onClick = { editor.explain(null) }) { Text("Close") } }
        )
    }
}
