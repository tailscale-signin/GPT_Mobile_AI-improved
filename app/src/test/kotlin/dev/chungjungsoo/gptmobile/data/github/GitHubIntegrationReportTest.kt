package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationReportTest {
    private val task = "Test all authorized GitHub integration tools and exercise permitted writes with verified cleanup."
    private val sha = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun tool(name: String, vararg actions: String) = AgentToolDefinition(
        name,
        name,
        json("""{"properties":{"action":{"enum":${JsonArray(actions.map(::JsonPrimitive))}}}}""")
    )
    private val tools = listOf(
        tool("github_context", "status", "resolve", "branches", "commits", "checks", "branch_dependencies"),
        tool("github_commit", "branch", "commit", "delete_branch"),
        tool("github_ci", "workflows", "runs", "run", "jobs", "job", "logs", "failure"),
        tool("github_issue", "list", "get", "create", "comment"),
        tool("github_pr", "list", "get", "files", "create", "merge")
    )
    private fun receipt(id: String, tool: String, arguments: JsonObject, result: JsonObject, success: Boolean = true) = buildJsonObject {
        put("receipt_id", id)
        put("call_id", id)
        put("binding", "accepted-task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", success)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", 1000)
        put("api_version", "2026-03-10")
        put("tool_schema_sha256", "d".repeat(64))
        put(GitHubPolicyReadRecovery.AUTHORITY, "e".repeat(64))
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
        if (!success) put("error_code", "GITHUB_NOT_FOUND_OR_HIDDEN")
    }
    private fun source() = receipt("source", "github_context", json("""{"action":"status"}"""), json("""{"branch":"main","commit_sha":"$sha","repository":{"default_branch":"main"}}"""))

    private fun catalog(definitions: List<AgentToolDefinition>) = receipt(
        "catalog",
        GitHubAuthorizedCatalog.TOOL,
        json("{}"),
        buildJsonObject {
            put("inventory_version", "version-1")
            put("authorized_tool_count", definitions.size)
            put("inventory_offset", 0)
            put("returned", definitions.size)
            put("has_more", false)
            put(
                "authorized_inventory",
                JsonArray(
                    definitions.map { definition ->
                        buildJsonObject {
                            put("name", definition.name)
                            put("schema_fingerprint", GitHubEvidenceBook.digest(definition.contractSchema.toString()))
                        }
                    }
                )
            )
        }
    )

    @Test fun verifiedCatalogCanFitAnIndependentReadWithOnlyOneCallLeft() {
        val request = "Test all GitHub tools\n" + GitHubIntegrationTestMode.READ_ONLY.marker + "\n" + GitHubChecklistScope.BOUNDED_SCOPE
        val context = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context")
        val available = listOf(context)
        val records = mapOf("source" to source(), "catalog" to catalog(available))
        val before = records.toString()
        fun focus(
            current: List<AgentToolDefinition> = available,
            receipts: Map<String, JsonObject> = records,
            reserve: Int = 0,
            scope: String = request
        ) = GitHubTestChecklist.focusRead(scope, available, current, receipts, 1, reserve, 1000)
        val read = requireNotNull(focus())
        assertEquals(context.name, read.name)
        val action = (read.arguments.getValue("action") as JsonPrimitive).content
        val catalog = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(available, request, githubMode = true, contextCeilingTokens = 5632)
        val projected = requireNotNull(catalog.admitRecoveryAction(context, action))
        val plan = GitHubTestChecklist.schedule(request, available, listOf(projected), records, 1)
        assertEquals(read.name, plan.next?.name)
        assertEquals(read.arguments, plan.next?.arguments)
        assertEquals(before, records.toString())
        assertEquals(null, focus(reserve = 1))
        assertEquals(null, focus(receipts = records - "catalog"))
        assertEquals(null, focus(current = emptyList()))
        assertEquals(null, focus(current = listOf(context, context)))
        assertEquals(null, focus(current = listOf(tool("github_context", "status", "branches"))))
        assertEquals(null, focus(scope = task))
    }

    @Test fun schemaFittingAndSchedulingKeepReadingWhilePagesAndUntestedActionsArePending() = kotlinx.coroutines.test.runTest {
        val request = "Test all GitHub tools\n" + GitHubIntegrationTestMode.READ_ONLY.marker + "\n" + GitHubChecklistScope.BOUNDED_SCOPE
        val native = listOf("github_context", "github_ci", "github_issue", "github_pr", "github_release").map { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition(it) }
        val records = linkedMapOf("source" to source(), "catalog" to catalog(native))
        // The shortened release list is wanted again for its tag names, while a remote page and
        // many untested actions wait. Only one operation schema fits beside discovery in a round.
        records["releases"] = receipt(
            "releases",
            "github_release",
            json("""{"action":"list","verify_live":true,"per_page":10}"""),
            json("""{"observationTruncated":true,"excerpt":{"items":[{"id":1,"tag_name":"v1"}]}}""")
        )
        fun branches(page: Int) = json("""{"action":"branches","page":$page}""")
        records["branches"] = receipt(
            "branches",
            "github_context",
            branches(1),
            buildJsonObject {
                put("items", JsonArray(emptyList()))
                put("page", 1)
                put("has_more", true)
                put(
                    "continuation_call",
                    buildJsonObject {
                        put("tool", "github_context")
                        put("arguments", branches(2))
                    }
                )
            }
        )
        // Every other first inventory is complete, which is when the recorded run stopped reading.
        val complete = json("""{"items":[],"page":1,"has_more":false}""")
        for ((tool, arguments) in listOf(
            "github_pr" to """{"action":"list","verify_live":true,"per_page":10,"state":"all"}""",
            "github_context" to """{"action":"checks","verify_live":true,"per_page":10,"commit_sha":"$sha"}""",
            "github_context" to """{"action":"commits","verify_live":true,"per_page":10,"commit_sha":"$sha"}""",
            "github_issue" to """{"action":"list","verify_live":true,"per_page":10,"state":"all"}""",
            "github_release" to """{"action":"tags","verify_live":true,"per_page":10}""",
            "github_ci" to """{"action":"workflows","verify_live":true,"per_page":10}""",
            "github_ci" to """{"action":"runs","verify_live":true,"per_page":10,"commit_sha":"$sha"}"""
        )) {
            val id = "initial-${records.size}"
            records[id] = receipt(id, tool, json(arguments), complete)
        }
        val directory = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(native, request, githubMode = true, contextCeilingTokens = 5632)
        val authorized = native + directory.definition
        val executed = mutableSetOf<Pair<String, JsonObject>>()
        var discoveries = 0
        repeat(12) { round ->
            val fitted = requireNotNull(GitHubTestChecklist.focusRead(request, authorized, native, records, null, 0, 2000)) { "round $round found no read" }
            val action = (fitted.arguments.getValue("action") as JsonPrimitive).content
            val projected = requireNotNull(directory.admitRecoveryAction(native.single { it.name == fitted.name }, action))
            val next = requireNotNull(GitHubTestChecklist.schedule(request, authorized, listOf(projected, directory.definition), records, nowMillis = 2000).next)
            if (next.name == directory.definition.name) {
                // One lookup may precede a read. A second one means the fitted schema and the
                // scheduled action keep replacing each other without a repository request.
                assertTrue("round $round repeated discovery instead of reading", ++discoveries == 1)
                val found = directory.execute(next.callId, next.arguments)
                assertFalse(found.isError)
                records["lookup-$round"] = receipt("lookup-$round", next.name, next.arguments, (found.content as dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json).value.jsonObject)
            } else {
                discoveries = 0
                assertTrue("round $round repeated ${next.arguments}", executed.add(next.name to next.arguments))
                records["read-$round"] = receipt("read-$round", next.name, next.arguments, complete)
            }
        }
        assertTrue(executed.toString(), executed.size >= 6)
        assertTrue(executed.map { it.first }.distinct().size > 1)
    }

    @Test fun reportLeadsWithReadableStatusAndSeparateModeCoverage() {
        val request = "Test all GitHub integration tools read only.\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val records = mapOf("source" to source())
        val rendered = GitHubIntegrationReport.render(request, records, tools, 200, concise = true)
        assertTrue(rendered.startsWith("### Integration status"))
        assertTrue(rendered.contains("Coverage by test mode"))
        assertTrue(rendered.contains("Passed / requested | Executed | Excluded"))
        assertTrue(rendered.contains("Read access observed"))
        assertFalse(rendered.contains("no authorization failures observed"))
        assertTrue(rendered.contains("No attempt observed"))
        assertFalse(rendered.contains("0 unauthorized"))
    }

    @Test fun staleModeCountsAndFailedTotalsCannotContradictTheOperationRows() {
        val request = "Test all GitHub tools read only."
        val records = mapOf("source" to source())
        val checkpoint = GitHubTestChecklist.checkpoint(request, records, tools, 200)
        val report = checkpoint.getValue("conformance_report").jsonObject
        val wrong = JsonPrimitive(999)
        for ((field, value) in mapOf(
            "mode_counts" to JsonArray(emptyList()),
            "requested_counts" to JsonObject(report.getValue("requested_counts").jsonObject + ("FAILED" to wrong)),
            "verification_summary" to JsonObject(report.getValue("verification_summary").jsonObject + ("failed" to wrong))
        )) {
            val changed = JsonObject(checkpoint + ("conformance_report" to JsonObject(report + (field to value))))
            for (compact in listOf(false, true)) {
                val rendered = GitHubIntegrationReport.render(request, records, tools, 200, checkpoint = changed, concise = compact)
                assertFalse(rendered.contains("Authoritative suite result"))
                assertFalse(rendered.contains("999 failed"))
                assertTrue(rendered.contains("required API capabilities verified"))
            }
        }
    }

    @Test fun detailedReportShowsIndependentHealthAndPrerequisiteResults() {
        val request = "Test all GitHub integration tools read only.\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val rendered = GitHubIntegrationReport.render(request, mapOf("source" to source()), tools, 200)
        assertTrue(rendered.contains("Health by capability domain"))
        assertTrue(rendered.contains("Ci execution"))
        assertTrue(rendered.contains("Gateway source map"))
        assertTrue(rendered.contains("Not run: missing prerequisites"))
        assertTrue(rendered.contains("Intentionally excluded"))
        assertTrue(rendered.contains("NOT_AUTHORIZED requires an explicit denial"))
        assertTrue(rendered.contains("Overall integration health: Not measured"))
    }

    /** The recorded report said "0 excluded" beside 79 excluded checks, and "Calls used: not recorded" beside 85 receipts. */
    @Test fun theReportCountsItsExclusionsAndCallsOnce() {
        val request = "Test all GitHub integration tools read only.\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val records = mapOf("source" to source())
        val rendered = GitHubIntegrationReport.render(request, records, tools, 200)
        val excluded = requireNotNull(Regex("(\\d+) excluded\\.\n").find(rendered)).groupValues[1]
        assertTrue(rendered, excluded.toInt() > 0)
        assertTrue(rendered, "| Intentionally excluded | $excluded |" in rendered)
        assertTrue(rendered, Regex("Authoritative suite result.*, $excluded excluded,").containsMatchIn(rendered))
        val unlimited = json("""{"effective_call_limit":${Int.MAX_VALUE},"limit_source":"AUTHORIZED_RUN_CONTRACT","verification_reserve":0}""")
        for (compact in listOf(false, true)) {
            val open = GitHubIntegrationReport.render(request, records, tools, stageBudget = unlimited, concise = compact)
            assertTrue(open, "Effective tool-call limit: none (AUTHORIZED_RUN_CONTRACT). Calls used: 1 saved receipts. Budget remaining: not limited; verification reserve: 0." in open)
            assertFalse(open, Int.MAX_VALUE.toString() in open)
        }
        val counted = GitHubIntegrationReport.render(request, records, tools, stageBudget = JsonObject(unlimited + ("observed_used_calls" to JsonPrimitive(7))))
        assertTrue(counted, "Calls used: 7. " in counted)
    }

    @Test fun failingChecksOfTheRepositoryStandBesideAPassedToolTest() {
        val request = "Test all GitHub integration tools read only.\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        fun checks(id: String, conclusion: String) = receipt(
            id,
            "github_context",
            json("""{"action":"checks","commit_sha":"$sha"}"""),
            json("""{"check_details":{"check_runs":[{"id":19,"name":"Gateway | matrix","head_sha":"$sha","status":"completed","conclusion":$conclusion},{"id":20,"name":"lint","head_sha":"$sha","status":"completed","conclusion":"success"}]}}""")
        )
        val cause = receipt("cause", "github_ci", json("""{"action":"failure","job_id":19}"""), json("""{"job_id":19,"diagnosis":[{"source":"JOB_LOG","step_output":["header","missing <Darwin> 3.12"]}]}"""))
        val failed = linkedMapOf("source" to source(), "running" to checks("running", "null"), "failed" to checks("failed", "\"failure\""), "cause" to cause)
        val found = GitHubObservedCheckFailures.from(failed.values).single()
        assertEquals(GitHubObservedCheckFailures.Failure("Gateway | matrix", "failure", sha, "missing <Darwin> 3.12"), found)
        for (compact in listOf(false, true)) {
            val rendered = GitHubIntegrationReport.render(request, failed, tools, 200, concise = compact)
            assertTrue(rendered, "### Failing checks in the repository" in rendered)
            assertTrue(rendered, "| Gateway \\| matrix | failure | ${sha.take(12)} | missing  Darwin  3.12 |" in rendered)
            assertFalse(rendered, "| lint |" in rendered)
        }
        // A rerun that passed, a refused read and an untrusted receipt add nothing.
        assertEquals(emptyList<Any>(), GitHubObservedCheckFailures.from(failed.values + checks("rerun", "\"success\"")))
        for (field in listOf("trusted", "success", "verification_eligible")) {
            assertEquals(field, emptyList<Any>(), GitHubObservedCheckFailures.from(listOf(JsonObject(checks("failed", "\"failure\"") + (field to JsonPrimitive(false))))))
        }
        assertFalse("Failing checks" in GitHubIntegrationReport.render(request, mapOf("source" to source()), tools, 200))
    }

    /** The step stands in both forms of the report and changes neither the outcome nor a count. */
    @Test fun aStepForTheOwnerDoesNotChangeTheResult() {
        val request = "Test all GitHub integration tools read only.\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val access = JsonObject(source() + ("execution" to json("""{"api_observations":[{"permission_observation":{"token_scopes_state":"REPORTED","oauth_scopes":"repo, delete_repo"}}]}""")))
        for (compact in listOf(false, true)) {
            val before = GitHubIntegrationReport.render(request, mapOf("source" to source()), tools, 200, concise = compact)
            val after = GitHubIntegrationReport.render(request, mapOf("source" to access), tools, 200, concise = compact)
            assertFalse(before, "Limit the GitHub sign-in" in before)
            assertTrue(after, "### Steps only you can take\n\n- **Limit the GitHub sign-in.** GitHub reports that this sign-in can also delete repositories." in after)
            fun outcome(report: String) = report.lineSequence().first { it.startsWith("**Task outcome") }
            assertEquals(outcome(before), outcome(after))
        }
    }

    @Test fun thePhoneMapIsNotReportedAsAGateway() {
        val request = "Test all GitHub integration tools read only.\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        fun map(source: String): JsonObject {
            val answer = receipt("map", "repository_graph", json("""{"action":"status"}"""), json("""{"status":"INDEXED"}"""))
            return JsonObject(answer + ("execution" to json("""{"schema":"gptmobile.repository-graph.v1","phase":"COMPLETED","call_id":"map","action":"status","map_source":"$source","source_head_sha":"$sha","repository_scope":"owner/repo"}""")))
        }
        val available = tools + tool("repository_graph", "status", "index")
        for ((source, label, name) in listOf(Triple("phone", "Repository map on this phone", "PHONE_REPOSITORY_MAP"), Triple("gateway", "Gateway source map", "APP_GATEWAY"))) {
            val records = mapOf("source" to source(), "map" to map(source))
            val classes = GitHubIntegrationAcceptance.evidenceClasses(records)
            assertEquals(source, JsonPrimitive(1), classes.getValue(name).jsonObject["count"])
            assertEquals(source, 1, listOf("PHONE_REPOSITORY_MAP", "APP_GATEWAY").sumOf { classes.getValue(it).jsonObject.getValue("count").toString().toInt() })
            assertTrue(source, "| $label |" in GitHubIntegrationReport.render(request, records, available, 200))
        }
    }

    @Test fun successfulReadWithoutImmutableExecutionMetadataCannotCompleteTheSuite() {
        val request = "Test all GitHub integration tools read only."
        val available = listOf(tool("github_context", "status"))
        val legacy = JsonObject(source() - setOf("observed_at_ms", "api_version", "tool_schema_sha256", GitHubPolicyReadRecovery.AUTHORITY))
        val records = mapOf("source" to legacy)
        val (_, verdict) = GitHubEvidencePolicy.testing(records, 2000, 0, request, available, 200)
        val checklist = verdict.getValue("test_checklist").jsonObject
        val conformance = checklist.getValue("conformance_report").jsonObject
        assertEquals(JsonPrimitive(1), conformance.getValue("counts").jsonObject["INCONCLUSIVE"])
        assertEquals(JsonPrimitive(false), verdict["completion_verified"])
        assertEquals(JsonPrimitive("CAPABILITY_CONFORMANCE_INCOMPLETE"), GitHubIntegrationReport.stopReason(request, records, available, 200, checklist)["code"])
    }

    @Test fun finalReportCannotPromoteMissingOrAmbiguousConformanceEvidence() {
        val request = "Test all authorized GitHub integration tools read only."
        val available = listOf(tool("github_context", "status"))
        val records = mapOf("source" to source(), "catalog" to catalog(available))
        val withoutCatalog = GitHubTestChecklist.checkpoint(request, records - "catalog", available, 200)
        assertFalse(GitHubTestChecklist.conformanceComplete(withoutCatalog, GitHubEvidenceBook.digest(request)))
        val checkpoint = GitHubTestChecklist.checkpoint(request, records, available, 200)
        val report = checkpoint.getValue("conformance_report").jsonObject
        val proof = (report.getValue("per_operation_results") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive(true), report["completion_verified"])
        assertTrue(GitHubTestChecklist.conformanceComplete(checkpoint, GitHubEvidenceBook.digest(request)))

        fun withRows(vararg rows: JsonObject) = JsonObject(
            checkpoint + ("conformance_report" to JsonObject(report + ("per_operation_results" to JsonArray(rows.toList()))))
        )

        val foreignDigest = JsonPrimitive("b".repeat(64))
        val invalid = listOf(
            JsonObject(checkpoint - "conformance_report"),
            withRows(),
            withRows(proof, proof),
            withRows(JsonObject(proof - "terminal")),
            withRows(JsonObject(proof + ("execution_observed" to JsonPrimitive(false)))),
            withRows(JsonObject(proof + ("qualifying_receipt_ids" to JsonArray(listOf(JsonPrimitive("foreign")))))),
            JsonObject(checkpoint + ("conformance_report" to JsonObject(report - "revision_state"))),
            JsonObject(checkpoint + ("conformance_report" to JsonObject(report + ("revision_state" to json("""{"state":"INVALIDATED","qualification_eligible":false}"""))))),
            JsonObject(checkpoint + mapOf("request_digest" to foreignDigest, "acceptance_ledger" to JsonObject(checkpoint.getValue("acceptance_ledger").jsonObject + ("request_digest" to foreignDigest))))
        )
        for (entry in invalid) {
            assertFalse(GitHubTestChecklist.conformanceComplete(entry, GitHubEvidenceBook.digest(request)))
            assertFalse(GitHubIntegrationReport.stopReason(request, records, available, 200, entry)["code"] == JsonPrimitive("ACCEPTANCE_COMPLETE"))
            for (concise in listOf(false, true)) {
                val rendered = GitHubIntegrationReport.render(request, records, available, 200, checkpoint = entry, concise = concise)
                assertTrue(rendered, rendered.contains("0/1 required API capabilities verified"))
                assertTrue(rendered, rendered.contains("Cached aggregate claims are not used"))
                assertFalse(rendered, rendered.contains("Task outcome: acceptance verified"))
                assertFalse(rendered, rendered.contains("**Verified:** 1"))
            }
        }
    }

    @Test fun branchMovementStopsBothPrimaryAndIndependentScheduledAcquisition() {
        val request = "Test all GitHub integration tools read only."
        val available = listOf(tool("github_context", "status", "branches", "resolve"))
        val changed = receipt("changed", "github_context", json("""{"action":"status"}"""), json("""{"branch":"main","commit_sha":"${"b".repeat(40)}"}"""))
        val records = linkedMapOf("source" to source(), "changed" to changed)
        assertEquals(null, GitHubTestChecklist.nextCall(request, available, records, 200))
        assertEquals(null, GitHubTestChecklist.schedule(request, available, available, records, 200).next)
        val checklist = GitHubTestChecklist.checkpoint(request, records, available, 200)
        assertEquals(JsonPrimitive("REVISION_CONTEXT_INVALIDATED"), GitHubIntegrationReport.stopReason(request, records, available, 200, checklist)["code"])
        assertEquals(JsonPrimitive("REVISION_INVALIDATED"), checklist.getValue("preparation").jsonObject["status"])
        assertEquals(JsonPrimitive(false), checklist.getValue("conformance_report").jsonObject["completion_verified"])
    }

    @Test fun missingExecutionContextDiscoversAuthorizedStatusBeforeOtherCapabilities() {
        val status = tool("github_context", "status", "branches")
        val discovery = AgentToolDefinition("discover_available_tools", "Discover", json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}}},"additionalProperties":false}"""))
        val request = "Test all GitHub integration tools read only."
        val hidden = GitHubTestChecklist.schedule(request, listOf(status, discovery), listOf(discovery), emptyMap(), 200)
        assertEquals(discovery.name, hidden.next?.name)
        assertEquals(json("""{"names":["github_context"]}"""), hidden.next?.arguments)
        val admitted = GitHubTestChecklist.nextCall(request, listOf(status, discovery), emptyMap(), 200)
        assertEquals("github_context", admitted?.name)
        assertEquals(JsonPrimitive("status"), admitted?.arguments?.get("action"))
    }

    @Test fun fullSuiteKeepsWorkflowMutationsRequiredWhenFixtureRunsAreMissing() {
        val available = listOf(tool("github_context", "status"), tool("github_ci", "dispatch", "rerun", "cancel"))
        val records = mapOf("source" to source())
        val checkpoint = GitHubTestChecklist.checkpoint(task, records, available, 200)
        val operations = checkpoint.getValue("conformance_report").jsonObject.getValue("per_operation_results").let { it as JsonArray }.filterIsInstance<JsonObject>().filter { it.text("operation").startsWith("github_ci:") }
        assertEquals(3, operations.size)
        assertTrue(operations.all { it["required"] == JsonPrimitive(true) && it["status"] == JsonPrimitive("BLOCKED_PREREQUISITE") })
        assertFalse(GitHubTestChecklist.capabilitiesComplete(task, records, available))
    }

    @Test fun terminalTimeWindowUsesLatestPageAndLeavesFixtureApprovalWithItsCriterion() {
        val records = mapOf("source" to source())
        val base = GitHubTestChecklist.checkpoint(task, records, tools, 128)
        val stopBudget = JsonObject((base.getValue("stage_budget") as JsonObject) + ("stop_reason" to JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")))
        val page = json("""{"next_call":{"tool":"github_ci","arguments":{"action":"runs","page":117,"per_page":100}}}""")
        val end = JsonObject(base + mapOf("stage_budget" to stopBudget, "pagination_resume" to page))
        val reason = GitHubIntegrationReport.stopReason(task, records, tools, 128, end)
        assertEquals(JsonPrimitive("AUTHORIZE_NEW_TIME_WINDOW"), reason["recovery_action"])
        val report = GitHubIntegrationReport.render(task, records, tools, 128, checkpoint = end)
        val next = report.lines().single { it.startsWith("**Next action**") }
        assertTrue(next.contains(GitHubExecutionLimits.RENEWAL_EXAMPLE))
        assertTrue(next.contains("page 117"))
        assertFalse(next.contains("fixture", ignoreCase = true))
        assertFalse(report.contains("INVENTORY_CONTINUATION_BLOCKED"))
    }

    @Test fun firstInventoryTotalEstimatesMinimumRemainingCallsUnderOriginalLimit() {
        val args = json("""{"action":"runs","per_page":100,"page":1}""")
        val result = json("""{"total_count":40000,"page":1,"per_page":100,"has_more":true,"workflow_runs":[{"id":14}]}""")
        val records = mapOf("page1" to receipt("page1", "github_ci", args, result))
        val row = GitHubTestChecklist.inventoryCoverage(records, 255).single().jsonObject
        assertEquals(JsonPrimitive(400L), row["minimum_pages"])
        assertEquals(JsonPrimitive(399L), row["minimum_remaining_page_calls"])
        assertEquals(JsonPrimitive(false), row["fits_remaining_call_budget"])
    }

    @Test fun everyUnresolvedCapabilityAppearsInThePrerequisiteLedgerBeyondThePreview() {
        val receipts = mapOf("source" to source())
        val checkpoint = GitHubTestChecklist.checkpoint(task, receipts, tools, 204)
        val unresolved = (checkpoint.getValue("capabilities") as JsonArray).filterIsInstance<JsonObject>().filter {
            it.text("status") !in setOf("PASSED", "RECOVERED", "OUT_OF_SCOPE", "NOT_REQUESTED")
        }
        assertTrue(unresolved.size > 12)
        val rendered = GitHubIntegrationReport.render(task, receipts, tools, 204)
        val ledger = rendered.substringAfter("### Before Continue: remaining prerequisites").substringBefore("### Issues and exact observations")
        assertTrue(ledger.contains("All ${unresolved.size} unresolved capability rows"))
        unresolved.forEach { row -> assertTrue("Missing prerequisite: ${row.text("id")}", ledger.contains("${row.text("id")} (${row.text("status")})")) }
        assertTrue(ledger.contains("FIXTURE_APPROVAL_STATE_UNKNOWN"))
        assertTrue(ledger.contains("Effective task-bound approval decision"))
        assertTrue(ledger.contains("OWNED_FIXTURE_REQUIRED"))
        assertTrue(ledger.contains("Authorized cleanup operation"))
        assertTrue(ledger.contains("github_ci:logs"))
        assertTrue(ledger.contains("github_ci:failure"))
        assertTrue(ledger.contains("Run at the selected repository revision"))
        assertTrue(ledger.contains("completed job for logs or a failed completed run for failure analysis"))
        assertTrue(rendered.contains("Showing 12 of ${unresolved.size} unresolved capability rows; all ${unresolved.size} are included"))
        assertEquals(checkpoint, GitHubTestChecklist.checkpoint(task, receipts, tools, 204))
        assertFalse(GitHubTestChecklist.apiComplete(task, receipts, tools))
    }

    @Test fun publishedReportAndStopReasonUseTheSameTaskBoundApprovalDecision() {
        val receipts = mapOf("source" to source())
        for ((mode, state, blocker) in listOf(
            Triple(GitHubDecisionMode.AUTO_APPROVE, "READY", "EXECUTION_NOT_EXERCISED"),
            Triple(GitHubDecisionMode.ASK, "CONDITIONAL", "FIXTURE_APPROVAL_MODE_REQUIRED"),
            Triple(null, "UNKNOWN", "FIXTURE_APPROVAL_STATE_UNKNOWN")
        )) {
            val preflight = GitHubTestChecklist.fixtureApprovalPreflight(mode, "accepted-task", "owner/repo", "main", json("{}"))
            val (rendered, verdict) = GitHubEvidencePolicy.testing(receipts, 1, 0, task, tools, 204, fixturePreflight = preflight)
            val checklist = verdict.getValue("test_checklist").jsonObject
            assertEquals(state, checklist.getValue("fixture_approval_preflight").jsonObject.text("state"))
            val branch = (checklist.getValue("capabilities") as JsonArray).map { it.jsonObject }.single { it.text("id") == "github_commit:branch" }
            assertEquals(blocker, branch.text("blocker_code"))
            val stop = GitHubIntegrationReport.stopReason(task, receipts, tools, 204, checklist)
            assertEquals(mode == GitHubDecisionMode.ASK, stop.text("detail").contains("explicit fixture approval policy"))
            assertEquals(mode == GitHubDecisionMode.ASK, rendered.contains("FIXTURE_APPROVAL_MODE_REQUIRED"))
            assertFalse(verdict["completion_verified"] == JsonPrimitive(true))
        }
    }

    @Test fun progressAndFinalReportShareTheRequiredDenominatorWhenLifecycleStatusIsConditional() {
        val request = "Test all authorized GitHub integration tools read only."
        val available = listOf(tool("github_context", "status"), tool("github_repository", "status"))
        val receipts = mapOf("source" to source(), "catalog" to catalog(available))
        val checkpoint = GitHubTestChecklist.checkpoint(request, receipts, available, 200)
        val capabilities = (checkpoint.getValue("capabilities") as JsonArray).map { it.jsonObject }
        val lifecycle = capabilities.single { it.text("id") == "github_repository:status" }
        assertEquals(JsonPrimitive(false), lifecycle["required"])
        assertEquals(JsonPrimitive("CONDITIONAL"), lifecycle["status"])

        val progress = GitHubTestChecklist.progressSummary(checkpoint, null)
        assertTrue(progress.startsWith("Checks: 1/1 verified"))
        assertFalse(progress.contains("need fixture approval"))
        assertTrue(progress.contains("All requested criteria are verified"))
        val report = GitHubIntegrationReport.render(request, receipts, available, 200, checkpoint = checkpoint)
        assertTrue(report.contains("1/1 required API capabilities verified"))
        assertTrue(report.contains("0 required and 1 conditional outside the required scope"))
        assertEquals(JsonPrimitive(0), checkpoint.getValue("preparation").jsonObject["required_pending_capability_count"])
        assertEquals(JsonPrimitive(1), checkpoint.getValue("preparation").jsonObject["conditional_pending_capability_count"])
        assertEquals(JsonPrimitive("ACCEPTANCE_COMPLETE"), GitHubIntegrationReport.stopReason(request, receipts, available, 200, checkpoint)["code"])
    }

    @Test fun requiredFixtureApprovalRemainsInTheProgressDenominatorAndCannotLookComplete() {
        val available = listOf(tool("github_context", "status"), tool("github_commit", "branch", "delete_branch"), tool("github_repository", "status"))
        val receipts = mapOf("source" to source())
        val approval = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.ASK, "accepted-task", "owner/repo", "main", json("{}"))
        val checkpoint = GitHubTestChecklist.checkpoint(task, receipts, available, 200, approval)
        val progress = GitHubTestChecklist.progressSummary(checkpoint, null)
        assertTrue(progress.startsWith("Checks: 1/3 verified; 2 need fixture approval"))
        assertFalse(progress.contains("All requested criteria are verified"))
        val preparation = checkpoint.getValue("preparation").jsonObject
        assertEquals(JsonPrimitive(2), preparation["required_pending_capability_count"])
        assertEquals(JsonPrimitive(1), preparation["conditional_pending_capability_count"])
        val fixture = preparation.getValue("blockers").let { it as JsonArray }.map { it.jsonObject }.single { it.text("code") == "FIXTURE_APPROVAL_MODE_REQUIRED" }
        assertEquals(JsonArray(listOf(JsonPrimitive("github_commit:branch"), JsonPrimitive("github_commit:delete_branch"))), fixture["required_capability_ids"])
        assertEquals(JsonArray(emptyList()), fixture["conditional_capability_ids"])
        assertEquals(JsonPrimitive("CAPABILITY_PREREQUISITES_MISSING"), GitHubIntegrationReport.stopReason(task, receipts, available, 200, checkpoint)["code"])
        assertEquals(1, receipts.size)
    }

    @Test fun preExecutionNoticeUsesTheRetainedDecisionBeforeAnyReadReceiptsExist() {
        for (mode in listOf(GitHubDecisionMode.ASK, GitHubDecisionMode.AUTO_APPROVE, null)) {
            val preflight = GitHubTestChecklist.fixtureApprovalPreflight(mode, "accepted-task", "owner/repo", "main", json("{}"))
            val before = preflight.toString()
            val checkpoint = GitHubTestChecklist.checkpoint(task, emptyMap(), tools, 200, preflight)
            val notice = checkpoint.getValue("preparation").jsonObject.text("pre_execution_notice")
            assertTrue(notice.contains("actual run/job receipts at the selected SHA"))
            assertEquals(mode == GitHubDecisionMode.ASK, notice.contains("existing exact approval interaction"))
            assertEquals(mode == null, notice.contains("blocked until"))
            assertEquals(before, preflight.toString())
            assertEquals(JsonPrimitive(false), preflight["mutation_dispatched"])
        }
        val readOnly = GitHubIntegrationPreparation.preflightSummary("Test GitHub integration read only", null)
        assertTrue(readOnly.startsWith("Qualification scope: Read-only inspection."))
        assertTrue(readOnly.contains("mutation coverage stays out of scope"))
        assertFalse(readOnly.contains("need"))
    }

    @Test fun remainingBudgetAndMissingPrerequisitesStaySeparateForEachCheckpoint() {
        val receipts = mapOf("source" to source())
        for (remaining in listOf(204, 48)) {
            val rendered = GitHubIntegrationReport.render(task, receipts, tools, remaining)
            assertTrue(rendered.contains("$remaining tool calls remain under the accepted budget"))
            assertTrue(rendered.contains("Continuing blocked capabilities also requires the inputs and approvals below"))
            assertTrue(rendered.contains("Continue preserves the existing approval decision and accepted budget"))
            assertTrue(rendered.contains("**CAPABILITY_PREREQUISITES_MISSING**"))
            assertFalse(rendered.contains("**TOOL_BUDGET_EXHAUSTED**"))
            assertFalse(rendered.contains("The accepted tool-call budget is exhausted"))
        }
        val exhausted = GitHubIntegrationReport.render(task, receipts, tools, 0)
        assertTrue(exhausted.contains("The accepted tool-call budget is exhausted"))
        assertTrue(exhausted.contains("**TOOL_BUDGET_EXHAUSTED**"))
        val noProof = GitHubIntegrationReport.render(task, receipts, tools, 2)
        assertTrue(noProof.contains("2 tool calls remain under the accepted budget"))
        assertFalse(noProof.contains("**VERIFICATION_RESERVE_REACHED**"))
        val run = JsonObject(
            receipt("run", "github_ci", json("""{"action":"run","run_id":17}"""), json("""{"id":17,"head_sha":"$sha","status":"in_progress"}""")) +
                ("source_head_sha" to JsonPrimitive(sha))
        )
        val pendingProof = receipts + ("run" to run)
        val contract = json("""{"tool_call_limit":64,"acceptance_contract":{"criteria":[{"id":"ci","evidence_producer":"VALIDATION_JOBS"}]}}""")
        val reserved = GitHubIntegrationReport.render(task, pendingProof, tools, 2, acceptedContract = contract)
        assertTrue(reserved.contains("2 tool calls remain, with acquisition stopped to preserve verification and cleanup"))
        assertTrue(reserved.contains("**VERIFICATION_RESERVE_REACHED**"))
    }

    @Test fun shortenedOperationHistoryAndReceiptListsDeclareEveryOmittedCount() {
        val records = linkedMapOf("source" to source())
        for (job in 1..14) {
            val id = "failed-job-$job"
            records[id] = receipt(id, "github_ci", json("""{"action":"logs","job_id":$job,"run_id":10}"""), json("{}"), success = false)
        }
        for (attempt in 1..4) {
            val id = "extra-attempt-$attempt"
            records[id] = receipt(id, "github_ci", json("""{"action":"logs","job_id":1,"run_id":10}"""), json("{}"), success = false)
        }
        val rendered = GitHubIntegrationReport.render(task, records, tools, 48)
        assertEquals(15, GitHubTaskCoverage.rows(records).size)
        assertTrue(rendered.contains("Showing 12 of 15 observed operation groups, with failures first; 3 additional groups remain"))
        assertTrue(rendered.contains("Showing the latest 8 of 18 unsuccessful receipts; 10 earlier receipts remain"))
        assertTrue(rendered.contains("failed-job-1, extra-attempt-1, extra-attempt-2 (+2 more retained)"))
        assertEquals(19, records.size)
        assertFalse(GitHubTestChecklist.apiComplete(task, records, tools))
    }

    @Test fun inspectOnlyToolsReportTheirCanonicalFamilyOutcome() {
        val name = "github_context_inspect__selected"
        val available = listOf(tool(name, "status"))
        val records = mapOf("source" to JsonObject(source() + ("tool" to JsonPrimitive(name))))
        val request = "Test all authorized GitHub integration tools read only."
        val checkpoint = GitHubTestChecklist.checkpoint(request, records, available, 200)
        assertEquals(listOf("github_context:status"), checkpoint.array("capabilities").map { it.text("id") })

        val rendered = GitHubIntegrationReport.render(request, records, available, 200, checkpoint = checkpoint)
        assertTrue(rendered, rendered.contains("| PASSED | 1 |"))
        assertTrue(rendered.contains("1/1 known authorized GitHub operation families have live observations"))
        assertTrue(rendered.contains("1/1 known authorized GitHub tools have live observations"))
        assertTrue(rendered.contains("### Tool family outcomes\n\n| Outcome | Families | Meaning |"))
        assertEquals(name, records.getValue("source").text("tool"))
    }

    @Test fun fullAndInspectToolsShareAnOutcomeWhileDiscoveryRetainsExactNames() {
        val names = listOf("github_context_inspect__selected", "github_context__selected")
        val available = names.map { tool(it, "status") }
        val records = names.mapIndexed { index, name ->
            "source-$index" to JsonObject(source() + ("tool" to JsonPrimitive(name)) + ("receipt_id" to JsonPrimitive("source-$index")))
        }.toMap().toMutableMap()
        records["catalog"] = catalog(available)
        val originalRecords = records.toMap()
        val request = "Test all authorized GitHub integration tools read only."
        val checkpoint = GitHubTestChecklist.checkpoint(request, records, available, 200)
        val catalog = checkpoint.getValue("authorized_catalog").jsonObject
        assertEquals(JsonPrimitive(true), catalog["denominator_final"])
        assertEquals(JsonArray(names.map(::JsonPrimitive)), catalog["observed_names"])
        assertEquals(JsonPrimitive(2), catalog["observed_github_tool_count"])

        val rendered = GitHubIntegrationReport.render(request, records, available, 200, checkpoint = checkpoint)
        assertTrue(rendered, rendered.contains("1/1 known authorized GitHub operation families have live observations"))
        assertTrue(rendered.contains("2/2 known authorized GitHub tools have live observations"))
        assertTrue(rendered.contains("2 authorized tool names observed, including 2 GitHub tools"))
        assertTrue(rendered.contains("| PASSED | 1 |"))
        assertFalse(rendered.contains("| PASSED | 2 |"))
        assertEquals(originalRecords, records)
    }

    @Test fun onlyExactAuthorizedVisibleLiveEligibleNamesExerciseAReportFamily() {
        val available = listOf(
            tool("github_context__selected", "status"),
            tool("github_context_inspect__selected", "status").copy(modelVisible = false)
        )
        val baseline = source()
        val variants = listOf(
            "foreign" to JsonObject(baseline + ("tool" to JsonPrimitive("github_context__other"))),
            "hidden" to JsonObject(baseline + ("tool" to JsonPrimitive("github_context_inspect__selected"))),
            "ineligible" to JsonObject(baseline + ("tool" to JsonPrimitive("github_context__selected")) + ("verification_eligible" to JsonPrimitive(false))),
            "untrusted" to JsonObject(baseline + ("tool" to JsonPrimitive("github_context__selected")) + ("trusted" to JsonPrimitive(false))),
            "cached" to JsonObject(baseline + ("tool" to JsonPrimitive("github_context__selected")) + ("evidence_origin" to JsonPrimitive("LOCAL")))
        )
        for ((reason, observation) in variants) {
            val records = mapOf(reason to observation)
            val rendered = GitHubIntegrationReport.render(task, records, available, 200)
            assertTrue("$reason must not exercise an exact authorized tool: $rendered", rendered.contains("0/1 known authorized GitHub tools have live observations"))
            assertTrue(reason, rendered.contains("0/1 known authorized GitHub operation families have live observations"))
            assertEquals(observation, records.getValue(reason))
        }
        val selected = JsonObject(baseline + ("tool" to JsonPrimitive("github_context__selected")))
        val rendered = GitHubIntegrationReport.render(task, mapOf("source" to selected), available, 200)
        assertTrue(rendered.contains("1/1 known authorized GitHub operation families have live observations"))
        assertTrue(rendered.contains("1/1 known authorized GitHub tools have live observations"))
    }

    private fun JsonObject.array(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    @Test fun providerFailureReplacesTheIntegrationActionAndPreservesReportEvidence() {
        val records = mapOf("source" to source())
        val approval = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.ASK, "accepted-task", "owner/repo", "main", json("{}"))
        val checkpoint = GitHubTestChecklist.checkpoint(task, records, tools, 128, approval)
        val rendered = GitHubIntegrationReport.render(task, records, tools, 128, checkpoint = checkpoint)
        assertEquals(1, rendered.lines().count { it.startsWith("**Next action**") })
        val failed = buildJsonObject {
            put(
                "original_failure",
                buildJsonObject {
                    put("code", "TLS_FAILURE")
                    put("remote_acceptance", "UNKNOWN")
                    put("dispatched", true)
                    put("invocation_id", "integration-attempt-42")
                    put("resume_allowed", false)
                }
            )
            put("recovery_action", "CONTINUE_FROM_THE_FIRST_UNVERIFIED_CRITERION")
            put("task_outcome", "PARTIAL")
        }
        val result = GitHubEffectiveRecovery.publicationText(rendered, failed, records)
        val next = result.lines().single { it.startsWith("**Next action**") }
        assertTrue(next.contains("Review the failed provider request"))
        assertTrue(next.contains("integration-attempt-42"))
        assertTrue(next.contains("1 retained successful read receipts"))
        assertFalse(next.contains("fixture", ignoreCase = true))
        assertTrue(result.contains("### Verification details"))
        assertTrue(result.contains("### Repository inventory and stop reason"))
        assertTrue(result.contains("FIXTURE_APPROVAL_MODE_REQUIRED"))
        assertTrue(result.endsWith("The failed request remains paused."))
    }
}
