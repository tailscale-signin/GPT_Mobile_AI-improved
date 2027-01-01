package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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

internal class ClarificationInput(val selection: MutableIntState = mutableIntStateOf(0)) {
    var checked by selection
    var detail by mutableStateOf<String?>(null)

    fun toggle(bit: Int, limit: Int) {
        if (checked and bit != 0 || checked.countOneBits() < limit) checked = checked xor bit
    }
}

@Composable
internal fun rememberClarificationInput(owner: Any, previous: ClarificationInput? = null): ClarificationInput {
    // Keep selections while the same question is collapsed. Never serialize a typed reply.
    val selection = rememberSaveable(owner) { previous?.selection ?: mutableIntStateOf(0) }
    return remember(owner) { previous?.takeIf { it.selection === selection } ?: ClarificationInput(selection) }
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

@Composable
private fun ThemeSample(theme: String) {
    val host = MaterialTheme.colorScheme
    val scheme = remember(theme, host) { uiDemoColorScheme(theme, host) }
    val pill = RoundedCornerShape(4.dp)
    Surface(
        modifier = Modifier.size(58.dp, 42.dp).testTag("clarification_theme_$theme"),
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, host.outlineVariant),
        color = scheme.surface
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.size(28.dp, 4.dp).background(scheme.onSurface, pill))
            Box(Modifier.size(40.dp, 3.dp).background(scheme.onSurface.copy(alpha = 0.5f), pill))
            Box(Modifier.size(21.dp, 8.dp).background(scheme.primary, pill))
        }
    }
}

/** A recommendation is a hint, never a selection. Only the explicit send action can submit. */
@Composable
internal fun ChatClarificationCard(
    prompt: ChatClarification,
    maxHeight: Dp,
    onSend: (List<Int>, String) -> Unit,
    onDismiss: () -> Unit,
    onSendOriginal: (() -> Unit)? = null,
    input: ClarificationInput = rememberClarificationInput(prompt),
    reviewPlan: Boolean = false,
    tint: ReplyTint? = LocalReplyTint.current
) = QuestionTheme(tint) {
    if (!prompt.hasVisibleChoices() || maxHeight <= 0.dp) return@QuestionTheme
    val checked = input.checked
    val selectedCount = checked.countOneBits()
    val limit = prompt.allowedCounts.last
    val detail = input.detail.orEmpty()
    val tooLong = detail.length > MAX_CLARIFICATION_DETAIL
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val fontScale = LocalDensity.current.fontScale
    val compact = maxHeight.value < (if (input.detail == null) 180f else 260f) * fontScale
    // Move the header and editor into the scroll area before giving up the pinned actions.
    // A single scroll surface is only needed when the footer would crowd out the question.
    val scrollActions = maxHeight < 60.dp + 48.dp * fontScale
    val instruction = when {
        !prompt.multiple -> "Choose one"
        prompt.choiceCount == null -> "Select one or more"
        prompt.allowedCounts.first == limit -> "Choose exactly $limit"
        prompt.allowedCounts.first > 1 -> "Choose ${prompt.allowedCounts.first} to $limit"
        else -> "Choose up to $limit"
    }
    ComposerPromptSurface(Modifier.testTag("clarification_card").questionOutline(20.dp)) {
        val outerScroll = if (scrollActions) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.heightIn(max = maxHeight).then(outerScroll).padding(horizontal = 12.dp, vertical = 4.dp)) {
            val header: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        instruction,
                        modifier = Modifier.weight(1f).padding(start = 4.dp).semantics {
                            stateDescription = "$selectedCount selected"
                            liveRegion = LiveRegionMode.Polite
                        },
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
            }
            val editor: @Composable () -> Unit = {
                if (input.detail != null) ClarificationField(input)
                if (tooLong) {
                    Text("Use at most $MAX_CLARIFICATION_DETAIL characters", color = colors.error, style = type.labelMedium)
                }
            }
            // With a short viewport keep the actions reachable and scroll the editor with the choices.
            if (!compact) header()
            Column(
                if (scrollActions) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    prompt.question,
                    Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = type.titleMedium
                )
                if (compact) header()
                Column(
                    if (prompt.multiple) Modifier else Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    prompt.options.forEachIndexed { index, option ->
                        val bit = 1 shl index
                        val selected = checked and bit != 0
                        val available = !prompt.multiple || selected || selectedCount < limit
                        val select = if (prompt.multiple) {
                            Modifier.toggleable(selected, enabled = available, role = Role.Checkbox) { input.toggle(bit, limit) }
                        } else {
                            Modifier.selectable(selected, role = Role.RadioButton) { input.checked = bit }
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) colors.primaryContainer else colors.surface,
                            contentColor = when {
                                selected -> colors.onPrimaryContainer
                                available -> colors.onSurface
                                else -> colors.onSurface.copy(alpha = 0.38f)
                            },
                            border = if (selected) BorderStroke(1.dp, colors.primary) else null
                        ) {
                            Row(
                                Modifier.fillMaxWidth().testTag("clarification_option_$index").then(select)
                                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (prompt.multiple) Checkbox(selected, onCheckedChange = null, enabled = available) else RadioButton(selected, onClick = null)
                                Column(Modifier.weight(1f)) {
                                    Text(option.label, style = type.titleSmall)
                                    if (option.detail.isNotBlank()) {
                                        Text(option.detail, style = type.bodySmall, color = if (selected || !available) LocalContentColor.current else colors.onSurfaceVariant)
                                    }
                                    if (option.recommended) {
                                        Text("Recommended", color = if (selected || !available) LocalContentColor.current else colors.primary, style = type.labelMedium)
                                    }
                                }
                                option.previewTheme?.let { ThemeSample(it) }
                            }
                        }
                    }
                }
                if (prompt.multiple && prompt.options.size >= 3 && limit == prompt.options.size) {
                    val all = (1 shl prompt.options.size) - 1
                    TextButton(
                        onClick = { input.checked = if (input.checked == all) 0 else all },
                        modifier = Modifier.testTag("clarification_toggle_all")
                    ) {
                        Text(if (checked == all) "Clear all choices" else "Select all")
                    }
                }
                if (prompt.note.isNotBlank()) {
                    Text(prompt.note, Modifier.padding(4.dp), style = type.bodySmall, color = colors.onSurfaceVariant)
                }
                if (compact) editor()
            }
            if (!compact) editor()
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onSendOriginal ?: onDismiss, modifier = Modifier.weight(1f).testTag("clarification_alternative")) {
                    Text(
                        when {
                            onSendOriginal == null -> "View as text"
                            reviewPlan -> "Keep original"
                            else -> "Send as written"
                        }
                    )
                }
                Button(
                    enabled = !tooLong && (selectedCount in prompt.allowedCounts || selectedCount == 0 && detail.isNotBlank()),
                    onClick = {
                        val indices = prompt.options.indices.filter { input.checked and (1 shl it) != 0 }
                        val text = input.detail.orEmpty()
                        if (text.length <= MAX_CLARIFICATION_DETAIL && (indices.size in prompt.allowedCounts || indices.isEmpty() && text.isNotBlank())) {
                            onSend(indices, text.trim())
                        }
                    },
                    contentPadding = if (compact) androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp) else androidx.compose.material3.ButtonDefaults.ContentPadding,
                    colors = questionButtonColors(),
                    modifier = Modifier.weight(1f).testTag("clarification_send")
                ) {
                    val action = if (reviewPlan) "Review plan" else "Send"
                    Text(
                        when {
                            prompt.choiceCount != null && checked != 0 -> "$action ($selectedCount/$limit)"
                            prompt.multiple && checked != 0 -> "$action ($selectedCount)"
                            else -> action
                        }
                    )
                }
            }
        }
    }
}
