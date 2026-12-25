package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolWireOrderTest {
    private fun tool(name: String, version: Int = 1) = AgentToolDefinition(
        name,
        "Tool $name",
        buildJsonObject {
            put("type", "object")
            put("title", "$name-$version")
        }
    )
    private fun names(tools: List<AgentToolDefinition>) = tools.map { it.name }

    @Test
    fun aNewlyPinnedSchemaIsAppendedAfterThePrefixTheProviderAlreadyCached() {
        val first = listOf(tool("read"), tool("search"), tool("discover"))
        val pinned = listOf(tool("ci"), tool("read"), tool("search"), tool("discover"))
        val second = ToolWireOrder.stabilize(first, pinned)
        assertEquals(listOf("read", "search", "discover", "ci"), names(second))
        assertEquals("An unchanged selection is byte-stable", second, ToolWireOrder.stabilize(second, listOf(tool("discover"), tool("ci"), tool("search"), tool("read"))))
    }

    @Test
    fun selectionIsNeverChangedAndAChangedContractIsNotTreatedAsCached() {
        val previous = listOf(tool("read"), tool("search"), tool("ci"))
        val current = listOf(tool("release"), tool("search"), tool("read", version = 2))
        val ordered = ToolWireOrder.stabilize(previous, current)
        assertEquals(listOf("search", "release", "read"), names(ordered))
        assertEquals(current.toSet(), ordered.toSet())
        assertEquals(current, ToolWireOrder.stabilize(emptyList(), current))
        assertEquals(emptyList<AgentToolDefinition>(), ToolWireOrder.stabilize(previous, emptyList()))
    }
}
