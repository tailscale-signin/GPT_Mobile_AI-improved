package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnsweredReadMemoryTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private val arguments = json("""{"action":"headers","pull_number":2651}""")
    private fun headers(id: String, tool: String = "github_pr") = ProviderEvent.ToolCall(id, tool, arguments)
    private fun answer(id: String, title: String = "Integrate Windows benchmarks", padding: Int = 0) = AgentToolResult(
        id,
        ToolResultContent.Json(json("""{"schema":"github.operation.v1","operation":"github_pr","data":{"number":2651,"title":"$title","draft":true},"padding":"${"x".repeat(padding)}"}""")),
        false,
        dispatched = true
    )
    private fun body(result: AgentToolResult?) = (requireNotNull(result).content as ToolResultContent.Json).value.jsonObject

    @Test fun anAnswerThatLeftTheContextIsReturnedInsteadOfARefusal() {
        val memory = AnsweredReadMemory()
        memory.observe(headers("first"), answer("first"))
        val restored = memory.restore(headers("fourth"), emptyList())
        assertFalse(requireNotNull(restored).isError)
        assertFalse(restored.dispatched)
        assertEquals("fourth", restored.callId)
        assertEquals(JsonPrimitive("Integrate Windows benchmarks"), body(restored).getValue("data").jsonObject["title"])
        assertEquals(JsonPrimitive("OBSERVATION_REUSED"), body(restored)["status"])
        // While the model still has the whole result, the existing reference to it is enough.
        val visible = listOf(AgentToolExchange(listOf(headers("first")), listOf(answer("first"))))
        val delivered = ToolResultDeliveryProof.capture(visible.single().results)
        assertNull(memory.restore(headers("fourth"), visible, delivered))
        // A result that was never sent, or only as a shortened copy, is not one that the model has.
        assertNotNull(memory.restore(headers("fourth"), visible))
        for (content in listOf(ToolResultContent.Json(json("""{"schema":"github.operation.v1","operation":"github_pr","replay_compacted":true}""")), ToolResultContent.Text("[Tool result omitted from primary replay to fit its budget.]"))) {
            val shortened = answer("first").copy(content = content)
            assertNotNull(memory.restore(headers("fourth"), listOf(AgentToolExchange(listOf(headers("first")), listOf(shortened))), ToolResultDeliveryProof.capture(listOf(shortened))))
        }
        // Another question, another connection and an unknown read stay unanswered.
        assertNull(memory.restore(headers("fourth", "github_pr__other"), emptyList()))
        assertNull(memory.restore(ProviderEvent.ToolCall("fourth", "github_pr", json("""{"action":"headers","pull_number":1}""")), emptyList()))
    }

    @Test fun onlySuccessfulRemoteReadsAreRememberedAndAWriteForgetsThem() {
        val memory = AnsweredReadMemory()
        memory.observe(headers("failed"), answer("failed").copy(isError = true, errorCode = "HTTP_500"))
        memory.observe(headers("shared"), answer("shared").copy(sharedResult = true))
        memory.observe(headers("other"), answer("different"))
        memory.observe(ProviderEvent.ToolCall("web", "web_search", arguments), answer("web"))
        assertNull(memory.restore(headers("again"), emptyList()))
        memory.observe(headers("first"), answer("first"))
        memory.observe(headers("second"), answer("second", "Renamed"))
        assertEquals(JsonPrimitive("Renamed"), body(memory.restore(headers("again"), emptyList())).getValue("data").jsonObject["title"])
        memory.observe(ProviderEvent.ToolCall("write", "github_pr", json("""{"action":"update_pull_request","pull_number":2651,"title":"New"}""")), answer("write"))
        assertNull(memory.restore(headers("again"), emptyList()))
    }

    @Test fun theMemoryIsBounded() {
        val memory = AnsweredReadMemory(4_000)
        fun page(id: Int) = ProviderEvent.ToolCall("$id", "github_pr", json("""{"action":"headers","pull_number":$id}"""))
        repeat(20) { memory.observe(page(it), answer("$it", padding = 600)) }
        assertNull(memory.restore(page(0), emptyList()))
        assertNotNull(memory.restore(page(19), emptyList()))
        memory.observe(page(50), answer("50", padding = 2_000))
        assertNull(memory.restore(page(50), emptyList()))
    }

    /** The recorded task: the same pull request was asked for again and again, and refused 15 times without its answer. */
    @Test fun theModelGetsTheAnswerWhenItAsksTooOften() = runTest {
        var reads = 0
        val large = "y".repeat(12_000)
        val tool = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_pr")
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                reads++
                return AgentToolResult(callId, ToolResultContent.Json(json("""{"schema":"github.operation.v1","operation":"github_pr","data":{"number":2651,"title":"Integrate Windows benchmarks"},"body":"$large"}""")), false)
            }
        }
        val answers = mutableListOf<AgentToolResult>()
        var round = 0
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                exchanges.lastOrNull()?.results?.lastOrNull()?.let { answers += it }
                if (round < 6) emit(ProviderEvent.ToolCall("read-${round++}", "github_pr", arguments)) else emit(ProviderEvent.TextDelta("Done."))
                emit(ProviderEvent.Completed)
            }
        }
        AgentRunner(AgentRunLimits(githubTask = true, maxRetainedEvidenceTokens = 1_024, maxReplayTokens = 4_000)).run(session, listOf(tool)).toList()
        assertEquals("The limit of repeated reads stays", 3, reads)
        val repeats = answers.filter { it.callId in setOf("read-3", "read-4", "read-5") }.distinctBy { it.callId }
        assertEquals(3, repeats.size)
        assertTrue(repeats.all { !it.isError && !it.dispatched })
        assertTrue(repeats.joinToString("\n") { it.content.toString().take(700) }, repeats.all { "Integrate Windows benchmarks" in it.content.toString() })
    }
}
