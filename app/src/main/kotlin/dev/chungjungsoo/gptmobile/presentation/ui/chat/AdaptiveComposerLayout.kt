package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp

/** The same editor and action nodes move continuously; neither is re-created by focus changes. */
@Composable
internal fun AdaptiveComposerLayout(
    progress: Float,
    text: String,
    textStyle: TextStyle,
    maxHeight: Dp,
    attachmentsEnabled: Boolean,
    extraTrailingWidth: Int = 0,
    webSearchEnabled: Boolean = false,
    editor: @Composable () -> Unit,
    actions: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fullTextWidth = with(density) { (maxWidth - 32.dp).roundToPx().coerceAtLeast(1) }
        val lineHeight = measurer.measure("M", textStyle, maxLines = 1).size.height.coerceAtLeast(1)
        val naturalHeight = measurer.measure(
            text.ifEmpty { " " },
            textStyle,
            constraints = Constraints(maxWidth = fullTextWidth),
            maxLines = 20
        ).size.height
        val targetTextHeight = with(density) {
            naturalHeight.coerceIn(lineHeight, (maxHeight - 76.dp).roundToPx().coerceAtLeast(lineHeight)).toDp()
        }
        val textHeight by animateDpAsState(targetTextHeight, tween(180), label = "composerTextHeight")
        // The effort selector uses the same horizontal space as the inline editor.
        // A settled focus animation alone does not mean the second row fits.
        val editing = LocalComposerEditing.current
        val separateRow = with(density) {
            constraints.maxHeight >= lineHeight + 12.dp.roundToPx() + 8.dp.roundToPx() +
                48.dp.roundToPx() + 2 * 4.dp.roundToPx()
        }
        Layout(
            content = {
                Box(Modifier.clipToBounds()) { editor() }
                Box {
                    CompositionLocalProvider(
                        LocalComposerEditing provides editing.copy(controlsSettled = editing.controlsSettled && separateRow),
                        content = actions
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().clipToBounds()
        ) { nodes, constraints ->
            val controls = nodes[1].measure(Constraints.fixedWidth(constraints.maxWidth))
            val textTop = 12.dp.roundToPx()
            val textGap = 8.dp.roundToPx()
            // A header, voice controls and the IME can leave less space than the window
            // estimate. Keep actions beside the editor when a second row cannot fit.
            val expandedEditorBudget = constraints.maxHeight - controls.height - textTop - textGap
            val canExpand = expandedEditorBudget >= lineHeight
            val compactTextTop = ((constraints.maxHeight - lineHeight) / 2).coerceIn(0, textTop)
            val geometry = composerGeometry(
                width = constraints.maxWidth,
                progress = if (canExpand) progress else 0f,
                lineHeight = lineHeight,
                expandedTextHeight = textHeight.roundToPx().coerceIn(lineHeight, expandedEditorBudget.coerceAtLeast(lineHeight)),
                controlsHeight = controls.height,
                inset = 16.dp.roundToPx(),
                compactLeading = (if (attachmentsEnabled) 64.dp else 16.dp).roundToPx() + if (webSearchEnabled) 48.dp.roundToPx() else 0,
                compactTrailing = 64.dp.roundToPx() + extraTrailingWidth,
                textTop = if (canExpand) textTop else compactTextTop,
                textGap = textGap
            )
            val field = nodes[0].measure(Constraints.fixed(geometry.editorWidth, geometry.editorHeight))
            layout(constraints.maxWidth, constraints.constrainHeight(geometry.height)) {
                field.placeRelative(geometry.editorLeft, geometry.editorTop)
                controls.placeRelative(0, geometry.controlsTop)
            }
        }
    }
}
