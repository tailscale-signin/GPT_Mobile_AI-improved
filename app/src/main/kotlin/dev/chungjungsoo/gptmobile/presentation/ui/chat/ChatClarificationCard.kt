package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

@Composable
internal fun ComposerPromptSurface(modifier: Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = modifier.fillMaxWidth(),
        content = content
    )
}

internal const val MAX_CLARIFICATION_DETAIL = 500

internal class ClarificationInput(selection: MutableIntState = mutableIntStateOf(0)) {
    var checked by selection
    var detail by mutableStateOf<String?>(null)
}

@Composable
internal fun rememberClarificationInput(owner: Any): ClarificationInput {
    // Keep selections while the same question is collapsed. Never serialize a typed reply.
    val selection = rememberSaveable(owner) { mutableIntStateOf(0) }
    return remember(owner) { ClarificationInput(selection) }
}

@Composable
private fun ClarificationField(input: ClarificationInput) {
    val focus = remember { FocusRequester() }
    val text = input.detail.orEmpty()
    OutlinedTextField(
        value = text,
        onValueChange = { input.detail = it },
        label = { Text(if (input.checked == 0) "Your answer" else "Additional details") },
        trailingIcon = {
            IconButton(onClick = { input.detail = null }, modifier = Modifier.testTag("clarification_remove_text")) {
                Icon(Icons.Rounded.Close, "Remove typed answer", Modifier.size(18.dp))
            }
        },
        isError = text.length > MAX_CLARIFICATION_DETAIL,
        maxLines = 2,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("clarification_text")
    )
    LaunchedEffect(focus) { focus.requestFocus() }
}

/** A recommendation is a hint, never a selection. Only the explicit send action can submit. */
@Composable
internal fun ChatClarificationCard(
    prompt: ChatClarification,
    maxHeight: Dp,
    onSend: (List<Int>, String) -> Unit,
    onDismiss: () -> Unit,
    onSendOriginal: (() -> Unit)? = null,
    input: ClarificationInput = rememberClarificationInput(prompt)
) {
    val checked = input.checked
    val detail = input.detail.orEmpty()
    val tooLong = detail.length > MAX_CLARIFICATION_DETAIL
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    ComposerPromptSurface(Modifier.testTag("clarification_card")) {
        Column(Modifier.heightIn(max = maxHeight).padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (prompt.multiple) "Select one or more" else "Choose one",
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                    style = type.labelLarge,
                    color = colors.primary
                )
                if (input.detail == null) {
                    TextButton(onClick = { input.detail = "" }, modifier = Modifier.testTag("clarification_write")) {
                        Text(if (checked == 0) "Type instead" else "Add details", style = type.labelLarge)
                    }
                } else if (checked != 0) {
                    TextButton(onClick = { input.checked = 0 }, modifier = Modifier.testTag("clarification_clear_choices")) {
                        Text("Clear choices", style = type.labelLarge)
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("clarification_close")) {
                    Icon(Icons.Rounded.Close, "Dismiss question", Modifier.size(18.dp))
                }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    prompt.question,
                    Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = type.titleMedium
                )
                Column(
                    if (prompt.multiple) Modifier else Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    prompt.options.forEachIndexed { index, option ->
                        val bit = 1 shl index
                        val selected = checked and bit != 0
                        val select = if (prompt.multiple) {
                            Modifier.toggleable(selected, role = Role.Checkbox) { input.checked = input.checked xor bit }
                        } else {
                            Modifier.selectable(selected, role = Role.RadioButton) { input.checked = bit }
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) colors.primaryContainer else colors.surface,
                            contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
                            border = if (selected) BorderStroke(1.dp, colors.primary) else null
                        ) {
                            Row(
                                Modifier.fillMaxWidth().testTag("clarification_option_$index").then(select)
                                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (prompt.multiple) Checkbox(selected, onCheckedChange = null) else RadioButton(selected, onClick = null)
                                Column(Modifier.weight(1f)) {
                                    Text(option.label, style = type.titleSmall)
                                    if (option.detail.isNotBlank()) {
                                        Text(option.detail, style = type.bodySmall, color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
                                    }
                                    if (option.recommended) {
                                        Text("Recommended", color = if (selected) colors.onPrimaryContainer else colors.primary, style = type.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
                if (prompt.note.isNotBlank()) {
                    Text(prompt.note, Modifier.padding(4.dp), style = type.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            if (input.detail != null) ClarificationField(input)
            if (tooLong) {
                Text("Use at most $MAX_CLARIFICATION_DETAIL characters", color = colors.error, style = type.labelMedium)
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onSendOriginal ?: onDismiss, modifier = Modifier.weight(1f).testTag("clarification_alternative")) {
                    Text(if (onSendOriginal != null) "Send as written" else "View as text")
                }
                Button(
                    enabled = !tooLong && (checked != 0 || detail.isNotBlank()),
                    onClick = { onSend(prompt.options.indices.filter { checked and (1 shl it) != 0 }, detail.trim()) },
                    modifier = Modifier.weight(1f).testTag("clarification_send")
                ) {
                    Text(if (prompt.multiple && checked != 0) "Send (${checked.countOneBits()})" else "Send")
                }
            }
        }
    }
}
