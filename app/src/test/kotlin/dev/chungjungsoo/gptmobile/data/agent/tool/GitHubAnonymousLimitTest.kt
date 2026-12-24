package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubSignInNeed
import dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubSignInReason
import dev.chungjungsoo.gptmobile.presentation.ui.chat.gitHubSignInNeed
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real plugin operations against a GitHub that has no requests left. */
class GitHubAnonymousLimitTest {
    private suspend fun branches(token: String): AgentToolResult {
        val http = HttpClient(
            MockEngine {
                respond(
                    """{"message":"API rate limit exceeded"}""",
                    HttpStatusCode.Forbidden,
                    headersOf(
                        "X-RateLimit-Resource" to listOf("core"),
                        "X-RateLimit-Remaining" to listOf("0"),
                        "X-RateLimit-Reset" to listOf((System.currentTimeMillis() / 1000 + 600).toString())
                    )
                )
            }
        )
        return http.use {
            GitHubTool(apiToken = token, httpClient = it, persistentState = false).operations().single { tool -> tool.definition.name == "github_context" }
                .execute("call", Json.parseToJsonElement("""{"action":"branches","owner":"owner","repo":"repo"}""").jsonObject)
        }
    }

    private fun recorded(result: AgentToolResult, connection: String?) = ToolEvent(
        eventId = "event", runId = "run", sequence = 1, callId = "call", connectionUidSnapshot = connection, connectionNameSnapshot = null,
        toolName = "github_context", modelToolName = "github_context", arguments = "{}", result = result.content.toString(), resultType = null,
        status = ToolEventStatus.FAILED, isError = result.isError, startedAt = System.currentTimeMillis(), completedAt = System.currentTimeMillis()
    )

    @Test fun aReadWithoutAnAccountNamesTheSignInAndTheChatOffersIt() = runTest {
        val result = branches("")
        assertTrue(result.content.toString(), result.isError && "chat offers a GitHub sign-in" in result.content.toString())
        assertEquals(GitHubSignInNeed("run", GitHubSignInReason.LIMIT), gitHubSignInNeed(listOf(recorded(result, null)), System.currentTimeMillis()))
    }

    @Test fun aConnectedAccountOnlyWaits() = runTest {
        val result = branches("fixture-token")
        assertTrue(result.isError)
        assertFalse(result.content.toString(), "sign-in" in result.content.toString())
    }
}
