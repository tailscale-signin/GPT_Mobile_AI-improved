package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebQueryRepeatAdmissionTest {
    private fun query(id: String, term: String, name: String = "web_search_connection_one") = ProviderEvent.ToolCall(
        id,
        name,
        buildJsonObject {
            put("query", term)
            put("maxResults", 5)
        }
    )

    @Test fun anExhaustedQueryDoesNotDisableAnotherQueryOrTheNativeSearchTool() {
        for (name in listOf("web_search", "web_search_connection_one")) {
            val previous = query("repeat", "first source question", name)
            val next = query("new", "independent source question", name)
            val plan = planToolBatch(listOf(previous, next), 4, setOf(name), mapOf(toolRepeatKey(previous) to 3), emptySet(), 3) { it.name }
            assertEquals(listOf(next), plan.executable)
            assertEquals(setOf(previous.callId), plan.perToolSuppressedIds)
            assertTrue(plan.disabledNames.isEmpty())
            assertEquals(1, plan.acceptedByName.values.sum())
        }
    }

    @Test fun reorderedArgumentsCannotEvadeTheSameQueryLimitOrExposeTheQueryInItsKey() {
        val first = query("one", "private query text")
        val reordered = first.copy(callId = "two", arguments = JsonObject(first.arguments.entries.reversed().associate { it.key to it.value }))
        assertEquals(toolRepeatKey(first), toolRepeatKey(reordered))
        assertFalse(toolRepeatKey(first).contains("private query text"))
        val plan = planToolBatch(listOf(reordered), 10, setOf(first.name), mapOf(toolRepeatKey(first) to 3), emptySet(), 20) { it.name }
        assertTrue(plan.executable.isEmpty())
        assertEquals(setOf(reordered.callId), plan.perToolSuppressedIds)
        assertEquals(ToolDependencyDiagnostics.RepeatScope.TOOL_NAME_AND_ARGUMENTS, plan.repeatLimitSnapshots.getValue(reordered.callId).snapshot.scope)
    }

    @Test fun distinctQueriesStillObeyTotalAllowanceAvailabilityAndConnectionScope() {
        val calls = (1..5).map { query("call-$it", "source question $it") }
        val plan = planToolBatch(calls, 2, setOf(calls.first().name), emptyMap(), emptySet(), 20) { it.name }
        assertEquals(calls.take(2), plan.executable)
        assertEquals(calls.drop(2), plan.deferred)
        assertEquals(2, plan.acceptedByName.values.sum())
        val unavailable = planToolBatch(calls, 10, emptySet(), emptyMap(), emptySet(), 20) { it.name }
        assertTrue(unavailable.executable.isEmpty())
        assertEquals(calls.mapTo(hashSetOf()) { it.callId }, unavailable.unavailableIds)
        val blocked = planToolBatch(calls, 10, setOf(calls.first().name), emptyMap(), setOf("connection"), 20) { "connection" }
        assertTrue(blocked.executable.isEmpty())
        assertEquals(calls.mapTo(hashSetOf()) { it.callId }, blocked.hostSuppressedIds)
        assertFalse(toolRepeatKey(calls.first()) == toolRepeatKey(calls.first().copy(name = "web_search_connection_two")))
    }

    @Test fun unknownOrMutationToolsKeepTheirExistingNameScopedLimits() {
        for (name in listOf("write_document", "mcp__unknown__search")) {
            val first = query("one", "first", name)
            val next = query("two", "second", name)
            assertEquals(name, toolRepeatKey(first))
            assertEquals(name, toolRepeatKey(next))
            val plan = planToolBatch(listOf(next), 10, setOf(name), mapOf(name to 3), emptySet(), 3) { it.name }
            assertTrue(plan.executable.isEmpty())
            assertEquals(setOf(name), plan.disabledNames)
        }
    }
}
