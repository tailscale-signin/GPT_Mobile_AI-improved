package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerInvestigationCatalogTest {
    @Test fun stalledReadAdmitsAnAuthorizedDynamicActionOmittedFromTheInitialWindow() = runTest {
        val head = "a".repeat(40)
        var ciReads = 0
        val context = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_context")
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("owner", "owner")
                        put("repo", "repo")
                        put("branch", "main")
                        put("commit_sha", head)
                    }
                ),
                false
            )
        }
        val ci = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_ci")
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                assertEquals(JsonPrimitive("runs"), arguments["action"])
                ciReads++
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("workflow_runs", JsonArray(emptyList()))
                            put("total_count", 0)
                            put("has_more", false)
                        }
                    ),
                    false
                )
            }
        }
        val catalog = ProgressiveToolCatalog(listOf(context.definition, ci.definition), "Review repository", initialNames = setOf(context.definition.name), githubMode = true)
        assertFalse(catalog.selected(listOf(context.definition, ci.definition, catalog.definition)).any { it.name == ci.definition.name })
        var rounds = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                rounds++
                if (ciReads > 0 || rounds > 9) {
                    emit(ProviderEvent.TextDelta("The retained observations are available for review."))
                } else if (tools.any { it.name == ci.definition.name }) {
                    val selected = tools.single { it.name == ci.definition.name }
                    assertEquals(GitHubActionSchema.project(ci.definition, "runs"), selected)
                    emit(
                        ProviderEvent.ToolCall(
                            "ci-$rounds",
                            ci.definition.name,
                            buildJsonObject {
                                put("action", "runs")
                                put("owner", "owner")
                                put("repo", "repo")
                                put("commit_sha", head)
                            }
                        )
                    )
                } else {
                    emit(
                        ProviderEvent.ToolCall(
                            "status-$rounds",
                            context.definition.name,
                            buildJsonObject {
                                put("action", "status")
                                put("owner", "owner")
                                put("repo", "repo")
                            }
                        )
                    )
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(
            AgentRunLimits(maxRounds = 12, maxToolCalls = 16, githubTask = true, githubMode = true, githubTaskRequest = "Review repository"),
            healthCatalog = catalog
        ).run(provider, listOf(context, catalog), dynamicTools = { listOf(ci) }, selectDefinitions = catalog::selected).toList()
        assertEquals(1, ciReads)
        assertTrue(events.filterIsInstance<AgentRunEvent.ToolFinished>().any { it.call.name == ci.definition.name && it.result.dispatched })
        assertTrue(rounds < 10)
    }
}
