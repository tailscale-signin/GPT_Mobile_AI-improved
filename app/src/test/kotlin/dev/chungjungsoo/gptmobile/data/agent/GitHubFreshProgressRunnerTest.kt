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

class GitHubFreshProgressRunnerTest {
    @Test fun nativeChecklistRetainsFreshIndependentReadAfterThreeFailures() = runTest {
        independentAfterFailures(projectContext = false)
    }

    @Test fun nativeChecklistRefitsTheExactReadAfterItsActionSchemaWasDisplaced() = runTest {
        independentAfterFailures(projectContext = true)
    }

    private suspend fun independentAfterFailures(projectContext: Boolean) {
        val ci = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_ci")
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Text("GitHub read failed"), true, errorCode = "GITHUB_TRANSIENT_NETWORK", dispatched = true)
        }
        var healthyReads = 0
        val context = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_context")
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                healthyReads++
                return AgentToolResult(callId, ToolResultContent.Text("Repository observed"), false, dispatched = true)
            }
        }
        val fresh = ProviderEvent.ToolCall("healthy", context.definition.name, buildJsonObject { put("action", "repository") })
        var round = 0
        val session = object : AgentProviderSession {
            override val handlesToolResultRecovery = true
            override suspend fun independentRecoveryAction(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): ProviderEvent.ToolCall? =
                fresh.takeIf { tools.any { it.name == fresh.name } }
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                check(++round <= 6)
                when {
                    tools.isEmpty() || round >= 5 -> emit(ProviderEvent.TextDelta("Retained observations and outstanding failed reads."))
                    round == 4 -> {
                        val offered = tools.single { it.name == fresh.name }
                        assertTrue(ToolArgumentValidator.errors(fresh.arguments, offered.inputSchema).isEmpty())
                        emit(fresh)
                    }
                    else -> emit(
                        ProviderEvent.ToolCall(
                            "failure-$round",
                            ci.definition.name,
                            buildJsonObject {
                                put("action", "runs")
                                put("page", round)
                                put("per_page", 10)
                            }
                        )
                    )
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(githubTask = true, githubTaskRequest = "Test all GitHub tools", maxToolCalls = 12))
            .run(session, listOf(ci, context)) { definitions ->
                definitions.map { tool ->
                    if (projectContext && tool.name == context.definition.name) {
                        requireNotNull(GitHubActionSchema.project(tool, "status"))
                    } else {
                        tool
                    }
                }
            }.toList()
        assertEquals(1, healthyReads)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("An authorized GitHub read remains") })
    }

    @Test fun freshRetainedRunPagesReachTheGuardBeforeDisplayProjectionDropsTheirRows() = runTest {
        val (calls, events) = runPages(repeatRows = false)
        assertEquals(6, calls)
        assertFalse(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Four rounds added no new") })
        assertEquals(6, events.filterIsInstance<AgentRunEvent.ToolStarted>().size)
    }

    @Test fun changingPageArgumentsCannotHideRepeatedRunIdentities() = runTest {
        val (calls, events) = runPages(repeatRows = true)
        assertEquals(5, calls)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Four rounds added no new") })
    }

    @Test fun continuingRetainsTheRestoredNoProgressAllowance() = runTest {
        val (calls, events) = runPages(repeatRows = true, restoredPages = 4)
        assertEquals(1, calls)
        assertEquals(1, events.filterIsInstance<AgentRunEvent.ToolStarted>().size)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Four rounds added no new") })
    }

    @Test fun stalledSuiteRetainsWhichRecoveryRoutesWereActuallyChecked() = runTest {
        val (count, events) = runPages(repeatRows = true, task = "Test all GitHub tools")
        assertEquals(5, count)
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().mapNotNull { it.event as? ProviderEvent.Failed }.single()
        val checks = requireNotNull(failure.failureDetails?.get("stall_recovery") as? JsonObject)
        assertEquals(JsonPrimitive(true), checks["independent_read_checked"])
        assertEquals(JsonPrimitive(false), checks["expired_cursor_checked"])
        assertEquals(JsonPrimitive(false), checks["investigation_replan_checked"])
        assertEquals(JsonPrimitive(true), checks["transport_deferral_checked"])
        assertEquals(JsonPrimitive(false), checks["reconciliation_pending"])
        assertEquals(checks, dev.chungjungsoo.gptmobile.data.github.GitHubTaskLifecycle.failureMetadata(failure)["stall_recovery"])
    }

    private suspend fun runPages(repeatRows: Boolean, restoredPages: Int = 0, task: String = "Inspect workflow run history"): Pair<Int, List<AgentRunEvent>> {
        var dispatched = 0
        var rounds = 0
        val head = "a".repeat(40)
        val ci = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_ci", "github_ci__github_api")
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val page = ++dispatched
                val payload = buildJsonObject {
                    put("page", page)
                    put("per_page", 30)
                    put("returned", 30)
                    put("total_count", 224)
                    put("has_more", true)
                    put(
                        "workflow_runs",
                        JsonArray(
                            (1..30).map { offset ->
                                buildJsonObject {
                                    put("id", if (repeatRows) offset else page * 100 + offset)
                                    put("head_sha", head)
                                    put("run_attempt", 1)
                                    put("status", "completed")
                                    put("conclusion", "skipped")
                                }
                            }
                        )
                    )
                }
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "github.saved-observation.v1")
                            put("note", "Full workflow page retained")
                        }
                    ),
                    false,
                    retainedContent = ToolResultContent.Json(payload),
                    executionReceipt = buildJsonObject {
                        put("retained_original_complete", true)
                        put(
                            "resource_context",
                            buildJsonObject {
                                put("owner", "owner")
                                put("repo", "repo")
                                put("commit_sha", head)
                            }
                        )
                    }
                )
            }
        }
        fun pageCall(page: Int, callId: String = "page-$page") = ProviderEvent.ToolCall(
            callId,
            ci.definition.name,
            buildJsonObject {
                put("action", "runs")
                put("owner", "owner")
                put("repo", "repo")
                put("commit_sha", head)
                put("page", page)
                put("per_page", 30)
            }
        )
        val recovered = (1..restoredPages).map { page ->
            val call = pageCall(page, "restored-$page")
            AgentToolExchange(listOf(call), listOf(ci.execute(call.callId, call.arguments)))
        }
        // Historical fixture observations precede this runner's new dispatches.
        dispatched = 0
        val session = object : AgentProviderSession {
            override val handlesToolResultRecovery = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                check(++rounds <= 8)
                if (tools.isEmpty() || dispatched == 6) {
                    emit(ProviderEvent.TextDelta("Retained workflow observations are partial; skipped runs do not establish passed checks."))
                } else {
                    emit(pageCall(dispatched + 1))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(
            AgentRunLimits(githubTask = true, githubTaskRequest = task, maxToolCalls = 32, maxReplayResultTokens = 64, maxRetainedEvidenceTokens = 1024),
            recoveredInvestigationExchanges = recovered
        ).run(session, listOf(ci)).toList()
        return dispatched to events
    }
}
