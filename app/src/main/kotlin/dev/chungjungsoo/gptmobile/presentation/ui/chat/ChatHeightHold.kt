package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Written text keeps its height while it is still being formatted. A half-received table, list or code block can be
 * laid out shorter for a moment and then grow again, which would shake everything above it. Growth is immediate.
 * A lower height counts only when it lasts, and then the space closes gradually.
 */
internal fun Modifier.holdHeight(writing: Boolean): Modifier = this then HoldHeightElement(writing)

private data class HoldHeightElement(val writing: Boolean) : ModifierNodeElement<HoldHeightNode>() {
    override fun create() = HoldHeightNode(writing)

    override fun update(node: HoldHeightNode) = node.update(writing)

    override fun InspectorInfo.inspectableProperties() {
        name = "holdHeight"
        properties["writing"] = writing
    }
}

private class HoldHeightNode(writing: Boolean) :
    Modifier.Node(),
    LayoutModifierNode {
    private var holding = writing
    private var width = -1
    private var natural = 0
    private var held = 0
    private var closing: Job? = null
    private var ending: Job? = null

    fun update(writing: Boolean) {
        ending?.cancel()
        ending = null
        if (writing) {
            closing?.cancel()
            closing = null
            holding = true
        } else if (holding) {
            // The final formatting replaces the live text shortly after the last word.
            ending = coroutineScope.launch {
                delay(FINAL_FORMATTING_MILLIS)
                holding = false
                invalidateMeasurement()
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        natural = placeable.height
        if (placeable.width != width || natural >= held || !holding && closing == null) {
            closing?.cancel()
            closing = null
            held = natural
            width = placeable.width
        } else if (closing == null) {
            closing = coroutineScope.launch {
                delay(HOLD_MILLIS)
                val duration = (held - natural).toDp().value.roundToInt().coerceIn(MIN_CLOSE_MILLIS, MAX_CLOSE_MILLIS)
                animate(held.toFloat(), natural.toFloat(), animationSpec = tween(duration, easing = FastOutSlowInEasing)) { value, _ ->
                    held = value.roundToInt()
                    invalidateMeasurement()
                }
                closing = null
                invalidateMeasurement()
            }
        }
        return layout(placeable.width, maxOf(held, natural)) { placeable.place(0, 0) }
    }

    override fun onDetach() {
        // A lazy list can reuse this node for another reply.
        closing?.cancel()
        ending?.cancel()
        closing = null
        ending = null
        held = 0
        width = -1
    }

    private companion object {
        const val HOLD_MILLIS = 400L
        const val MIN_CLOSE_MILLIS = 340
        const val MAX_CLOSE_MILLIS = 700
        const val FINAL_FORMATTING_MILLIS = 1_500L
    }
}
