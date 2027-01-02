package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubStatusPlanningBudgetTest {
    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val now = 1_000_000L
    private val task = GitHubQuickWorkflow.defaults.single { it.id == "status" }.prompt
    private val tools = listOf("github_context", "github_pr", "github_ci").map { GitHubOperationTool.definition(it) }
    private val criteria = GitHubStatusRequest.requirements(task)

    private fun next(rows: Map<String, JsonObject>, remaining: Int, accepted: List<String> = criteria, protectLastPages: Boolean = true) = GitHubStatusRequest.nextCall(
        tools,
        rows,
        now,
        0,
        task,
        "owner/repo",
        remainingCalls = remaining,
        acceptedCriteria = accepted,
        protectLastPages = protectLastPages
    )

    private fun receipt(call: ProviderEvent.ToolCall, totalChecks: Int = 3100): JsonObject = buildJsonObject {
        put("tool", call.name)
        put("arguments", call.arguments)
        put("repository", "owner/repo")
        put("repository_role", "WRITE_DESTINATION")
        put("success", true)
        put("trusted", true)
        put("verification_eligible", true)
        put("observed_at_ms", now)
        put("epoch", 0)
        put("result", source(call, totalChecks))
    }

    private fun source(call: ProviderEvent.ToolCall, totalChecks: Int): JsonObject = buildJsonObject {
        when (call.name to call.arguments.getValue("action").jsonPrimitive.content) {
            "github_context" to "status" -> {
                put("repository", buildJsonObject { put("full_name", "owner/repo") })
                put("branch", "main")
                put("commit_sha", head)
                put("status_availability", buildJsonObject { put("latest_workflow", "No workflow run was returned for the selected ref") })
            }
            "github_context" to "checks" -> {
                val page = call.arguments["page"]?.jsonPrimitive?.intOrNull ?: 1
                val first = (page - 1) * 100 + 1
                val count = (totalChecks - first + 1).coerceIn(0, 100)
                put("commit_sha", head)
                put("page", page)
                put("per_page", 100)
                put("checks", totalChecks)
                put("statuses", 0)
                put("has_more", page * 100 < totalChecks)
                put(
                    "check_details",
                    buildJsonObject {
                        put("total_count", totalChecks)
                        put(
                            "check_runs",
                            JsonArray(
                                List(count) { index ->
                                    buildJsonObject {
                                        put("id", first + index)
                                        put("name", "Required check ${first + index}")
                                        put("head_sha", head)
                                        put("status", "completed")
                                        put("conclusion", if (first + index == 1) "failure" else "success")
                                    }
                                }
                            )
                        )
                    }
                )
                put(
                    "status_details",
                    buildJsonObject {
                        put("total_count", 0)
                        put("statuses", JsonArray(emptyList()))
                    }
                )
            }
            "github_context" to "commits" -> {
                put("commit_sha", head)
                put("items", JsonArray(emptyList()))
            }
            "github_context" to "branch" -> {
                put(
                    "branch",
                    buildJsonObject {
                        put("name", "main")
                        put("commit", buildJsonObject { put("sha", head) })
                    }
                )
                put(
                    "policy",
                    buildJsonObject {
                        put("required_checks_complete", true)
                        put("required_checks_state", "VERIFIED_NONE")
                    }
                )
            }
            "github_ci" to "runs" -> {
                put("workflow_runs", JsonArray(emptyList()))
                put("returned", 0)
                put("has_more", false)
            }
            "github_pr" to "list" -> {
                put(
                    "items",
                    JsonArray(
                        listOf(12, 13).map { number ->
                            buildJsonObject {
                                put("number", number)
                                put("head", buildJsonObject { put("sha", head) })
                                put("base", buildJsonObject { put("sha", base) })
                            }
                        }
                    )
                )
                put("page", 1)
                put("per_page", 100)
                put("has_more", false)
            }
            "github_pr" to "context" -> put(
                "merge_health",
                buildJsonObject {
                    put("headSha", head)
                    put("baseSha", base)
                    put("review", "REVIEW_REQUIRED")
                }
            )
            else -> error("Unexpected status operation $call")
        }
    }

    private fun initial(count: Int = 2, totalChecks: Int = 3100): LinkedHashMap<String, JsonObject> {
        val rows = linkedMapOf<String, JsonObject>()
        repeat(count) {
            // A fixture without budget protection records the six independent base reads.
            val call = requireNotNull(GitHubStatusRequest.nextCall(tools, rows, now, 0, task, "owner/repo"))
            rows[call.callId] = receipt(call, totalChecks)
        }
        return rows
    }

    private fun review(number: Int) = ProviderEvent.ToolCall(
        "review-$number",
        "github_pr",
        buildJsonObject {
            put("action", "context")
            put("pull_number", number)
            put("expected_head_sha", head)
            put("expected_base_sha", base)
            put("include_health", true)
            put("include_files", false)
            put("include_checks", false)
        }
    )

    private fun pullPage(number: Int, pullNumber: Int, more: Boolean): JsonObject {
        val call = ProviderEvent.ToolCall(
            "pull-page-$number",
            "github_pr",
            buildJsonObject {
                put("action", "list")
                put("state", "open")
                put("page", number)
                put("per_page", 1)
            }
        )
        return JsonObject(
            receipt(call) + (
                "result" to buildJsonObject {
                    put(
                        "items",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("number", pullNumber)
                                    put("head", buildJsonObject { put("sha", head) })
                                    put("base", buildJsonObject { put("sha", base) })
                                }
                            )
                        )
                    )
                    put("page", number)
                    put("per_page", 1)
                    put("has_more", more)
                }
                )
        )
    }

    @Test fun statusReportRejectsOtherOperationsAndBranchesEvenWhenTheShaMatches() {
        val rows = initial(1)
        fun add(id: String, tool: String, args: JsonObject, result: JsonObject) {
            val original = rows.values.first()
            rows[id] = JsonObject(original + mapOf("tool" to JsonPrimitive(tool), "arguments" to args, "result" to result))
        }
        fun failures(id: String, branch: String, name: String) {
            add(
                id,
                "github_ci",
                buildJsonObject {
                    put("action", "runs")
                    put("status", "failure")
                    put("branch", branch)
                    put("page", 1)
                },
                buildJsonObject {
                    put("returned", 1)
                    put("workflow_runs", JsonArray(listOf(buildJsonObject { put("name", name) })))
                }
            )
        }
        failures("selected", "main", "Correct run")
        failures("other", "release", "Wrong branch")
        add(
            "different-purpose",
            "github_issue",
            buildJsonObject { put("action", "context") },
            buildJsonObject {
                put("commit_sha", head)
                put("branch", "different-purpose")
                put("latest_workflow", buildJsonObject { put("name", "Unrelated result") })
            }
        )
        val report = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true))
        assertTrue(report.first, "Correct run" in report.first)
        assertFalse(report.first, "Wrong branch" in report.first || "Unrelated result" in report.first || "different-purpose" in report.first)
        assertEquals(JsonPrimitive(false), report.second["completion_verified"])
    }

    @Test fun refreshedFailureListReplacesRowsEvenWhenTheNewListIsEmpty() {
        val rows = initial(1)
        val args = buildJsonObject {
            put("action", "runs")
            put("branch", "main")
            put("status", "failure")
        }
        val source = receipt(ProviderEvent.ToolCall("failures", "github_ci", args))
        rows["old"] = JsonObject(
            source + (
                "result" to buildJsonObject {
                    put("returned", 1)
                    put("workflow_runs", JsonArray(listOf(buildJsonObject { put("name", "Old workflow") })))
                }
                )
        )
        rows["refreshed"] = source
        val (text, report) = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true))
        assertFalse(text, "Old workflow" in text)
        val row = report.getValue("status_coverage").jsonArray.single { it.jsonObject["item"] == JsonPrimitive("Recent failures") }.jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("refreshed"))), row["receipt_ids"])
        assertEquals(JsonPrimitive(true), row["observed"])
    }

    @Test fun aFailedOrTruncatedRefreshCannotReuseTheOldFailurePage() {
        val rows = initial(8, totalChecks = 0)
        val original = rows.values.single { it["tool"] == JsonPrimitive("github_ci") }
        for (refresh in listOf(
            JsonObject(original + mapOf("success" to JsonPrimitive(false), "result" to JsonNull)),
            JsonObject(original + ("result" to JsonObject(original.getValue("result").jsonObject + ("observationTruncated" to JsonPrimitive(true)))))
        )) {
            rows["refresh"] = refresh
            val (_, report) = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true))
            val gap = report.getValue("status_coverage").jsonArray.single { it.jsonObject["item"] == JsonPrimitive("Recent failures") }.jsonObject
            assertEquals(JsonPrimitive(false), gap["observed"])
            assertEquals(JsonArray(emptyList()), gap["receipt_ids"])
            assertEquals(JsonPrimitive(false), report["completion_verified"])
        }
    }

    @Test fun contradictoryFailureRowsGetOneLiveReadAndNeverBecomeCurrentEvidence() {
        for ((field, value) in listOf("head_branch" to "release", "conclusion" to "success")) {
            val rows = initial(8, totalChecks = 0)
            val selected = rows.entries.single { it.value["tool"] == JsonPrimitive("github_ci") }
            val invalid = buildJsonObject {
                put("returned", 1)
                put(
                    "workflow_runs",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("name", "Contradictory run")
                                put(field, value)
                            }
                        )
                    )
                )
            }
            rows[selected.key] = JsonObject(selected.value + ("result" to invalid))
            val (text, report) = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true))
            assertFalse(text, "Contradictory run" in text)
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            val live = requireNotNull(next(rows, 20))
            assertEquals("github_ci", live.name)
            assertEquals(JsonPrimitive(true), live.arguments["verify_live"])
            rows["refresh"] = receipt(live, totalChecks = 0)
            assertFalse(next(rows, 19)?.name == "github_ci")
        }
    }

    @Test fun permissionRefusalCannotConcealASecondPolicyFailureOrAnUnrelatedGap() {
        fun report(second: Int?, item: String = "Required-check policy"): JsonObject = buildJsonObject {
            put("task_kind", "STATUS_HEALTH")
            put("response_delivered", true)
            put("evidence_retention_complete", true)
            put(
                "execution_ledger",
                buildJsonObject {
                    put("unresolved_remote_outcomes", 0)
                    put("pending_approvals", JsonArray(emptyList()))
                    put("receipt_count", 2)
                    put(
                        "observation_kinds",
                        buildJsonObject {
                            put("MUTATION_COMPLETED", 0)
                            put("MUTATION_ACCEPTED", 0)
                            put("MUTATION_VERIFIED", 0)
                        }
                    )
                }
            )
            put(
                "stop_reason",
                buildJsonObject {
                    put("code", "STATUS_OBSERVATION_UNAVAILABLE")
                    put("pending_continuations", 0)
                }
            )
            val ok = buildJsonObject {
                put("item", "Recent commits")
                put("observed", true)
            }
            val missing = buildJsonObject {
                put("item", item)
                put("observed", false)
                put("branch_protection_http_status", 403)
                second?.let { put("branch_rules_http_status", it) }
            }
            put("status_coverage", JsonArray(listOf(ok, missing)))
        }
        for (code in listOf(429, 500, 503)) {
            assertEquals(GitHubTurnOutcome.UNFINISHED, GitHubTurnOutcome.of(report(code)))
        }
        assertEquals(GitHubTurnOutcome.UNFINISHED, GitHubTurnOutcome.of(report(403, "Recent failures")))
        for (code in listOf(200, 403, 404, null)) {
            assertEquals(GitHubTurnOutcome.DONE_WITH_GAPS, GitHubTurnOutcome.of(report(code)))
        }
    }

    @Test fun noticeAgreesWithRequiredCriteriaAndNeverExcusesAnotherBlockedRequirement() {
        val rows = initial(8, totalChecks = 0)
        val original = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true)).second
        val coverage = original.getValue("status_coverage").jsonArray.map {
            if (it.jsonObject["item"] != JsonPrimitive("Required-check policy")) {
                it
            } else {
                buildJsonObject {
                    put("item", "Required-check policy")
                    put("observed", false)
                    put("branch_protection_http_status", 403)
                }
            }
        }
        fun assessment(blocked: Int): JsonObject = buildJsonObject {
            put("task_kind", "STATUS_HEALTH")
            put("response_delivered", true)
            put("evidence_retention_complete", true)
            put("execution_ledger", Json.parseToJsonElement("""{"unresolved_remote_outcomes":0,"pending_approvals":[],"receipt_count":8,"observation_kinds":{"MUTATION_COMPLETED":0,"MUTATION_ACCEPTED":0,"MUTATION_VERIFIED":0}}"""))
            put("stop_reason", Json.parseToJsonElement("""{"code":"STATUS_OBSERVATION_UNAVAILABLE","pending_continuations":0}"""))
            put("status_coverage", JsonArray(coverage))
            put(
                "acceptance_ledger",
                buildJsonObject {
                    put(
                        "requirements",
                        JsonArray(
                            List(7) { index ->
                                buildJsonObject {
                                    put("required", true)
                                    put("state", if (index < blocked) "BLOCKED" else "PASS")
                                }
                            }
                        )
                    )
                }
            )
        }
        val policyOnly = assessment(1)
        assertEquals(GitHubTurnOutcome.DONE_WITH_GAPS, GitHubTurnOutcome.of(policyOnly))
        assertTrue(GitHubTurnOutcome.notice(policyOnly).startsWith("Report ready · 6 of 7 checked."))
        assertEquals(GitHubTurnOutcome.UNFINISHED, GitHubTurnOutcome.of(assessment(2)))
    }

    @Test fun incompleteHealthIdentityGetsOneLiveRefreshBeforeAnyPinnedReads() {
        for (missing in listOf("branch", "commit_sha", "repository")) {
            val original = initial(1).values.single()
            val incomplete = JsonObject(original + ("result" to JsonObject(original.getValue("result").jsonObject - missing)))
            val rows = linkedMapOf("partial" to incomplete)
            val refresh = requireNotNull(next(rows, 6))
            assertEquals("github_context", refresh.name)
            assertEquals(JsonPrimitive("status"), refresh.arguments["action"])
            assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
            rows["live"] = JsonObject(incomplete + ("arguments" to refresh.arguments))
            assertFalse(next(rows, 5)?.arguments?.get("action") == JsonPrimitive("status"))
            rows["live"] = receipt(refresh)
            val checks = requireNotNull(next(rows, 5))
            assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
            assertEquals(JsonPrimitive(head), checks.arguments["commit_sha"])
        }
    }

    @Test fun mismatchedRepositoryDoesNotAuthorizeReadsOrVerifyHealthFromAnotherHead() {
        val original = initial(1).values.single()
        val foreign = JsonObject(original + ("result" to JsonObject(original.getValue("result").jsonObject + ("repository" to buildJsonObject { put("full_name", "another/repo") }))))
        val rows = linkedMapOf("foreign" to foreign)
        val coverage = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.CheckInventory())
        assertFalse(coverage.first().available)
        assertFalse(coverage.single { it.item == "Latest workflow" }.available)
        val report = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true))
        assertFalse("another/repo" in report.first)
        assertEquals(JsonPrimitive(false), report.second["completion_verified"])
        val refresh = requireNotNull(next(rows, 6))
        assertEquals(JsonPrimitive("status"), refresh.arguments["action"])
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        rows["live"] = JsonObject(foreign + ("arguments" to refresh.arguments))
        assertEquals(null, next(rows, 5, listOf(criteria[2])))
        rows["live"] = receipt(refresh)
        assertEquals(JsonPrimitive("checks"), next(rows, 4)?.arguments?.get("action"))
    }

    @Test fun incompleteSuccessfulStatusReadsGetOneLiveRefresh() {
        val cases = listOf(
            Triple("github_context", "commits", "items"),
            Triple("github_context", "branch", "branch"),
            Triple("github_pr", "list", "items"),
            Triple("github_ci", "runs", "workflow_runs")
        )
        for ((tool, action, field) in cases) {
            val rows = initial(8, totalChecks = 0)
            val entry = rows.entries.single { (_, row) ->
                row["tool"] == JsonPrimitive(tool) &&
                    row.getValue("arguments").jsonObject["action"] == JsonPrimitive(action)
            }
            val original = entry.value
            val partial = JsonObject(original.getValue("result").jsonObject - field)
            rows[entry.key] = JsonObject(original + ("result" to partial))
            val refresh = requireNotNull(next(rows, 20))
            assertEquals(tool, refresh.name)
            assertEquals(JsonPrimitive(action), refresh.arguments["action"])
            assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
            rows["refresh"] = JsonObject(original + mapOf("result" to partial, "arguments" to refresh.arguments))
            val afterFailure = next(rows, 19)
            assertFalse(afterFailure?.name == tool && afterFailure.arguments["action"] == JsonPrimitive(action))
            rows["refresh"] = receipt(refresh, totalChecks = 0)
            val afterSuccess = next(rows, 19)
            assertFalse(afterSuccess?.name == tool && afterSuccess.arguments["action"] == JsonPrimitive(action))
        }
    }

    /** The recorded status read its five commits and its five failed runs twice, because older ones exist. */
    @Test fun aPageOfALongHistoryIsNotReadTwice() {
        for ((tool, action) in listOf("github_context" to "commits", "github_ci" to "runs")) {
            fun candidate(state: JsonObject): Boolean {
                val rows = initial(8, totalChecks = 0)
                val entry = rows.entries.single { (_, row) -> row["tool"] == JsonPrimitive(tool) && row.getValue("arguments").jsonObject["action"] == JsonPrimitive(action) }
                rows[entry.key] = JsonObject(entry.value + ("result" to JsonObject(entry.value.getValue("result").jsonObject + state)))
                val candidate = next(rows, 20)
                return candidate?.name == tool && candidate.arguments["action"] == JsonPrimitive(action)
            }
            assertFalse(action, candidate(JsonObject(mapOf("complete" to JsonPrimitive(false), "has_more" to JsonPrimitive(true)))))
            assertTrue(action, candidate(JsonObject(mapOf("complete" to JsonPrimitive(false), "has_more" to JsonPrimitive(false)))))
            assertTrue(action, candidate(JsonObject(mapOf("complete" to JsonPrimitive(false), "has_more" to JsonPrimitive(true), "observationTruncated" to JsonPrimitive(true)))))
        }
    }

    @Test fun unresolvedStatusReadsCannotBeRefreshed() {
        val rows = initial(8, totalChecks = 0)
        val entry = rows.entries.single { (_, row) ->
            row["tool"] == JsonPrimitive("github_context") &&
                row.getValue("arguments").jsonObject["action"] == JsonPrimitive("commits")
        }
        rows[entry.key] = JsonObject(
            entry.value + mapOf(
                "result" to JsonObject(entry.value.getValue("result").jsonObject - "items"),
                "requires_reconciliation" to JsonPrimitive(true)
            )
        )
        val candidate = next(rows, 20)
        assertFalse(candidate?.name == "github_context" && candidate.arguments["action"] == JsonPrimitive("commits"))
    }

    @Test fun incompleteStatusWithAnUnresolvedOutcomeCannotStartALiveRefresh() {
        val original = initial(1).values.single()
        val row = JsonObject(original + mapOf("result" to JsonObject(emptyMap()), "requires_reconciliation" to JsonPrimitive(true)))
        assertFalse(next(mapOf("partial" to row), 6)?.arguments?.get("verify_live") == JsonPrimitive(true))
    }

    @Test fun acceptedHealthScopeKeepsIndependentRequirementsAheadOfAnAllConsumingCheckReserve() {
        assertEquals(7, criteria.size)
        val rows = initial()
        val original = rows.toString()
        val call = requireNotNull(next(rows, 30))
        assertEquals("github_pr", call.name)
        assertEquals(JsonPrimitive("list"), call.arguments["action"])
        assertEquals(original, rows.toString())
        val checksOnly = requireNotNull(next(rows, 30, listOf(criteria[2])))
        assertEquals(JsonPrimitive("checks"), checksOnly.arguments["action"])
        assertEquals(JsonPrimitive(2), checksOnly.arguments["page"])
        assertEquals(JsonPrimitive(head), checksOnly.arguments["commit_sha"])
        val shadowCandidates = mutableListOf<ProviderEvent.ToolCall>()
        val shadow = requireNotNull(GitHubStatusRequest.nextCall(tools, rows, now, 0, task, "owner/repo", 30, listOf(criteria[2]), protectLastPages = false, observeCandidate = shadowCandidates::add))
        assertEquals(checksOnly.arguments, shadow.arguments)
        assertEquals(checksOnly.arguments, shadowCandidates.single().arguments)
    }

    @Test fun resumedSubsetDoesNotAcquireUnrelatedObservations() {
        val rows = linkedMapOf<String, JsonObject>()
        val headOnly = listOf(criteria[0])
        val status = requireNotNull(next(rows, 32, headOnly))
        assertEquals(JsonPrimitive("status"), status.arguments["action"])
        rows[status.callId] = receipt(status)
        assertEquals(null, next(rows, 31, headOnly))

        val policy = requireNotNull(next(rows, 31, listOf(GitHubStatusRequest.POLICY_REQUIREMENT)))
        assertEquals(JsonPrimitive("branch"), policy.arguments["action"])
        rows[policy.callId] = receipt(policy)
        assertEquals(null, next(rows, 30, listOf(GitHubStatusRequest.POLICY_REQUIREMENT)))
    }

    @Test fun knownReviewDecisionsCanCompleteBeforeAnUnaffordableCheckTraversal() {
        val rows = initial(6)
        val call = requireNotNull(next(rows, 26))
        assertEquals("github_pr", call.name)
        assertEquals(JsonPrimitive("context"), call.arguments["action"])
        assertEquals(JsonPrimitive(12), call.arguments["pull_number"])
        assertEquals(JsonPrimitive(head), call.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(base), call.arguments["expected_base_sha"])
        assertEquals(JsonPrimitive(false), call.arguments["include_checks"])
    }

    @Test fun thirtyTwoCallsRetainSixHealthCriteriaAndTheObservedFailureWithoutClaimingCompleteChecks() = verifyThirtyTwoCallHealthPlan(protectLastPages = true)

    @Test fun defaultShadowModeCompletesTheSameSixHealthCriteriaWithinThirtyTwoCalls() = verifyThirtyTwoCallHealthPlan(protectLastPages = false)

    private fun verifyThirtyTwoCallHealthPlan(protectLastPages: Boolean) {
        val rows = linkedMapOf<String, JsonObject>()
        repeat(32) {
            val call = requireNotNull(next(rows, 32 - rows.size, protectLastPages = protectLastPages))
            rows[call.callId] = receipt(call)
        }
        assertEquals(32, rows.size)
        val inventory = GitHubStatusEvidence.checks(rows, head, now, 0)
        val coverage = GitHubStatusEvidence.coverage(rows, now, 0, task, inventory)
        val requirements = GitHubStatusEvidence.requirements(task, criteria, coverage, rows)
        assertEquals(6, requirements.count { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(listOf(criteria[2]), requirements.filter { it["acceptance_state"] != JsonPrimitive("PASS") }.map { it.getValue("requirement").jsonPrimitive.content })
        assertFalse(inventory.complete)
        assertEquals(2500, inventory.observedChecks)
        assertEquals(1, inventory.outcomes["failure"])
        val report = buildJsonObject {
            put("completion_verified", requirements.all { it["acceptance_state"] == JsonPrimitive("PASS") })
            put("requirements", JsonArray(requirements))
            put("remaining_requirements", JsonArray(requirements.filter { it["acceptance_state"] != JsonPrimitive("PASS") }))
            put("status_coverage", JsonArray(coverage.map { it.row() }))
            put("check_inventory", inventory.row())
        }
        val budget = buildJsonObject {
            put("effective_call_limit", 32)
            put("used_calls", 32)
            put("remaining_calls", 0)
        }
        val checkpoint = GitHubStatusRequest.checkpoint(tools, rows, now, 0, task, "owner/repo", report, GitHubStatusRequest.budget(budget), protectLastPages = protectLastPages)
        assertEquals(JsonPrimitive(false), checkpoint["plan_complete"])
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), checkpoint.getValue("stop_reason").jsonObject["code"])
        assertEquals(JsonPrimitive(true), checkpoint.getValue("next_read").jsonObject["requires_new_allowance"])
        assertEquals(JsonPrimitive(head), checkpoint.getValue("next_read").jsonObject.getValue("arguments").jsonObject["commit_sha"])
        assertEquals(1, checkpoint.getValue("remaining_requirement_ids").jsonArray.size)
        assertEquals(JsonPrimitive(0), checkpoint.getValue("stage_budget").jsonObject["verification_reserve"])
        assertEquals(JsonPrimitive(32), checkpoint.getValue("stage_budget").jsonObject["effective_call_limit"])
    }

    @Test fun smallHealthInventoryKeepsTheExistingOrderWhenBothRequiredObservationsFit() {
        val rows = initial(6, totalChecks = 150)
        val call = requireNotNull(next(rows, 26))
        assertEquals(JsonPrimitive("checks"), call.arguments["action"])
        assertEquals(JsonPrimitive(2), call.arguments["page"])
        assertTrue(GitHubStatusEvidence.checks(rows, head, now, 0).minimumRemainingPageReads == 1)
    }

    @Test fun incompleteReviewInventoryCannotTakePriorityOverPinnedCheckPages() {
        val rows = initial(6)
        val pull = rows.entries.single { it.value["tool"] == JsonPrimitive("github_pr") }
        rows[pull.key] = JsonObject(pull.value + ("result" to JsonObject(pull.value.getValue("result").jsonObject + ("has_more" to JsonPrimitive(true)))))
        val call = requireNotNull(next(rows, 26))
        assertEquals(JsonPrimitive("checks"), call.arguments["action"])
        assertEquals(JsonPrimitive(head), call.arguments["commit_sha"])
    }

    @Test fun acceptedReviewPriorityIsIndependentOfExperimentalCheckProtection() {
        val rows = initial(6)
        val checks = requireNotNull(next(rows, 26, criteria - GitHubStatusRequest.REVIEWS_REQUIREMENT))
        assertEquals(JsonPrimitive("checks"), checks.arguments["action"])
        for (protect in listOf(false, true)) {
            val candidates = mutableListOf<ProviderEvent.ToolCall>()
            val selected = requireNotNull(GitHubStatusRequest.nextCall(tools, rows, now, 0, task, "owner/repo", 26, criteria, protectLastPages = protect, observeCandidate = candidates::add))
            assertEquals(JsonPrimitive("context"), selected.arguments["action"])
            assertEquals(JsonPrimitive(12), selected.arguments["pull_number"])
            assertTrue(candidates.isEmpty())
        }
    }

    @Test fun theLastAffordableCheckBoundaryStillAllowsACheaperCompleteReviewScope() {
        val rows = initial(6, totalChecks = 300)
        val observed = review(13)
        rows[observed.callId] = receipt(observed)
        val next = requireNotNull(next(rows, 2))
        assertEquals(JsonPrimitive("context"), next.arguments["action"])
        assertEquals(JsonPrimitive(12), next.arguments["pull_number"])
        rows[next.callId] = receipt(next)
        val checks = GitHubStatusEvidence.checks(rows, head, now, 0)
        val coverage = GitHubStatusEvidence.coverage(rows, now, 0, task, checks)
        assertTrue(coverage.single { it.item == "Outstanding review decisions" }.available)
        assertFalse(checks.complete)
    }

    @Test fun aBlockedOrCoolingReviewMemberCannotMakeTheCohortFinishable() {
        val rows = initial(6)
        val read = review(12)
        val blocked = JsonObject(receipt(read) + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("HTTP_403")))
        val cooling = JsonObject(
            blocked + mapOf(
                "error_code" to JsonPrimitive("GITHUB_TRANSIENT_NETWORK"),
                "execution" to buildJsonObject {
                    put("schema", "github.dispatch.v1")
                    put("phase", "READ_FAILED")
                    put("requires_reconciliation", false)
                    for (field in listOf("mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations")) put(field, 0)
                    put("retry_not_before_ms", now + 10_000)
                }
            )
        )
        for (failure in listOf(blocked, cooling)) {
            val selected = requireNotNull(next(rows + (read.callId to failure), 26))
            assertEquals(JsonPrimitive("checks"), selected.arguments["action"])
            assertEquals(JsonPrimitive(head), selected.arguments["commit_sha"])
        }
    }

    @Test fun unknownReviewGetsOneLiveReadAtTheSameRevisionsAndAReviewSpecificBlocker() {
        val rows = initial(6, totalChecks = 1)
        rows["review-13"] = receipt(review(13))
        fun unknown(call: ProviderEvent.ToolCall): JsonObject {
            val row = receipt(call)
            val result = row.getValue("result").jsonObject
            val health = JsonObject(result.getValue("merge_health").jsonObject + ("review" to JsonPrimitive("UNKNOWN")))
            return JsonObject(row + ("result" to JsonObject(result + ("merge_health" to health))))
        }
        rows["review-12"] = unknown(review(12))
        val live = requireNotNull(next(rows, 5))
        assertEquals("github_pr", live.name)
        assertEquals(JsonPrimitive(true), live.arguments["verify_live"])
        review(12).arguments.forEach { (key, value) -> assertEquals(value, live.arguments[key]) }
        rows[live.callId] = unknown(live)
        assertEquals(null, next(rows, 4))
        val report = requireNotNull(GitHubEvidencePolicy.status(rows, now, 0, task, acceptedRepository = "owner/repo", reportUnavailable = true)).second
        val checkpoint = GitHubStatusRequest.checkpoint(tools, rows, now, 0, task, "owner/repo", report, buildJsonObject { put("remaining_calls", 4) })
        val stop = checkpoint.getValue("stop_reason").jsonObject
        assertEquals(JsonPrimitive("STATUS_OBSERVATION_UNAVAILABLE"), stop["code"])
        assertEquals(JsonPrimitive(false), stop["automatic_retry_allowed"])
        val detail = stop.getValue("detail").jsonPrimitive.content
        assertTrue(detail, "#12" in detail && "#13" !in detail && "head and base" in detail)
        assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
        rows[live.callId] = receipt(live)
        assertTrue(GitHubStatusEvidence.reviews(rows, now, 0).complete)
    }

    @Test fun changedReviewRevisionRefreshesTheOpenInventoryBeforeRepinningHealthReads() {
        for (code in listOf("GITHUB_PR_HEAD_CHANGED", "EVIDENCE_REVISION_MISMATCH")) {
            val rows = initial(6, totalChecks = 0)
            rows["review-13"] = receipt(review(13))
            val failed = failedReview(review(12), code)
            rows["old-review-failed"] = failed
            val refresh = requireNotNull(next(rows, 12))
            assertEquals("github_pr", refresh.name)
            assertEquals(JsonPrimitive("list"), refresh.arguments["action"])
            assertEquals(JsonPrimitive("open"), refresh.arguments["state"])
            assertEquals(JsonPrimitive(1), refresh.arguments["page"])
            assertEquals(JsonPrimitive(100), refresh.arguments["per_page"])
            assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
            assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)

            val currentHead = "c".repeat(40)
            val currentBase = "d".repeat(40)
            rows[refresh.callId] = updatedPullInventory(refresh, currentHead, currentBase)
            val freshReview = requireNotNull(next(rows, 11))
            assertEquals(JsonPrimitive("context"), freshReview.arguments["action"])
            assertEquals(JsonPrimitive(12), freshReview.arguments["pull_number"])
            assertEquals(JsonPrimitive(currentHead), freshReview.arguments["expected_head_sha"])
            assertEquals(JsonPrimitive(currentBase), freshReview.arguments["expected_base_sha"])
            assertEquals(JsonPrimitive(false), freshReview.arguments["include_files"])
            assertEquals(JsonPrimitive(false), freshReview.arguments["include_checks"])
            assertEquals(JsonPrimitive(true), freshReview.arguments["verify_live"])
            assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
            rows[freshReview.callId] = JsonObject(
                receipt(freshReview) + (
                    "result" to buildJsonObject {
                        put(
                            "merge_health",
                            buildJsonObject {
                                put("headSha", currentHead)
                                put("baseSha", currentBase)
                                put("review", "REVIEW_REQUIRED")
                            }
                        )
                    }
                    )
            )
            assertTrue(GitHubStatusEvidence.reviews(rows, now, 0).complete)
            assertEquals(failed, rows["old-review-failed"])
            assertEquals(null, next(rows, 10))
        }
    }

    @Test fun independentPullRequestsRetainIndependentRefreshAttempts() {
        val rows = initial(6, totalChecks = 0)
        rows["failed-12"] = failedReview(review(12))
        val refresh = requireNotNull(next(rows, 12))
        rows[refresh.callId] = updatedPullInventory(refresh, "c".repeat(40), base)
        rows["failed-13"] = failedReview(review(13))
        val other = requireNotNull(next(rows, 11))
        assertEquals(JsonPrimitive("list"), other.arguments["action"])
        assertEquals(JsonPrimitive(true), other.arguments["verify_live"])
        assertFalse(refresh.callId == other.callId)
    }

    @Test fun aSecondReviewRaceCannotStartAnotherInventoryRefresh() {
        val rows = initial(6, totalChecks = 0)
        rows["review-13"] = receipt(review(13))
        rows["old-review-failed"] = failedReview(review(12))
        val refresh = requireNotNull(next(rows, 12))
        rows[refresh.callId] = updatedPullInventory(refresh, "c".repeat(40), base)
        val retry = requireNotNull(next(rows, 11))
        rows[retry.callId] = failedReview(retry)
        assertEquals(null, next(rows, 10))
        assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
    }

    @Test fun expiredRecoveryEvidenceCannotRestartTheInventoryRefreshWithinTheSameEpoch() {
        for (expireRefresh in listOf(false, true)) {
            val rows = initial(6, totalChecks = 0)
            rows["review-13"] = receipt(review(13))
            rows["old-review-failed"] = failedReview(review(12))
            val refresh = requireNotNull(next(rows, 12))
            rows[refresh.callId] = updatedPullInventory(refresh, "c".repeat(40), base)
            val retry = requireNotNull(next(rows, 11))
            val later = now + GitHubEvidencePolicy.MAX_AGE_MS + 1
            // Other current observations can be renewed while the original
            // recovery identity remains retained beyond its freshness window.
            rows.replaceAll { id, row ->
                if (id == "old-review-failed" || expireRefresh && id == refresh.callId) row else JsonObject(row + ("observed_at_ms" to JsonPrimitive(later)))
            }
            if (expireRefresh) {
                val currentInventory = refresh.copy(callId = "current-inventory", arguments = JsonObject(refresh.arguments - "verify_live"))
                rows[currentInventory.callId] = JsonObject(updatedPullInventory(currentInventory, "c".repeat(40), base) + ("observed_at_ms" to JsonPrimitive(later)))
                assertFalse(GitHubStatusEvidence.fresh(rows.getValue(refresh.callId), later, 0))
            }
            rows[retry.callId] = JsonObject(failedReview(retry) + ("observed_at_ms" to JsonPrimitive(later)))
            assertFalse(GitHubStatusEvidence.fresh(rows.getValue("old-review-failed"), later, 0))
            assertFalse(GitHubStatusEvidence.reviews(rows, later, 0).complete)
            assertEquals(null, GitHubStatusRequest.nextCall(tools, rows, later, 0, task, "owner/repo", 10, criteria))
        }
    }

    @Test fun retainedInventoryAttemptsPreserveTheSingleTransientReadRetry() {
        val rows = initial(6, totalChecks = 0)
        rows["review-13"] = receipt(review(13))
        rows["old-review-failed"] = failedReview(review(12))
        val refresh = requireNotNull(next(rows, 12))
        rows[refresh.callId] = failedReview(refresh, "NETWORK_ERROR")
        val later = now + GitHubEvidencePolicy.MAX_AGE_MS + 1
        rows.replaceAll { id, row ->
            if (id == "old-review-failed" || id == refresh.callId) row else JsonObject(row + ("observed_at_ms" to JsonPrimitive(later)))
        }
        rows["current-review-failed"] = JsonObject(failedReview(review(12)) + ("observed_at_ms" to JsonPrimitive(later)))
        val retry = requireNotNull(GitHubStatusRequest.nextCall(tools, rows, later, 0, task, "owner/repo", 10, criteria))
        assertEquals(refresh.arguments, retry.arguments)
        assertTrue(retry.callId.endsWith("-recovery"))
        rows[retry.callId] = JsonObject(failedReview(retry, "NETWORK_ERROR") + ("observed_at_ms" to JsonPrimitive(later)))
        assertEquals(null, GitHubStatusRequest.nextCall(tools, rows, later, 0, task, "owner/repo", 9, criteria))
        assertFalse(GitHubStatusEvidence.reviews(rows, later, 0).complete)
    }

    @Test fun reviewInventoryRefreshDoesNotReplayUnknownOutcomesOrChangeOtherScopes() {
        val rows = initial(6, totalChecks = 0)
        rows["review-13"] = receipt(review(13))
        val failed = failedReview(review(12))
        val variants = listOf(
            failedReview(review(12), "DISPATCH_OUTCOME_UNKNOWN"),
            failedReview(review(12), "HTTP_403"),
            JsonObject(failed + ("trusted" to JsonPrimitive(false))),
            JsonObject(failed + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(failed + ("epoch" to JsonPrimitive(1))),
            JsonObject(failed + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(failed + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(failed + ("tool" to JsonPrimitive("github_pr__another_connection"))),
            JsonObject(failed + ("arguments" to JsonObject(review(12).arguments + ("action" to JsonPrimitive("merge"))))),
            JsonObject(failed + ("arguments" to JsonObject(review(12).arguments + ("include_files" to JsonPrimitive(true)))))
        )
        for (other in variants) {
            val selected = next(rows + ("other" to other), 12)
            assertFalse(selected?.arguments?.get("action") == JsonPrimitive("list") && selected.arguments["verify_live"] == JsonPrimitive(true))
        }
        val pinnedAnalysis = GitHubStatusRequest.nextCall(tools, rows + ("failed" to failed), now, 0, "Review PR 12 at $head", "owner/repo", 12)
        assertFalse(pinnedAnalysis?.arguments?.get("action") == JsonPrimitive("list") && pinnedAnalysis.arguments["verify_live"] == JsonPrimitive(true))
        assertEquals(null, next(rows + ("failed" to failed), 12, criteria - GitHubStatusRequest.REVIEWS_REQUIREMENT))
    }

    @Test fun anEarlierLiveInventoryDoesNotConsumeTheOneReviewRecoveryRefresh() {
        val rows = initial(6, totalChecks = 0)
        val original = rows.entries.single { it.value["tool"] == JsonPrimitive("github_pr") }
        rows[original.key] = JsonObject(
            original.value + ("arguments" to JsonObject(original.value.getValue("arguments").jsonObject + ("verify_live" to JsonPrimitive(true))))
        )
        rows["review-13"] = receipt(review(13))
        rows["old-review-failed"] = failedReview(review(12))
        val refresh = requireNotNull(next(rows, 12))
        assertEquals(JsonPrimitive("list"), refresh.arguments["action"])
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        rows["old-review-failed"] = failedReview(review(12), "DISPATCH_OUTCOME_UNKNOWN")
        assertEquals(null, next(rows, 12))
    }

    private fun failedReview(call: ProviderEvent.ToolCall, code: String = "GITHUB_PR_HEAD_CHANGED") = JsonObject(
        receipt(call) + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive(code), "result" to JsonObject(emptyMap()))
    )

    private fun updatedPullInventory(call: ProviderEvent.ToolCall, currentHead: String, currentBase: String): JsonObject {
        val observed = receipt(call)
        val result = observed.getValue("result").jsonObject
        return JsonObject(
            observed + (
                "result" to JsonObject(
                    result + (
                        "items" to JsonArray(
                            result.getValue("items").jsonArray.map { row ->
                                if (row.jsonObject["number"] == JsonPrimitive(12)) {
                                    JsonObject(
                                        row.jsonObject + mapOf(
                                            "head" to buildJsonObject { put("sha", currentHead) },
                                            "base" to buildJsonObject { put("sha", currentBase) }
                                        )
                                    )
                                } else {
                                    row
                                }
                            }
                        )
                        )
                )
                )
        )
    }

    @Test fun reviewDiscoveryConsumesAnAdditionalCallBeforeAnyReviewCanBeVerified() {
        val rows = initial(6)
        val directory = AgentToolDefinition(
            GitHubAuthorizedCatalog.TOOL,
            "Authorized discovery fixture",
            buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "names",
                            buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                            }
                        )
                        put("action", buildJsonObject { put("type", "string") })
                        put("catalog_only", buildJsonObject { put("type", "boolean") })
                    }
                )
                put("required", JsonArray(listOf(JsonPrimitive("names"))))
                put("additionalProperties", false)
            }
        )
        val projected = tools.map { if (it.name == "github_pr") requireNotNull(GitHubActionSchema.project(it, "list")) else it } + directory
        val tooSmall = requireNotNull(GitHubStatusRequest.nextCall(projected, rows, now, 0, task, "owner/repo", 2, criteria))
        assertEquals(JsonPrimitive("checks"), tooSmall.arguments["action"])
        val discovery = requireNotNull(GitHubStatusRequest.nextCall(projected, rows, now, 0, task, "owner/repo", 3, criteria))
        assertEquals(GitHubAuthorizedCatalog.TOOL, discovery.name)
        assertEquals(JsonPrimitive("context"), discovery.arguments["action"])
        assertEquals(JsonPrimitive(true), discovery.arguments["catalog_only"])
        val coverage = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.checks(rows, head, now, 0))
        assertFalse(coverage.single { it.item == "Outstanding review decisions" }.available)
    }

    @Test fun reviewPriorityCannotAcquireAnUnavailableOrDifferentConnectionTool() {
        val rows = initial(6)
        val withoutPulls = tools.filterNot { it.name == "github_pr" }
        for (catalog in listOf(withoutPulls, withoutPulls + GitHubOperationTool.definition("github_pr", "github_pr__other_connection"))) {
            val selected = requireNotNull(GitHubStatusRequest.nextCall(catalog, rows, now, 0, task, "owner/repo", 26, criteria))
            assertEquals("github_context", selected.name)
            assertEquals(JsonPrimitive("checks"), selected.arguments["action"])
        }
    }

    @Test fun reviewCoverageRequiresFreshMatchingEvidenceFromTheAcceptedRepository() {
        val rows = initial(6, totalChecks = 0)
        for (number in listOf(12, 13)) rows[review(number).callId] = receipt(review(number))
        val good = rows.getValue("review-12")
        val validCoverage = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.checks(rows, head, now, 0))
        assertTrue(validCoverage.single { it.item == "Outstanding review decisions" }.available)
        val variants = listOf(
            JsonObject(good + ("observed_at_ms" to JsonPrimitive(now - GitHubEvidencePolicy.MAX_AGE_MS - 1))),
            JsonObject(good + ("epoch" to JsonPrimitive(1))),
            JsonObject(good + ("trusted" to JsonPrimitive(false))),
            JsonObject(good + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(good + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(good + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(
                good + (
                    "result" to buildJsonObject {
                        put(
                            "merge_health",
                            buildJsonObject {
                                put("headSha", base)
                                put("baseSha", base)
                                put("review", "APPROVED")
                            }
                        )
                    }
                    )
            )
        )
        for (invalid in variants) {
            val scoped = GitHubStatusEvidence.selected(rows + ("review-12" to invalid), "owner/repo")
            val coverage = GitHubStatusEvidence.coverage(scoped, now, 0, task, GitHubStatusEvidence.checks(scoped, head, now, 0))
            assertFalse(coverage.single { it.item == "Outstanding review decisions" }.available)
            val next = requireNotNull(next(rows + ("review-12" to invalid), 26))
            assertEquals(JsonPrimitive(12), next.arguments["pull_number"])
            assertEquals(JsonPrimitive(head), next.arguments["expected_head_sha"])
        }
    }

    @Test fun successfulContextWithAMovedPairRetiresTheEarlierDecisionAndRefreshesOnlyCurrentMembership() {
        for (field in listOf("head", "base")) {
            val rows = initial(6, totalChecks = 0)
            for (number in listOf(12, 13)) rows[review(number).callId] = receipt(review(number))
            val earlier = rows.getValue("review-12")
            val changed = "c".repeat(40)
            val metadata = buildJsonObject {
                put("number", 12)
                put(field, buildJsonObject { put("sha", changed) })
            }
            val result = JsonObject(earlier.getValue("result").jsonObject + ("pull_request" to metadata))
            rows["movement"] = JsonObject(earlier + ("result" to result))
            val inventory = GitHubStatusEvidence.reviews(rows, now, 0)
            assertFalse(inventory.complete)
            assertFalse("review-12" in inventory.receiptIds)
            assertEquals(12, inventory.pending.single().number)
            val refresh = requireNotNull(next(rows, 10))
            assertEquals(JsonPrimitive("list"), refresh.arguments["action"])
            assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
            rows[refresh.callId] = updatedPullInventory(refresh, if (field == "head") changed else head, if (field == "base") changed else base)
            val retry = requireNotNull(next(rows, 9))
            assertEquals(JsonPrimitive(12), retry.arguments["pull_number"])
            assertEquals(JsonPrimitive(changed), retry.arguments["expected_${field}_sha"])
            assertTrue("movement" in rows)
        }
    }

    @Test fun reviewInventoryCannotJoinAnotherTraversalOrAuthority() {
        fun page(number: Int, generation: String) = JsonObject(
            pullPage(number, number + 11, number == 1) +
                ("execution" to buildJsonObject { put("pagination_generation", buildJsonObject { put("id", generation) }) })
        )
        val rows = linkedMapOf("one" to page(1, "a"), "two" to page(2, "a"), "r12" to receipt(review(12)), "r13" to receipt(review(13)))
        assertTrue(GitHubStatusEvidence.reviews(rows, now, 0).complete)
        val other = JsonObject(rows.getValue("r12") + ("binding" to JsonPrimitive("another-task")))
        assertFalse(GitHubStatusEvidence.reviews(rows + ("r12" to other), now, 0).complete)
        val refreshed = GitHubStatusEvidence.reviews(rows + ("replacement" to page(2, "b")), now, 0)
        assertFalse(refreshed.complete)
        assertEquals(null, refreshed.minimumRemainingReads)
        assertFalse("two" in refreshed.receiptIds)
    }

    @Test fun malformedPullRevisionsCannotSatisfyTheReviewObligation() {
        val rows = initial(6, totalChecks = 0)
        val pull = rows.entries.single { it.value["tool"] == JsonPrimitive("github_pr") }
        val source = pull.value.getValue("result").jsonObject
        val invalid = source.getValue("items").jsonArray.map { raw -> JsonObject(raw.jsonObject + ("head" to buildJsonObject { put("sha", "not-a-revision") })) }
        rows[pull.key] = JsonObject(pull.value + ("result" to JsonObject(source + ("items" to JsonArray(invalid)))))
        for (number in listOf(12, 13)) {
            rows["review-$number"] = JsonObject(
                receipt(review(number)) + (
                    "result" to buildJsonObject {
                        put(
                            "merge_health",
                            buildJsonObject {
                                put("headSha", "not-a-revision")
                                put("baseSha", base)
                                put("review", "APPROVED")
                            }
                        )
                    }
                    )
            )
        }
        val coverage = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.checks(rows, head, now, 0))
        assertFalse(coverage.single { it.item == "Outstanding review decisions" }.available)
        val refresh = requireNotNull(next(rows, 26))
        assertEquals(JsonPrimitive("list"), refresh.arguments["action"])
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        rows["failed-live-refresh"] = JsonObject(pull.value + mapOf("arguments" to refresh.arguments, "result" to JsonObject(source + ("items" to JsonArray(invalid)))))
        assertEquals(null, next(rows, 25))
    }

    @Test fun aRefreshedMiddlePullPageCannotBorrowAnEarlierTerminalPage() {
        val rows = initial(6, totalChecks = 0)
        val original = rows.entries.single { it.value["tool"] == JsonPrimitive("github_pr") }
        rows.remove(original.key)
        for (page in 1..3) rows["pull-page-$page"] = pullPage(page, page + 11, page < 3)
        for (number in 12..15) rows["review-$number"] = receipt(review(number))
        fun reviewed() = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.checks(rows, head, now, 0)).single { it.item == "Outstanding review decisions" }.available
        assertTrue(reviewed())
        rows["refreshed-middle"] = pullPage(2, 15, true)
        assertFalse(reviewed())
        assertEquals(setOf("pull-page-1", "refreshed-middle"), GitHubStatusEvidence.openPullPages(rows, now, 0).keys)
        rows["fresh-terminal"] = pullPage(3, 14, false)
        assertTrue(reviewed())
    }

    @Test fun explicitlyIncompleteTerminalPullPagesCannotEstablishAFiniteReviewScope() {
        val rows = initial(6)
        val pull = rows.entries.single { it.value["tool"] == JsonPrimitive("github_pr") }
        val source = pull.value.getValue("result").jsonObject
        val flags = listOf("complete" to JsonPrimitive(false), "pagination_inconsistent" to JsonPrimitive(true), "observationTruncated" to JsonPrimitive(true))
        for (flag in flags) {
            for (result in listOf(
                JsonObject(source + flag),
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("data", source)
                    put(flag.first, flag.second)
                }
            )) {
                val incomplete = rows + (pull.key to JsonObject(pull.value + ("result" to result)))
                assertTrue(GitHubStatusEvidence.openPullPages(incomplete, now, 0).isEmpty())
                assertFalse(next(incomplete, 26)?.arguments?.get("action") == JsonPrimitive("context"))
                val reviewed = incomplete + listOf(12, 13).associate { "review-$it" to receipt(review(it)) }
                val coverage = GitHubStatusEvidence.coverage(reviewed, now, 0, task, GitHubStatusEvidence.checks(reviewed, head, now, 0))
                assertFalse(coverage.single { it.item == "Outstanding review decisions" }.available)
            }
        }
    }

    @Test fun anInvalidMiddleRefreshRetiresItsOldPageAndSuffixBeforeRejection() {
        val original = initial(6, totalChecks = 0)
        original.entries.removeAll { it.value["tool"] == JsonPrimitive("github_pr") }
        for (page in 1..3) original["pull-page-$page"] = pullPage(page, page + 11, page < 3)
        for (number in 12..14) original["review-$number"] = receipt(review(number))
        val middle = original.getValue("pull-page-2")
        val source = middle.getValue("result").jsonObject
        val variants = listOf(
            JsonObject(source + ("complete" to JsonPrimitive(false))),
            JsonObject(source + ("pagination_inconsistent" to JsonPrimitive(true))),
            JsonObject(source + ("observationTruncated" to JsonPrimitive(true))),
            buildJsonObject {
                put("schema", "github.operation.v1")
                put("data", source)
                put("observationTruncated", true)
            },
            buildJsonObject { put("observationTruncated", true) },
            JsonObject(source + ("returned" to JsonPrimitive(2))),
            JsonObject(source + ("items" to JsonArray(listOf(JsonPrimitive("not a PR"))))),
            JsonNull
        )
        fun reviewed(rows: Map<String, JsonObject>) = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.checks(rows, head, now, 0)).single { it.item == "Outstanding review decisions" }.available
        assertTrue(reviewed(original))
        for (invalid in variants) {
            val rows = LinkedHashMap(original)
            rows["invalid-refresh"] = JsonObject(middle + ("result" to invalid))
            assertEquals(setOf("pull-page-1"), GitHubStatusEvidence.openPullPages(rows, now, 0).keys)
            assertFalse(reviewed(rows))
            rows["fresh-terminal"] = pullPage(3, 14, false)
            assertFalse(reviewed(rows))
            rows["fresh-middle"] = pullPage(2, 13, true)
            assertFalse(reviewed(rows))
            rows["new-terminal"] = pullPage(3, 14, false)
            assertTrue(reviewed(rows))
        }
    }

    private fun emptyPullReceipt(arguments: JsonObject): JsonObject = JsonObject(
        receipt(ProviderEvent.ToolCall("pull-inventory", "github_pr", arguments)) + (
            "result" to buildJsonObject {
                put("items", JsonArray(emptyList()))
                put("page", 1)
                put("per_page", 100)
                put("has_more", false)
            }
            )
    )

    private fun openPullArguments() = buildJsonObject {
        put("action", "list")
        put("state", "open")
        put("page", 1)
        put("per_page", 100)
    }

    @Test fun filteredEmptyPullListsCannotProveRepositoryWideAbsenceOrReviewCompletion() {
        for (filter in listOf("head", "base")) {
            val rows = initial(2, totalChecks = 0)
            rows["filtered"] = emptyPullReceipt(JsonObject(openPullArguments() + (filter to JsonPrimitive("other-branch"))))
            assertTrue(GitHubStatusEvidence.openPullPages(rows, now, 0).isEmpty())
            assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
            val coverage = GitHubStatusEvidence.coverage(rows, now, 0, task, GitHubStatusEvidence.checks(rows, head, now, 0))
            assertFalse(coverage.single { it.item == "Open pull requests (draft/ready)" }.available)
            assertFalse(coverage.single { it.item == "Outstanding review decisions" }.available)
        }
    }

    @Test fun filteredPriorReadsCannotSuppressTheRequiredUnfilteredFirstPage() {
        for (filter in listOf("head", "base")) {
            val rows = initial(2, totalChecks = 0)
            rows["filtered"] = emptyPullReceipt(JsonObject(openPullArguments() + (filter to JsonPrimitive("other-branch"))))
            val call = requireNotNull(next(rows, 30))
            assertEquals("github_pr", call.name)
            assertEquals(JsonPrimitive("list"), call.arguments["action"])
            assertEquals(JsonPrimitive("open"), call.arguments["state"])
            assertEquals(JsonPrimitive(1), call.arguments["page"])
            assertFalse("head" in call.arguments || "base" in call.arguments)
        }
    }

    @Test fun anUnrelatedFilteredRefreshCannotRetireTheCanonicalInventory() {
        val rows = initial(2, totalChecks = 0)
        rows["open"] = emptyPullReceipt(openPullArguments())
        val filtered = pullPage(1, 12, true)
        rows["filtered"] = JsonObject(filtered + ("arguments" to JsonObject(filtered.getValue("arguments").jsonObject + ("base" to JsonPrimitive("other-branch")))))
        assertEquals(setOf("open"), GitHubStatusEvidence.openPullPages(rows, now, 0).keys)
        assertTrue(GitHubStatusEvidence.reviews(rows, now, 0).complete)
    }

    @Test fun pagesFromDifferentPullOrderingCannotComposeACompleteReviewInventory() {
        for (change in listOf("sort" to JsonPrimitive("updated"), "direction" to JsonPrimitive("asc"))) {
            val rows = linkedMapOf("first" to pullPage(1, 12, true))
            val second = pullPage(2, 13, false)
            rows["other-order"] = JsonObject(second + ("arguments" to JsonObject(second.getValue("arguments").jsonObject + change)))
            for (number in listOf(12, 13)) rows["review-$number"] = receipt(review(number))
            assertEquals(setOf("first"), GitHubStatusEvidence.openPullPages(rows, now, 0).keys)
            assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
        }
    }

    @Test fun differentlyOrderedEmptyListsCannotSuppressCanonicalStatusReads() {
        for (change in listOf(
            "sort" to JsonPrimitive("updated"),
            "sort" to JsonPrimitive("popularity"),
            "sort" to JsonPrimitive("long-running"),
            "direction" to JsonPrimitive("asc")
        )) {
            val rows = initial(2, totalChecks = 0)
            rows["other-order"] = emptyPullReceipt(JsonObject(openPullArguments() + change))
            assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
            val call = requireNotNull(next(rows, 30))
            assertEquals("github_pr", call.name)
            assertEquals(JsonPrimitive("list"), call.arguments["action"])
        }
    }

    @Test fun absentOrNonOpenStateCannotStandInForTheExplicitOpenQuery() {
        // The native PR query defaults to all when state is absent.
        for (state in listOf(null, JsonPrimitive("all"), JsonPrimitive("closed"), JsonPrimitive(true))) {
            val arguments = JsonObject(openPullArguments() - "state" + if (state == null) emptyMap() else mapOf("state" to state))
            val rows = initial(2, totalChecks = 0)
            rows["other-state"] = emptyPullReceipt(arguments)
            assertFalse(GitHubStatusEvidence.reviews(rows, now, 0).complete)
            val call = requireNotNull(next(rows, 30))
            assertEquals("github_pr", call.name)
            assertEquals(JsonPrimitive("open"), call.arguments["state"])
        }
    }

    @Test fun explicitCanonicalDefaultsReuseTheExistingCompleteOpenQuery() {
        val rows = initial(2, totalChecks = 0)
        rows["open"] = emptyPullReceipt(JsonObject(openPullArguments() + mapOf("sort" to JsonPrimitive("created"), "direction" to JsonPrimitive("desc"))))
        assertTrue(GitHubStatusEvidence.reviews(rows, now, 0).complete)
        val call = requireNotNull(next(rows, 30))
        assertEquals("github_context", call.name)
        assertEquals(JsonPrimitive("commits"), call.arguments["action"])
    }

    @Test fun explicitAndOmittedCanonicalOrderingComposeCompatiblePages() {
        val first = pullPage(1, 12, true)
        val rows = linkedMapOf(
            "first" to JsonObject(first + ("arguments" to JsonObject(first.getValue("arguments").jsonObject + mapOf("sort" to JsonPrimitive("created"), "direction" to JsonPrimitive("desc"))))),
            "last" to pullPage(2, 13, false)
        )
        for (number in listOf(12, 13)) rows["review-$number"] = receipt(review(number))
        assertEquals(setOf("first", "last"), GitHubStatusEvidence.openPullPages(rows, now, 0).keys)
        assertTrue(GitHubStatusEvidence.reviews(rows, now, 0).complete)
    }
}
