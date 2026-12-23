package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A CI diagnosis stopped with REPLAY_EVIDENCE_REQUIRED after 27 model calls because its log page could never be acknowledged. */
class WithheldSavedPageRunnerTest {
    private val route = "github_ci"
    private val compilerError = "2026-12-21T05:29:12.1000000Z e: Login.kt:12:3 unresolved reference: session"

    private data class Observed(val events: List<AgentRunEvent>, val rounds: Int, val exchanges: List<AgentToolExchange>)

    /** Issue, open and deliver one real saved page through the production view store and runner. */
    private fun run(log: String): Observed = runBlocking {
        val views = GitHubResultViews(pageBytes = 8192)
        val source = views.present("scope", route, route, AgentToolResult("source", ToolResultContent.Json(buildJsonObject { put("log", log) }), false), buildJsonObject { put("action", "logs") })
        val issued = (source.content as ToolResultContent.Json).value.jsonObject.getValue("recovery_call").jsonObject
        val pageCall = ProviderEvent.ToolCall("log-page", route, issued.getValue("arguments").jsonObject)
        val cursor = requireNotNull(GitHubSavedReadProgress.cursor(pageCall.arguments))
        val limits = AgentRunLimits(githubTask = true, maxRounds = 6, maxToolCalls = 4, maxReplayTokens = 8000, maxReplayResultTokens = 2048, maxToolOutputBytes = 32_768)
        val reader = object : AgentTool {
            override val definition = GitHubOperationTool.definition(route, route)
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject) = views.read("scope", route, route, cursor.value, callId)
        }
        var rounds = 0
        var delivered = emptyList<AgentToolExchange>()
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (++rounds == 1) {
                    emit(pageCall)
                } else {
                    delivered = exchanges
                    emit(ProviderEvent.TextDelta("The log identifies an unresolved reference."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(limits).run(provider, listOf(ToolExecutionBudget(limits).bind(reader))).toList()
        Observed(events, rounds, delivered)
    }

    private fun Observed.failures() = events.filterIsInstance<AgentRunEvent.Provider>().mapNotNull { it.event as? ProviderEvent.Failed }

    private fun Observed.text() = events.filterIsInstance<AgentRunEvent.Provider>().mapNotNull { (it.event as? ProviderEvent.TextDelta)?.text }.joinToString("")

    private fun Observed.modelBody() = exchanges.flatMap { it.results }.single { it.callId == "log-page" }.content.let {
        ModelCredentialProjection.project((it as ToolResultContent.Json).value).toString()
    }

    @Test
    fun aLogWhoseSecretsGitHubAlreadyMaskedReachesTheModelIntact() {
        val result = run(
            "2026-12-21T05:29:11.0000000Z   GITHUB_TOKEN: ***\n" +
                "2026-12-21T05:29:11.1000000Z [command]/usr/bin/git config --local http.https://github.com/.extraheader AUTHORIZATION: basic ***\n" +
                compilerError
        )
        assertEquals(emptyList<ProviderEvent.Failed>(), result.failures())
        assertEquals(2, result.rounds)
        assertTrue(result.modelBody().contains("unresolved reference: session"))
        assertFalse(result.events.any { it is AgentRunEvent.Notice && it.message.contains("withheld") })
    }

    @Test
    fun aPageWithARealCredentialIsWithheldWithoutEndingTheRun() {
        val result = run("2026-12-21T05:29:11.0000000Z deploy --password=hunter2hunter2\n$compilerError")
        assertEquals("Masking must not turn completed work into REPLAY_EVIDENCE_REQUIRED", emptyList<ProviderEvent.Failed>(), result.failures())
        assertEquals(2, result.rounds)
        assertEquals("The log identifies an unresolved reference.", result.text())
        assertFalse(result.modelBody().contains("hunter2"))
        assertEquals(1, result.events.count { it is AgentRunEvent.Notice && it.message.contains("withheld from the AI") })
        // Settling the obligation is not a delivery proof for the original page.
        assertTrue(ToolResultDeliveryProof.capture(result.exchanges.flatMap { it.results }).isEmpty())
    }
}
