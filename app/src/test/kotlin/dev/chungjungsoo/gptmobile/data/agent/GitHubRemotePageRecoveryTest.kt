package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRemotePageRecoveryTest {
    private fun gap(page: Int, missing: Int, unique: Int): AgentToolExchange {
        val call = ProviderEvent.ToolCall(
            "page-$page",
            "github_pr__selected",
            buildJsonObject {
                put("action", "list")
                put("owner", "owner")
                put("repo", "repo")
                put("state", "all")
                put("per_page", 100)
                put("page", page)
            }
        )
        val body = buildJsonObject {
            put(
                "pagination_progress",
                buildJsonObject {
                    put("schema", "github.pagination-progress.v1")
                    put("first_unobserved_page", missing)
                    put("unique_records_observed", unique)
                    put("complete", false)
                    put("upstream_changed_during_traversal", false)
                }
            )
            put(
                "correction_call",
                buildJsonObject {
                    put("tool", call.name)
                    put("arguments", JsonObject(call.arguments + ("page" to JsonPrimitive(missing))))
                }
            )
        }
        return AgentToolExchange(
            listOf(call),
            listOf(
                AgentToolResult(
                    call.callId,
                    ToolResultContent.Json(body),
                    true,
                    errorCode = "GITHUB_PAGINATION_INCOMPLETE",
                    dispatched = true,
                    executionReceipt = buildJsonObject { put("schema", "github.dispatch.v1") }
                )
            )
        )
    }

    @Test fun exactMissingPagesResumeOnceWithoutTurningIncompleteCoverageIntoSuccess() {
        val source = gap(7, 1, 505)
        val tools = listOf(GitHubOperationTool.definition("github_pr", "github_pr__selected"))
        val next = requireNotNull(GitHubReplayRecovery.nextRemoteRead(listOf(source), tools))
        assertEquals(JsonPrimitive(1), next.arguments["page"])
        assertEquals(JsonPrimitive(100), next.arguments["per_page"])
        assertTrue(source.results.single().isError)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", source.results.single().errorCode)
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(source), tools, allowPageRecovery = false))
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(source, AgentToolExchange(listOf(next), emptyList())), tools))
    }

    @Test fun growingPartialCoverageAdvancesButAnUnchangedGapStillStalls() {
        val progress = GitHubInvestigationProgress("Review every pull request and its changed source")
        for ((page, unique) in listOf(37 to 607, 1 to 637, 2 to 667, 3 to 697, 4 to 727)) {
            assertNull(progress.observe(gap(page, page + 1, unique)))
            assertTrue(progress.partialPageAdvanced)
        }
        repeat(3) {
            assertNull(progress.observe(gap(4, 5, 727)))
            assertFalse(progress.partialPageAdvanced)
        }
        assertNotNull(progress.observe(gap(4, 5, 727)))
    }

    @Test fun unissuedOrChangedScopeCorrectionsCannotScheduleReads() {
        val source = gap(7, 1, 505)
        val call = source.calls.single()
        val result = source.results.single()
        val body = (result.content as ToolResultContent.Json).value as JsonObject
        val foreign = JsonObject(
            body + (
                "correction_call" to buildJsonObject {
                    put("tool", call.name)
                    put("arguments", JsonObject(call.arguments + mapOf("page" to JsonPrimitive(1), "repo" to JsonPrimitive("another"))))
                }
                )
        )
        assertNull(GitHubRemotePageRecovery.correction(call, result.copy(content = ToolResultContent.Json(foreign))))
        assertNull(GitHubRemotePageRecovery.correction(call, result.copy(dispatched = false)))
        assertNull(GitHubRemotePageRecovery.correction(call, result.copy(executionReceipt = null)))
        val changed = JsonObject(body + ("pagination_progress" to JsonObject((body["pagination_progress"] as JsonObject) + ("upstream_changed_during_traversal" to JsonPrimitive(true)))))
        assertNull(GitHubRemotePageRecovery.correction(call, result.copy(content = ToolResultContent.Json(changed))))
    }

    @Test fun contextGapKeepsBothObservedRevisionsAndDoesNotRefreshTheInventory() {
        val head = JsonPrimitive("a".repeat(40))
        val base = JsonPrimitive("b".repeat(40))
        val source = gap(37, 1, 607)
        val call = source.calls.single().copy(
            arguments = buildJsonObject {
                put("action", "context")
                put("owner", "owner")
                put("repo", "repo")
                put("pull_number", 2651)
                put("page", 37)
                put("per_page", 30)
            }
        )
        val raw = (source.results.single().content as ToolResultContent.Json).value as JsonObject
        val data = JsonObject(
            raw + buildJsonObject {
                put("head_sha", head)
                put("base_sha", base)
                put("effective_per_page", 30)
                put(
                    "changed_file_coverage",
                    buildJsonObject {
                        put("source", "GITHUB_PR_FILES")
                        put("reason", "MISSING_PR_FILE_PAGES")
                        put("head_sha", head)
                        put("base_sha", base)
                        put("first_unobserved_page", 1)
                        put("remote_pages_observed", JsonArray(listOf(JsonPrimitive(37))))
                    }
                )
            }
        )
        val expected = requireNotNull(dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory.recoveryArguments(call.arguments, data, JsonPrimitive(1)))
        val result = source.results.single().copy(
            content = ToolResultContent.Json(
                JsonObject(
                    data + (
                        "correction_call" to buildJsonObject {
                            put("tool", call.name)
                            put("arguments", expected)
                        }
                        )
                )
            )
        )
        val correction = requireNotNull(GitHubRemotePageRecovery.correction(call, result))
        val args = correction["arguments"] as JsonObject
        assertEquals(head, args["expected_head_sha"])
        assertEquals(base, args["expected_base_sha"])
        assertFalse("verify_live" in args)
        assertEquals(JsonPrimitive(false), args["include_checks"])
    }
}
