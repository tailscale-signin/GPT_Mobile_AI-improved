package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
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
        val boundary = GitHubPaginationBoundary()
        var assessment: GitHubPaginationBoundary.Assessment? = null
        for (number in 2..page) {
            assessment = boundary.assessPage(
                "github_pr",
                JsonObject(call.arguments + mapOf("action" to JsonPrimitive("list_pull_requests"), "page" to JsonPrimitive(number))),
                buildJsonObject {
                    put("pull_requests", JsonArray(((number - 2) * 100 + 1..minOf((number - 1) * 100, unique)).map { id -> buildJsonObject { put("id", id) } }))
                    put("has_more", number < page)
                }
            )
        }
        val observed = requireNotNull(assessment)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", observed.errorCode)
        val coverage = observed.data.getValue("pagination_progress") as JsonObject
        assertEquals(JsonPrimitive(missing), coverage["first_unobserved_page"])
        assertEquals(JsonPrimitive(unique), coverage["unique_records_observed"])
        val body = JsonObject(
            observed.data + (
                "correction_call" to buildJsonObject {
                    put("tool", call.name)
                    put("arguments", JsonObject(call.arguments + ("page" to JsonPrimitive(missing))))
                }
                )
        )
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(body),
            true,
            errorCode = observed.errorCode,
            dispatched = true,
            executionReceipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "OBSERVED")
                put("parent_result_successful", true)
                put("read_response_observations", 1)
                put(
                    "resource_context",
                    buildJsonObject {
                        put("owner", "owner")
                        put("repo", "repo")
                        put("page", page)
                        put("per_page", 100)
                    }
                )
                put("pagination_progress", coverage)
            }
        )
        return AgentToolExchange(listOf(call), listOf(result))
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

    @Test fun malformedNativeObservationsCannotScheduleAMissingPage() {
        val source = gap(7, 1, 505)
        val original = source.results.single()
        val receipt = original.executionReceipt!!
        val resource = receipt.getValue("resource_context") as JsonObject
        val tools = listOf(GitHubOperationTool.definition("github_pr", "github_pr__selected"))
        val invalid = listOf(
            original.copy(executionReceipt = JsonObject(receipt + ("phase" to JsonPrimitive("READ_FAILED")))),
            original.copy(executionReceipt = JsonObject(receipt - "read_response_observations")),
            original.copy(executionReceipt = JsonObject(receipt + ("resource_context" to JsonObject(resource + ("repo" to JsonPrimitive("foreign")))))),
            original.copy(executionReceipt = JsonObject(receipt + ("resource_context" to JsonObject(resource + ("per_page" to JsonPrimitive("100")))))),
            original.copy(toolCallBudgetExhausted = true)
        )
        invalid.forEach { result ->
            assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(source.copy(results = listOf(result))), tools))
        }
    }

    @Test fun growingPartialCoverageAdvancesButAnUnchangedGapStillStalls() {
        val progress = GitHubInvestigationProgress("Review every pull request and its changed source")
        val fixture = GitHubPartialReadProgressTest.Fixture()
        fun source(page: Int) = fixture.page(page).let { (call, result) -> AgentToolExchange(listOf(call), listOf(result)) }
        for ((page, unique) in listOf(37 to 607, 1 to 637, 2 to 667, 3 to 697, 4 to 727)) {
            val current = source(page)
            assertEquals(JsonPrimitive(unique), (current.results.single().executionReceipt?.get("pagination_progress") as JsonObject)["unique_records_observed"])
            assertNull(progress.observe(current))
            assertTrue(progress.partialPageAdvanced)
        }
        repeat(3) {
            assertNull(progress.observe(source(4)))
            assertFalse(progress.partialPageAdvanced)
        }
        assertNotNull(progress.observe(source(4)))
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
        val (call, result) = GitHubPartialReadProgressTest.Fixture().page(37)
        val correction = requireNotNull(GitHubRemotePageRecovery.correction(call, result))
        val args = correction["arguments"] as JsonObject
        assertEquals(head, args["expected_head_sha"])
        assertEquals(base, args["expected_base_sha"])
        assertFalse("verify_live" in args)
        assertEquals(JsonPrimitive(false), args["include_checks"])
    }

    @Test fun commentGapsRequireTheSamePullOrIssueIdentity() {
        for ((family, action, nativeAction, numberField) in listOf(
            listOf("github_pr", "comments", "get_pull_request_comments", "pull_number"),
            listOf("github_issue", "comments", "issue_comments", "issue_number"),
            listOf("github_issue", "history", "issue_events", "issue_number")
        )) {
            val arguments = buildJsonObject {
                put("action", action)
                put("owner", "owner")
                put("repo", "repo")
                put(numberField, 42)
                put("per_page", 10)
                put("page", 2)
            }
            val call = ProviderEvent.ToolCall("comment-page", "${family}__selected", arguments)
            val native = JsonObject(arguments + ("action" to JsonPrimitive(nativeAction)))
            val assessment = GitHubPaginationBoundary().assessPage(
                family,
                native,
                buildJsonObject {
                    put("comments", JsonArray(listOf(buildJsonObject { put("id", 7) })))
                    put("has_more", false)
                }
            )
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", assessment.errorCode)
            val progress = assessment.data.getValue("pagination_progress")
            val correction = JsonObject(arguments + ("page" to JsonPrimitive(1)))
            val result = AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    JsonObject(
                        assessment.data + (
                            "correction_call" to buildJsonObject {
                                put("tool", call.name)
                                put("arguments", correction)
                            }
                            )
                    )
                ),
                true,
                errorCode = assessment.errorCode,
                dispatched = true,
                executionReceipt = buildJsonObject {
                    put("schema", "github.dispatch.v1")
                    put("phase", "OBSERVED")
                    put("parent_result_successful", true)
                    put("read_response_observations", 1)
                    put(
                        "resource_context",
                        buildJsonObject {
                            put("owner", "owner")
                            put("repo", "repo")
                            put(numberField, 42)
                            put("page", 2)
                            put("per_page", 10)
                        }
                    )
                    put("pagination_progress", progress)
                }
            )
            assertEquals(correction, GitHubRemotePageRecovery.correction(call, result)?.get("arguments"))
            val receipt = requireNotNull(result.executionReceipt)
            val wrongResource = JsonObject((receipt.getValue("resource_context") as JsonObject) + (numberField to JsonPrimitive(43)))
            assertNull(GitHubRemotePageRecovery.correction(call, result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to wrongResource)))))
        }
    }

    @Test fun issueInventoryRestartsWithoutAnUnrelatedOpaqueCursor() {
        val arguments = buildJsonObject {
            put("action", "list")
            put("owner", "owner")
            put("repo", "repo")
            put("per_page", 10)
            put("page", 2)
            put("after", "issued-cursor")
        }
        val call = ProviderEvent.ToolCall("issue-page", "github_issue__selected", arguments)
        val assessment = GitHubPaginationBoundary().assessPage(
            "github_issue",
            JsonObject(arguments + ("action" to JsonPrimitive("list_issues"))),
            buildJsonObject {
                put("items", JsonArray(listOf(buildJsonObject { put("id", 7) })))
                put("has_more", false)
            }
        )
        val correction = JsonObject((arguments - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                JsonObject(
                    assessment.data + (
                        "correction_call" to buildJsonObject {
                            put("tool", call.name)
                            put("arguments", correction)
                        }
                        )
                )
            ),
            true,
            errorCode = assessment.errorCode,
            dispatched = true,
            executionReceipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "OBSERVED")
                put("parent_result_successful", true)
                put("read_response_observations", 1)
                put(
                    "resource_context",
                    buildJsonObject {
                        put("owner", "owner")
                        put("repo", "repo")
                        put("page", 2)
                        put("per_page", 10)
                    }
                )
                put("pagination_progress", assessment.data.getValue("pagination_progress"))
            }
        )
        assertEquals(correction, GitHubRemotePageRecovery.correction(call, result)?.get("arguments"))
    }
}
