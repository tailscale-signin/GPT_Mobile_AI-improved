package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSelfTestPullReadsTest {
    private val oldHead = "a".repeat(40)
    private val freshHead = "b".repeat(40)
    private val workspaceHead = "c".repeat(40)
    private val tool = GitHubOperationTool.definition("github_pr").copy(name = "github_pr__selected")
    private val workspace = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"github_context","arguments":{"action":"status"},"result":{"commit_sha":"$workspaceHead","branch":"main"}}""")
    private val listed = receipt("list", """{"pull_requests":[{"number":2367,"state":"open","head":{"sha":"$oldHead"}}]}""")

    @Test fun newerSamePullHeadersReplaceTheListHeadWithoutChangingTheWorkspaceRevision() {
        val headers = receipt("headers", """{"pull_request":{"number":2367,"head":{"sha":"$freshHead"}}}""")
        val next = available(listOf(listed, headers))
        val context = next.single { it.arguments["action"] == JsonPrimitive("context") }
        assertEquals(JsonPrimitive(2367), context.arguments["pull_number"])
        assertEquals(JsonPrimitive(freshHead), context.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(workspaceHead), GitHubSelfTestPrerequisites.selected(listOf(workspace, listed, headers))?.head)
        assertEquals(null, next.single { it.arguments["action"] == JsonPrimitive("agent_merge_status") }.arguments["expected_head_sha"])
        next.forEach { assertTrue(GitHubSelfTestReads.valid(tool, it.arguments)) }
    }

    @Test fun changedHeadReadUsesTheObservedFreshHeadOnceAndStopsAfterAnotherChange() {
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        val failed = failed()
        val retry = available(listOf(listed, headers, failed)).single { it.arguments["action"] == JsonPrimitive("context") }
        assertTrue(retry.callId.startsWith("pr-head-retry-"))
        assertEquals(JsonObject((failed["arguments"] as JsonObject) + ("expected_head_sha" to JsonPrimitive(freshHead))), retry.arguments)
        assertEquals(tool.name, retry.name)
        val attempted = attempted(retry, false)
        val latest = receipt("headers", """{"number":2367,"head":{"sha":"${"d".repeat(40)}"}}""")
        assertFalse(available(listOf(listed, headers, failed, attempted, latest)).any { it.arguments["action"] == JsonPrimitive("context") })
        assertFalse(available(listOf(listed, headers, failed, attempted(retry, true))).any { it.arguments["action"] == JsonPrimitive("context") })
    }

    @Test fun changedPinnedHeadRestartsTheOldFileAndCheckOffsets() {
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        val stale = JsonObject(
            failed() + ("arguments" to json("""{"action":"context","pull_number":2367,"expected_head_sha":"$oldHead","verify_live":true,"page":4,"check_page":3,"per_page":10}"""))
        )
        val retry = available(listOf(listed, headers, stale)).single { it.callId.startsWith("pr-head-retry-") }
        assertEquals(JsonPrimitive(freshHead), retry.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(1), retry.arguments["page"])
        assertEquals(JsonPrimitive(1), retry.arguments["check_page"])
        assertEquals(JsonPrimitive(10), retry.arguments["per_page"])
        assertFalse(available(listOf(listed, headers, stale, attempted(retry, false))).any { it.callId.startsWith("pr-head-retry-") })
    }

    @Test fun oldSuccessfulReadDoesNotQualifyTheNewHeadAndCurrentHeadIsNotReadTwice() {
        val oldSuccess = JsonObject(failed() + ("success" to JsonPrimitive(true)))
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        val read = available(listOf(listed, oldSuccess, headers)).single { it.arguments["action"] == JsonPrimitive("context") }
        assertEquals(JsonPrimitive(freshHead), read.arguments["expected_head_sha"])
        assertFalse(read.callId.startsWith("pr-head-retry-"))
        assertFalse(available(listOf(listed, oldSuccess, headers, attempted(read, true))).any { it.arguments["action"] == JsonPrimitive("context") })
    }

    @Test fun latestStaleReadCanRecoverAfterAnOlderSuccessButNoSecondRecoveryIsGranted() {
        val oldSuccess = JsonObject(failed() + ("success" to JsonPrimitive(true)))
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        val firstRead = available(listOf(listed, oldSuccess, headers)).single { it.arguments["action"] == JsonPrimitive("context") }
        val stale = attempted(firstRead, false)
        val newestHead = "d".repeat(40)
        val fresh = receipt("headers", """{"number":2367,"head":{"sha":"$newestHead"}}""")
        val retry = available(listOf(listed, oldSuccess, headers, stale, fresh)).single { it.arguments["action"] == JsonPrimitive("context") }
        assertTrue(retry.callId.startsWith("pr-head-retry-"))
        assertEquals(JsonPrimitive(newestHead), retry.arguments["expected_head_sha"])
        assertFalse(available(listOf(listed, oldSuccess, headers, stale, fresh, attempted(retry, false))).any { it.arguments["action"] == JsonPrimitive("context") })
        val denied = JsonObject(stale + ("error_code" to JsonPrimitive("GITHUB_PERMISSION_DENIED")))
        assertFalse(available(listOf(listed, oldSuccess, headers, denied, fresh)).any { it.callId.startsWith("pr-head-") })
    }

    @Test fun missingFreshHeadGetsOneLiveHeaderRefreshThenOnePinnedRead() {
        val failure = failed()
        val refresh = available(listOf(listed, failure)).single { it.arguments["action"] == JsonPrimitive("headers") }
        assertTrue(refresh.callId.startsWith("pr-head-refresh-"))
        assertEquals(json("""{"action":"headers","pull_number":2367,"verify_live":true}"""), refresh.arguments)
        val refreshed = JsonObject(receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""") + ("call_id" to JsonPrimitive(refresh.callId)))
        val retry = available(listOf(listed, failure, refreshed)).single { it.arguments["action"] == JsonPrimitive("context") }
        assertTrue(retry.callId.startsWith("pr-head-retry-"))
        assertEquals(JsonPrimitive(freshHead), retry.arguments["expected_head_sha"])
        assertFalse(available(listOf(listed, failure, attempted(refresh, false))).any { it.callId.startsWith("pr-head-") })
        val unchanged = JsonObject(refreshed + ("result" to json("""{"number":2367,"head":{"sha":"$oldHead"}}""")))
        assertFalse(available(listOf(listed, failure, unchanged)).any { it.callId.startsWith("pr-head-") })
        val anotherFailure = JsonObject(failure + ("arguments" to JsonObject((failure["arguments"] as JsonObject) + ("action" to JsonPrimitive("threads")))))
        assertEquals(1, available(listOf(listed, failure, anotherFailure)).count { it.callId.startsWith("pr-head-refresh-") })
    }

    @Test fun aSecondChangeWhilePagingReacquiresHeadersOnceAndRestartsOnlyAtTheLiveHead() {
        val first = JsonObject(failed() + mapOf("arguments" to json("""{"action":"threads","pull_number":2367,"expected_head_sha":"$oldHead","verify_live":true}"""), "dispatched" to JsonPrimitive(true)))
        val refresh = available(listOf(listed, first)).single { it.callId.startsWith("pr-head-refresh-") }
        val header = liveHeader(refresh, freshHead)
        val retry = available(listOf(listed, first, header)).single { it.callId.startsWith("pr-head-retry-") }
        val page = json("""{"action":"context","pull_number":2367,"owner":"owner","repo":"repo","page":2,"per_page":10,"include_files":true,"include_checks":false,"include_patches":false,"expected_head_sha":"$freshHead","expected_base_sha":"$workspaceHead","verify_live":true}""")
        val rejected = JsonObject(failed() + mapOf("dispatched" to JsonPrimitive(true), "arguments" to page))
        val before = restored(listOf(listed, first, header, attempted(retry, true), rejected))
        val next = available(before)
        assertFalse(next.any { it.arguments["expected_head_sha"] == JsonPrimitive(freshHead) })
        val renew = next.single { it.callId.startsWith("pr-head-refresh-") }
        assertTrue(renew.callId != refresh.callId)
        assertEquals(json("""{"action":"headers","owner":"owner","repo":"repo","pull_number":2367,"verify_live":true}"""), renew.arguments)
        assertNull(GitHubSelfTestPullReads.recoverReview(listOf(tool), before))
        val newest = "d".repeat(40)
        val after = restored(before + liveHeader(renew, newest))
        val restart = available(after).single { it.callId.startsWith("pr-head-retry-") }
        assertEquals(JsonObject(page + mapOf("page" to JsonPrimitive(1), "expected_head_sha" to JsonPrimitive(newest))), restart.arguments)
        assertFalse(available(restored(after + attempted(restart, false))).any { it.callId.startsWith("pr-head-") })
        for (invalid in listOf(
            JsonObject(liveHeader(renew, newest) + ("evidence_origin" to JsonPrimitive("CACHED"))),
            liveHeader(renew, freshHead),
            attempted(renew, false)
        )) {
            assertFalse(available(restored(before + invalid)).any { it.callId.startsWith("pr-head-") })
        }

        // Older sessions may already have spent the initial context retry on
        // the stale page-one pin, then attempted its queued page two as well.
        val firstPage = JsonObject(page + ("page" to JsonPrimitive(1)))
        val issued = JsonObject(
            receipt("context", """{"number":2367,"head_sha":"$freshHead"}""") + mapOf(
                "arguments" to firstPage,
                "dispatched" to JsonPrimitive(true),
                "source_head_sha" to JsonPrimitive(freshHead),
                "retained_result_complete" to JsonPrimitive(true),
                "result_sha256" to JsonPrimitive("e".repeat(64)),
                "retained_remote_continuations" to JsonArray(listOf(json("""{"call":{"tool":"${tool.name}","arguments":$page}}""")))
            )
        )
        val staleRetry = JsonObject(rejected + mapOf("call_id" to JsonPrimitive("${restart.callId}-134"), "arguments" to firstPage))
        val partial = before.dropLast(1) + issued + staleRetry
        for (saved in listOf(partial, partial + rejected)) {
            assertEquals(renew, available(restored(saved)).single { it.callId.startsWith("pr-head-") })
            val refreshed = restored(saved + liveHeader(renew, newest))
            val retryPage = available(refreshed).single { it.callId.startsWith("pr-head-retry-") }
            assertEquals(restart.arguments, retryPage.arguments)
            assertTrue(retryPage.callId != restart.callId)
            assertFalse(available(refreshed + attempted(retryPage, false)).any { it.callId.startsWith("pr-head-") })
            assertNull(GitHubSelfTestPullReads.recoverReview(listOf(tool), saved))
        }
        for (invalid in listOf(
            JsonObject(issued + ("retained_result_complete" to JsonPrimitive(false))),
            JsonObject(issued + ("evidence_origin" to JsonPrimitive("CACHED"))),
            JsonObject(issued + ("source_head_sha" to JsonPrimitive(oldHead))),
            JsonObject(issued + ("retained_remote_continuations" to JsonArray(emptyList())))
        )) {
            val saved = restored(before.dropLast(1) + invalid + staleRetry + rejected)
            assertFalse(available(saved).any { it.callId.startsWith("pr-head-") })
        }
    }

    @Test fun foreignUntrustedAndInconsistentHeadersCannotChangeTheSelectedPullHead() {
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        val alternatives = listOf(
            JsonObject(headers + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(headers + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(headers + ("tool" to JsonPrimitive("github_pr__other"))),
            JsonObject(headers + ("trusted" to JsonPrimitive(false))),
            JsonObject(headers + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(headers + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(headers + ("result" to json("""{"number":99,"head":{"sha":"$freshHead"}}"""))),
            JsonObject(headers + ("result" to json("""{"number":2367,"head":{"sha":"moving-branch"}}""")))
        )
        for (candidate in alternatives) {
            val context = available(listOf(listed, candidate)).single { it.arguments["action"] == JsonPrimitive("context") }
            assertEquals(JsonPrimitive(oldHead), context.arguments["expected_head_sha"])
            assertEquals(JsonPrimitive(2367), context.arguments["pull_number"])
        }
    }

    @Test fun recoveryCannotRetryAMutationPermissionFailureForeignPullOrHiddenTool() {
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        val failure = failed()
        for (candidate in listOf(
            JsonObject(failure + ("error_code" to JsonPrimitive("GITHUB_PERMISSION_DENIED"))),
            JsonObject(failure + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(failure + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(failure + ("arguments" to json("""{"action":"context","pull_number":99,"expected_head_sha":"$oldHead","verify_live":true}"""))),
            JsonObject(failure + ("arguments" to json("""{"action":"update","pull_number":2367,"expected_head_sha":"$oldHead","title":"change"}""")))
        )) {
            assertFalse(available(listOf(listed, headers, candidate)).any { it.callId.startsWith("pr-head-") })
        }
        assertTrue(GitHubSelfTestPullReads.recover(listOf(tool.copy(modelVisible = false)), listOf(listed, headers, failure), GitHubSelfTestPullReads.select(listOf(listed, headers))).isEmpty())
    }

    @Test fun unheadedContextRequiresItsOwnFreshLiveHeaderBeforeOnePinnedRead() {
        val failure = unheadedFailure()
        val oldHeaders = JsonObject(receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""") + mapOf("evidence_origin" to JsonPrimitive("LIVE"), "arguments" to json("""{"action":"headers","pull_number":2367,"verify_live":true}""")))
        val before = listOf(listed, oldHeaders, failure)
        val refresh = available(before).single { it.callId.startsWith("pr-head-refresh-") }
        assertEquals(json("""{"action":"headers","pull_number":2367,"verify_live":true}"""), refresh.arguments)
        assertFalse(available(before).any { it.arguments["action"] == JsonPrimitive("context") })
        for (observed in listOf(oldHead, freshHead)) {
            val refreshed = liveHeader(refresh, observed)
            val retry = available(before + refreshed).single { it.arguments["action"] == JsonPrimitive("context") }
            assertTrue(retry.callId.startsWith("pr-head-retry-"))
            assertEquals(tool.name, retry.name)
            assertEquals(json("""{"action":"context","pull_number":2367,"expected_head_sha":"$observed","verify_live":true}"""), retry.arguments)
            assertTrue(GitHubSelfTestReads.valid(tool, retry.arguments))
            assertFalse(available(before + refreshed + attempted(retry, true)).any { it.arguments["action"] == JsonPrimitive("context") })
        }
    }

    @Test fun unheadedRecoveryRestartsBothOffsetsAtTheFreshHeadAndRetainsReadOptionsAcrossRestore() {
        val original = json("""{"action":"context","owner":"owner","repo":"repo","pull_number":2367,"include_files":true,"include_checks":true,"include_patches":true,"page":4,"check_page":3,"per_page":30}""")
        val failure = unheadedFailure(original)
        val before = restored(listOf(listed, failure))
        val refresh = available(before).single { it.callId.startsWith("pr-head-refresh-") }
        assertEquals(refresh, available(restored(before)).single { it.callId.startsWith("pr-head-refresh-") })
        val refreshed = JsonObject(liveHeader(refresh, freshHead) + ("call_id" to JsonPrimitive("${refresh.callId}-resumed")))
        val after = restored(before + refreshed)
        val retry = available(after).single { it.arguments["action"] == JsonPrimitive("context") }
        assertEquals(JsonObject(original + mapOf("page" to JsonPrimitive(1), "check_page" to JsonPrimitive(1), "expected_head_sha" to JsonPrimitive(freshHead), "verify_live" to JsonPrimitive(true))), retry.arguments)
        assertEquals(retry, GitHubSelfTestPullReads.recoverReview(listOf(tool), after))
        assertEquals(retry, available(restored(after)).single { it.arguments["action"] == JsonPrimitive("context") })
        assertTrue(GitHubActionIdentity.matches(retry.name, retry.arguments, attempted(retry, false)))
        assertEquals(original, after[1]["arguments"])
        val secondFailure = JsonObject(attempted(retry, false) + ("call_id" to JsonPrimitive("${retry.callId}-resumed")))
        assertFalse(available(restored(after + secondFailure)).any { it.callId.startsWith("pr-head-") })
    }

    @Test fun ordinaryReviewKeepsAnExplicitHeadPinWhenTheBranchAdvances() {
        val headers = receipt("headers", """{"number":2367,"head":{"sha":"$freshHead"}}""")
        assertNull(GitHubSelfTestPullReads.recoverReview(listOf(tool), listOf(failed(), headers)))
    }

    @Test fun unheadedRecoveryRejectsFailedCachedMalformedAndPreFailureHeaderReceipts() {
        val failure = unheadedFailure()
        val before = listOf(listed, failure)
        val refresh = available(before).single { it.callId.startsWith("pr-head-refresh-") }
        val valid = liveHeader(refresh, freshHead)
        val arguments = valid["arguments"] as JsonObject
        val invalid = listOf(
            JsonObject(valid + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GITHUB_PERMISSION_DENIED"))),
            JsonObject(valid + ("evidence_origin" to JsonPrimitive("CACHED"))),
            JsonObject(valid + ("evidence_origin" to JsonPrimitive("LOCAL"))),
            JsonObject(valid + ("evidence_origin" to JsonPrimitive("MOCKED"))),
            JsonObject(valid + ("evidence_origin" to JsonPrimitive("NOT_TESTED"))),
            JsonObject(valid + ("arguments" to JsonObject(arguments - "verify_live"))),
            JsonObject(valid + ("arguments" to JsonObject(arguments + ("expected_head_sha" to JsonPrimitive(freshHead))))),
            JsonObject(valid + ("arguments" to JsonObject(arguments + ("pull_number" to JsonPrimitive(99))))),
            JsonObject(valid + ("result" to json("""{"number":99,"head":{"sha":"$freshHead"}}"""))),
            JsonObject(valid + ("result" to json("""{"number":2367,"head":{"sha":"moving-branch"}}"""))),
            JsonObject(valid + ("result" to json("""{"number":2367}""")))
        )
        for (candidate in invalid) {
            assertFalse(available(restored(before + candidate)).any { it.callId.startsWith("pr-head-") })
        }
        assertFalse(available(restored(listOf(listed, valid, failure))).any { it.callId.startsWith("pr-head-") })
        val repeated = JsonObject(valid + ("call_id" to JsonPrimitive("${refresh.callId}-second")))
        assertFalse(available(restored(before + valid + repeated)).any { it.callId.startsWith("pr-head-") })
        val unrelated = JsonObject(valid + ("call_id" to JsonPrimitive("ordinary-header")))
        val next = available(before + unrelated)
        assertFalse(next.any { it.arguments["action"] == JsonPrimitive("context") })
        assertEquals(refresh, next.single { it.callId.startsWith("pr-head-refresh-") })
        val foreign = listOf(
            JsonObject(valid + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(valid + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(valid + ("tool" to JsonPrimitive("github_pr__other"))),
            JsonObject(valid + ("trusted" to JsonPrimitive(false))),
            JsonObject(valid + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(valid + ("repository_role" to JsonPrimitive("READ_SOURCE")))
        )
        for (candidate in foreign) {
            val scoped = available(restored(before + candidate))
            assertFalse(scoped.any { it.arguments["action"] == JsonPrimitive("context") })
            assertEquals(refresh, scoped.single { it.callId.startsWith("pr-head-refresh-") })
        }
    }

    @Test fun unheadedRecoveryStopsWhenTheFreshLeaseChangesOrThePinnedRetryFails() {
        val failure = unheadedFailure()
        val before = listOf(listed, failure)
        val refresh = available(before).single { it.callId.startsWith("pr-head-refresh-") }
        val refreshed = liveHeader(refresh, freshHead)
        val retry = available(before + refreshed).single { it.arguments["action"] == JsonPrimitive("context") }
        val newer = receipt("headers", """{"number":2367,"head":{"sha":"${"d".repeat(40)}"}}""")
        assertFalse(available(restored(before + refreshed + newer)).any { it.callId.startsWith("pr-head-") })
        assertFalse(available(restored(before + refreshed + attempted(retry, false) + newer)).any { it.callId.startsWith("pr-head-") })
    }

    @Test fun unheadedRecoveryDoesNotTreatOtherPinsOrMalformedArgumentsAsAbsent() {
        val original = json("""{"action":"context","pull_number":2367}""")
        val fields = listOf(
            "expected_head" to JsonPrimitive(oldHead),
            "expected_base_sha" to JsonPrimitive(oldHead),
            "expected_head_sha" to JsonNull,
            "expected_head_sha" to JsonPrimitive(""),
            "expected_head_sha" to JsonPrimitive("main"),
            "expected_head_sha" to JsonPrimitive(7),
            "expected_head_sha" to JsonArray(emptyList()),
            "view_cursor" to JsonPrimitive("saved-view"),
            "verify_live" to JsonPrimitive("true"),
            "include_files" to JsonPrimitive("yes"),
            "owner" to JsonPrimitive("another-owner")
        )
        for (field in fields) {
            val failure = unheadedFailure(JsonObject(original + field))
            assertFalse(available(listOf(listed, failure)).any { it.callId.startsWith("pr-head-") })
        }
        for (action in listOf("headers", "comments", "reviews", "threads", "update")) {
            val failure = unheadedFailure(JsonObject(original + ("action" to JsonPrimitive(action))))
            assertFalse(available(listOf(listed, failure)).any { it.callId.startsWith("pr-head-") })
        }
    }

    @Test fun unheadedRecoveryRequiresCurrentTrustedScopeAndAnAvailableHeaderSchema() {
        val failure = unheadedFailure()
        val candidates = listOf(
            JsonObject(failure + ("trusted" to JsonPrimitive(false))),
            JsonObject(failure + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(failure + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(failure + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(failure + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(failure + ("tool" to JsonPrimitive("github_pr__other"))),
            JsonObject(failure + ("error_code" to JsonPrimitive("GITHUB_PERMISSION_DENIED"))),
            unheadedFailure(json("""{"action":"context","pull_number":99}"""))
        )
        for (candidate in candidates) {
            assertFalse(available(listOf(listed, candidate)).any { it.callId.startsWith("pr-head-") })
        }
        val observations = listOf(workspace, listed, failure)
        val selected = GitHubSelfTestPullReads.select(observations)
        val contextOnly = tool.copy(inputSchema = json("""{"type":"object","properties":{"action":{"const":"context"},"pull_number":{"type":"integer"},"verify_live":{"type":"boolean"},"expected_head_sha":{"type":"string"}},"required":["action","pull_number"],"additionalProperties":false}"""))
        for (definitions in listOf(emptyList(), listOf(tool.copy(modelVisible = false)), listOf(tool, tool), listOf(contextOnly))) {
            assertTrue(GitHubSelfTestPullReads.recover(definitions, observations, selected).isEmpty())
        }
    }

    @Test fun unheadedRecoveryUsesTheExistingPreparationAcquisitionReserve() {
        val failure = unheadedFailure()
        val selected = JsonObject(workspace + mapOf("receipt_id" to JsonPrimitive("selected"), "workspace_branch" to JsonPrimitive("main"), "dispatched" to JsonPrimitive(true), "evidence_origin" to JsonPrimitive("LIVE")))
        val receipts = listOf(selected, listed, failure).mapIndexed { index, receipt -> index.toString() to receipt }.toMap()
        val expected = available(listOf(listed, failure)).single { it.callId.startsWith("pr-head-refresh-") }
        fun preparation(remaining: Int, observed: Map<String, JsonObject> = receipts, contract: JsonObject? = null) =
            GitHubIntegrationPreparation.snapshot("test all GitHub tools", observed, listOf(tool), JsonArray(emptyList()), remaining, null, acceptedContract = contract)
        val prepared = preparation(64)["ready_reads"] as JsonArray
        assertTrue(prepared.filterIsInstance<JsonObject>().any { it["tool"] == JsonPrimitive(expected.name) && it["arguments"] == expected.arguments })
        assertEquals(JsonPrimitive(0), preparation(0)["ready_read_count"])
        assertEquals(JsonArray(emptyList()), preparation(0)["ready_reads"])
        val unreserved = preparation(GitHubChecklistBudget.VERIFICATION_RESERVE)
        assertEquals(JsonPrimitive(0), (unreserved["budget"] as JsonObject)["verification_reserve"])
        assertTrue((unreserved["ready_reads"] as JsonArray).filterIsInstance<JsonObject>().any { it["arguments"] == expected.arguments })
        val staged = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"github_write","arguments":{},"result":{"status":"STAGED","stage_id":"pull-proof","committed":false}}""")
        val observed = receipts + ("staged" to staged)
        val contract = json("""{"tool_call_limit":32,"acceptance_criteria":["Run validation tests"]}""")
        val protected = preparation(GitHubChecklistBudget.VERIFICATION_RESERVE, observed, contract)
        assertEquals(JsonPrimitive(GitHubChecklistBudget.VERIFICATION_RESERVE), (protected["budget"] as JsonObject)["verification_reserve"])
        assertEquals(JsonPrimitive(0), protected["ready_read_count"])
        assertEquals(JsonArray(emptyList()), protected["ready_reads"])
        val resumed = preparation(GitHubChecklistBudget.VERIFICATION_RESERVE + 1, observed, contract)
        assertTrue((resumed["ready_reads"] as JsonArray).filterIsInstance<JsonObject>().any { it["arguments"] == expected.arguments })
    }

    private fun unheadedFailure(arguments: JsonObject = json("""{"action":"context","pull_number":2367}""")) = JsonObject(failed() + ("arguments" to arguments))

    private fun liveHeader(call: ProviderEvent.ToolCall, head: String) = JsonObject(
        receipt("headers", """{"number":2367,"head":{"sha":"$head"}}""") + mapOf(
            "call_id" to JsonPrimitive(call.callId),
            "arguments" to call.arguments,
            "dispatched" to JsonPrimitive(true),
            "evidence_origin" to JsonPrimitive("LIVE")
        )
    )

    private fun restored(receipts: List<JsonObject>) = (Json.parseToJsonElement(JsonArray(receipts).toString()) as JsonArray).map { it as JsonObject }

    private fun available(receipts: List<JsonObject>) = GitHubSelfTestReads.available(listOf(tool), listOf(workspace) + receipts)

    private fun receipt(action: String, result: String): JsonObject = json(
        """{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${tool.name}","arguments":{"action":"$action"${if (action == "list") "" else ",\"pull_number\":2367"}},"result":$result}"""
    )

    private fun failed() = JsonObject(receipt("context", "{}") + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GITHUB_PR_HEAD_CHANGED"), "arguments" to json("""{"action":"context","pull_number":2367,"expected_head_sha":"$oldHead","verify_live":true}""")))

    private fun attempted(call: ProviderEvent.ToolCall, success: Boolean) = JsonObject(failed() + mapOf("call_id" to JsonPrimitive(call.callId), "arguments" to call.arguments, "success" to JsonPrimitive(success)))
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
}
