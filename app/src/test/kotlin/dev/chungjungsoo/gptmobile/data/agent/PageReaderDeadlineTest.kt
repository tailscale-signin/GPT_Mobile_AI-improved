package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlDeadline
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageReaderDeadlineTest {
    @Test fun nativeReaderReceivesDeadlineBeforeWatchdog() = runBlocking {
        var remaining = Long.MAX_VALUE
        val reader = object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read", buildJsonObject { put("type", "object") })
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                remaining = currentCoroutineContext()[ReadUrlDeadline]?.remainingMillis() ?: Long.MAX_VALUE
                return AgentToolResult(callId, ToolResultContent.Text("Read"), false)
            }
        }
        val bound = ToolExecutionBudget(AgentRunLimits(toolTimeoutMillis = 10_000)).bind(reader)
        assertFalse(bound.execute("read", buildJsonObject {}).isError)
        assertTrue(remaining in 1..9_750)
        withContext(ReadUrlDeadline(100)) {
            assertFalse(bound.execute("short-read", buildJsonObject {}).isError)
        }
        assertTrue(remaining in 0..100)
    }
}
