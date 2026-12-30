package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * The height that a turn needs to fill the screen. The list writes it just before it measures its rows, so both change
 * in the same layout pass. One pass later, a short reply would slip and return on every frame of the keyboard animation.
 */
internal class ScreenRoom {
    var height = 0
        private set
    val rows = LinkedHashSet<LayoutModifierNode>()

    fun change(height: Int) {
        if (this.height == height) return
        this.height = height
        rows.forEach { it.invalidateMeasurement() }
    }
}

internal data class ScreenRoomElement(val room: ScreenRoom, val padding: PaddingValues) : ModifierNodeElement<ScreenRoomNode>() {
    override fun create() = ScreenRoomNode(room, padding)

    override fun update(node: ScreenRoomNode) {
        node.room = room
        node.padding = padding
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "chatScreenRoom"
    }
}

internal class ScreenRoomNode(var room: ScreenRoom, var padding: PaddingValues) :
    Modifier.Node(),
    LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        if (constraints.hasBoundedHeight) {
            val insets = padding.calculateTopPadding().roundToPx() + padding.calculateBottomPadding().roundToPx()
            room.change((constraints.maxHeight - insets - 1.dp.roundToPx()).coerceAtLeast(0))
        }
        val list = measurable.measure(constraints)
        return layout(list.width, list.height) { list.place(0, 0) }
    }
}

internal data class SpareRoomElement(val room: ScreenRoom) : ModifierNodeElement<SpareRoomNode>() {
    override fun create() = SpareRoomNode(room)

    override fun update(node: SpareRoomNode) {
        node.room.rows -= node
        node.room = room
        room.rows += node
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "chatSpareRoom"
    }
}

internal class SpareRoomNode(var room: ScreenRoom) :
    Modifier.Node(),
    LayoutModifierNode {
    override fun onAttach() {
        room.rows += this
    }

    override fun onDetach() {
        room.rows -= this
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult = layout(0, room.height) { }
}
