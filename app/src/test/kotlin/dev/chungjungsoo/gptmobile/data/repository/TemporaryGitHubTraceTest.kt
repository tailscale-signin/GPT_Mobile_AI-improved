package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.TemporaryGitHubAccess
import dev.chungjungsoo.gptmobile.data.agent.tool.TemporaryGitHubTool
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.permissions.FreeToolDataPolicy
import io.mockk.coEvery
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporaryGitHubTraceTest {
    private val grant = "work:github_private_" + "a".repeat(64)
    private val reader = TemporaryGitHubTool("github_read", "selected", GitHubRepositoryContext("sample", "selected", "main")) { error("No live access") }
    private val native = ResolvedAgentTool(reader, "work", "Account", reader.operation, reader.definition.name, nativeGitHub = true)

    @Test fun matchingOperationDoesNotTransferAccessBetweenProfiles() {
        val temporary = native.copy(temporaryGitHub = TemporaryGitHubAccess(null))
        val privateTool = native.copy(temporaryGitHub = TemporaryGitHubAccess(grant))
        assertTrue(delegatedCapabilityIntersection(listOf(native), listOf(temporary)).isEmpty())
        assertTrue(delegatedCapabilityIntersection(listOf(privateTool), listOf(native)).isEmpty())
        assertTrue(delegatedCapabilityIntersection(listOf(privateTool), listOf(temporary)).isEmpty())
        assertEquals(listOf(native), delegatedCapabilityIntersection(listOf(native), listOf(native)))
    }

    @Test fun historyKeepsTheSourceWithoutRetainingPathsResponsesOrFailures() = runBlocking {
        for (id in listOf(grant, null)) {
            val recorder = mockk<ToolEventRecorder>()
            val resolved = native.copy(temporaryGitHub = TemporaryGitHubAccess(id))
            val call = ProviderEvent.ToolCall("sample", native.modelToolName, buildJsonObject { put("path", "private-path") })
            val trace = ToolTraceSession("run", listOf(resolved), recorder, AtomicInteger())
            val event = mockk<ToolEvent>()
            io.mockk.every { event.eventId } returns "1"
            io.mockk.every { event.sequence } returns 1
            coEvery { recorder.startTool(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                val uid = arg<String?>(6)
                val name = arg<String>(3)
                assertEquals(if (id == null) null else "work", uid)
                if (id != null) assertEquals(id, "$uid:$name") else assertFalse(FreeToolDataPolicy.requiresPersonalPermission(name))
                assertEquals(native.modelToolName, arg<String>(4))
                assertEquals(JsonObject(emptyMap()), arg<JsonObject>(5))
                event
            }
            coEvery { recorder.finishTool("1", any(), any(), any(), null) } answers {
                assertFalse("private" in secondArg<AgentToolResult>().toString())
                assertFalse("private" in arg<String?>(3).orEmpty())
                event
            }
            trace.start(call)
            val body = ToolResultContent.Text("private-source")
            val result = AgentToolResult(call.callId, body, isError = id == null, retainedContent = body, traceContent = body)
            checkNotNull(trace.finish(call, result))
        }
    }
}
