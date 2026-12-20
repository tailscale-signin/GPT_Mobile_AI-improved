package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationAcceptanceTest {
    private val task = """
        Test all authorized GitHub integration tools with sampled pagination.
        Acceptance criteria:
        - Discover the authorized tool catalog and observe representative reads before pagination
        - Exercise permitted mutations only in an owned disposable fixture and verify cleanup
        - Bind acceptance to the running app build and exact repository revision
        - Keep device, live account and mocked test outcomes separate
        Budget: at most 256 tool calls and 60 minutes. Preserve a checkpoint and identify remaining work if the budget ends.
        [github-workflow-preset:test_integration]
    """.trimIndent()
    private val sha = "a".repeat(40)
    private val runtime = json("""{"application_id":"app.test","version_name":"1.0","version_code":1,"build_type":"debug","app_source_sha":"${"b".repeat(40)}","identity_source":"RUNNING_PROCESS_BUILD_CONFIG"}""")
    private val tools = listOf(
        tool("github_context", "status"),
        tool("github_commit", "branch", "delete_branch"),
        AgentToolDefinition(GitHubAuthorizedCatalog.TOOL, "Discover authorized tools", json("""{"type":"object","properties":{"inventory_cursor":{"type":"integer"},"inventory_version":{"type":"string"},"names":{"type":"array","items":{"type":"string"}}},"additionalProperties":false}"""))
    )
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun tool(name: String, vararg actions: String) = AgentToolDefinition(name, name, json("""{"properties":{"action":{"enum":${JsonArray(actions.map(::JsonPrimitive))}}}}"""))
    private fun receipt(id: String, tool: String, arguments: JsonObject, result: JsonObject, origin: String = "LIVE") = buildJsonObject {
        put("receipt_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", true)
        put("dispatched", origin == "LIVE")
        put("evidence_origin", origin)
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
        put("runtime_identity", runtime)
    }
    private fun catalog(offset: Int, count: Int, authorizedTools: List<AgentToolDefinition> = tools): JsonObject {
        val next = offset + count
        return receipt(
            "catalog-$offset",
            GitHubAuthorizedCatalog.TOOL,
            if (offset == 0) json("{}") else json("""{"inventory_cursor":$offset,"inventory_version":"version-1"}"""),
            buildJsonObject {
                put("inventory_version", "version-1")
                put("authorized_tool_count", authorizedTools.size)
                put("inventory_offset", offset)
                put("returned", count)
                put("has_more", next < authorizedTools.size)
                put(
                    "authorized_inventory",
                    JsonArray(
                        authorizedTools.drop(offset).take(count).map { tool ->
                            buildJsonObject {
                                put("name", tool.name)
                                put("schema_fingerprint", GitHubEvidenceBook.digest(tool.inputSchema.toString()))
                            }
                        }
                    )
                )
                if (next < authorizedTools.size) put("continuation_call", json("""{"tool":"discover_available_tools","arguments":{"inventory_cursor":$next,"inventory_version":"version-1"}}"""))
            },
            "LOCAL"
        )
    }
    private fun receipts(): LinkedHashMap<String, JsonObject> {
        val branch = "codex-self-test/" + GitHubEvidenceBook.digest("tasksource").take(20)
        return linkedMapOf(
            "catalog-0" to catalog(0, 2),
            "catalog-2" to catalog(2, 1),
            "source" to receipt("source", "github_context", json("""{"action":"status"}"""), json("""{"branch":"main","commit_sha":"$sha","repository":{"default_branch":"main"}}""")),
            "creation" to receipt("creation", "github_commit", json("""{"action":"branch","branch":"$branch","from_branch":"main","expected_head_sha":"$sha"}"""), json("""{"branch":"$branch","created":true,"receipt_verified":true,"head_sha":"$sha"}""")),
            "cleanup" to receipt("cleanup", "github_commit", json("""{"action":"delete_branch","branch":"$branch","expected_head_sha":"$sha"}"""), json("""{"deleted":true,"absence_verified":true,"branch":"$branch","observed_head_sha":"$sha"}"""))
        )
    }
    private fun acceptance(records: Map<String, JsonObject>, request: String = task) = GitHubIntegrationAcceptance.requirements(request, records, tools, runtime).filterIsInstance<JsonObject>()

    private fun inventoryReceipts(authorizedTools: List<AgentToolDefinition>, pending: Boolean = true): LinkedHashMap<String, JsonObject> = receipts().apply {
        this["catalog-0"] = catalog(0, 2, authorizedTools)
        this["catalog-2"] = catalog(2, 1, authorizedTools)
        this["branches"] = receipt(
            "branches",
            "github_context",
            json("""{"action":"branches","page":1}"""),
            buildJsonObject {
                put("items", JsonArray(listOf(json("""{"name":"main","commit":{"sha":"$sha"}}"""))))
                put("has_more", pending)
                if (pending) put("continuation_call", json("""{"tool":"github_context","arguments":{"action":"branches","page":2}}"""))
            }
        )
    }

    @Test fun fourExplicitCriteriaEarnIndependentEvidenceCredits() {
        val rows = acceptance(receipts())
        assertEquals(4, rows.size)
        assertTrue(rows.toString(), rows.all { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertTrue(rows.all { (it["evidence_receipt_ids"] as JsonArray).isNotEmpty() })
        assertEquals(JsonPrimitive("NOT_TESTED"), GitHubIntegrationAcceptance.binding(receipts().values, runtime)["device_execution"])
    }

    @Test fun classificationIsPersistedBeforeBulkReadsAndNeverBackfilled() = kotlinx.coroutines.runBlocking {
        val saved = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("binding", "owner/repo", "main", tools.map { it.name }.toSet(), load = { saved[it] }, save = { key, value ->
            if (!GitHubEvidenceBook.currentSnapshot(key) && key in saved) assertEquals("Immutable evidence changed", saved[key], value)
            saved[key] = value
        })
        val discovery = mapOf("catalog-0" to catalog(0, tools.size))
        val request = task.replace("- Exercise permitted", "- Classify each capability before bulk execution\n- Exercise permitted")
        val initial = book.fixtureApprovalPreflight()
        assertEquals(initial, book.classifyBeforeAcquisition(request, tools, receipts(), initial))
        val plan = book.classifyBeforeAcquisition(request, tools, discovery, initial)
        assertTrue(plan.containsKey("capability_classification"))
        assertEquals(plan, book.fixtureApprovalPreflight())
        val rows = GitHubIntegrationAcceptance.requirements(request, discovery, tools, runtime, plan)
        val criterion = rows.map { it.jsonObject }.single { it.getValue("requirement").toString().contains("Classify each") }
        assertEquals(JsonPrimitive("PASS"), criterion["acceptance_state"])
    }

    @Test fun readOnlyScopeExcludesLegacyFixtureCriterionWithoutClaimingMutationSuccess() {
        val request = task + "\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val records = receipts().apply {
            remove("creation")
            remove("cleanup")
        }
        val rows = acceptance(records, request)
        val fixture = rows.single { it["requirement"].toString().contains("owned disposable fixture") }
        assertEquals(JsonPrimitive(false), fixture["required"])
        assertEquals(JsonPrimitive("OUT_OF_SCOPE"), fixture["status"])
        assertEquals(JsonPrimitive("NOT_TESTED"), fixture["acceptance_state"])
        assertEquals(JsonArray(emptyList()), fixture["evidence_receipt_ids"])
        assertTrue(rows.any { it["required"] == JsonPrimitive(true) })
        val violation = acceptance(receipts(), request).single { it["requirement"].toString().contains("owned disposable fixture") }
        assertEquals(JsonPrimitive(true), violation["required"])
        assertEquals(JsonPrimitive("FAIL"), violation["acceptance_state"])
        assertTrue((violation["evidence_receipt_ids"] as JsonArray).contains(JsonPrimitive("creation")))
    }

    @Test fun failedDispatchedWriteAndMutationCounterOnReadViolateReadOnlyScope() {
        val request = task + "\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val original = receipts()
        val records = receipts().apply {
            remove("creation")
            remove("cleanup")
        }
        val failed = JsonObject(original.getValue("creation") + ("success" to JsonPrimitive(false)))
        val rejected = JsonObject(failed + ("dispatched" to JsonPrimitive(false)))
        fun fixture() = acceptance(records, request).single { it["requirement"].toString().contains("owned disposable fixture") }

        records["creation"] = rejected
        assertEquals(JsonPrimitive("OUT_OF_SCOPE"), fixture()["status"])
        records["creation"] = failed
        assertEquals(JsonPrimitive("FAIL"), fixture()["acceptance_state"])
        assertEquals(JsonArray(listOf(JsonPrimitive("creation"))), fixture()["evidence_receipt_ids"])

        records.remove("creation")
        records["source"] = JsonObject(original.getValue("source") + ("execution" to json("""{"read_requests":1,"mutation_requests":1}""")))
        assertEquals(JsonPrimitive("FAIL"), fixture()["acceptance_state"])
        assertEquals(JsonArray(listOf(JsonPrimitive("source"))), fixture()["evidence_receipt_ids"])
        records["source"] = JsonObject(original.getValue("source") + ("execution" to json("""{"read_requests":1,"mutation_requests":0}""")))
        assertEquals(JsonPrimitive("OUT_OF_SCOPE"), fixture()["status"])
    }

    @Test fun graphIndexReceiptNeverSuppliesOwnedFixtureMutationEvidence() {
        for (origin in listOf("LOCAL", "LIVE")) {
            val records = receipts()
            records["graph-index"] = receipt(
                "graph-index",
                "repository_graph__selected",
                json("""{"action":"index"}"""),
                json("""{"has_more":false,"graph":{"repository":"owner/repo","branch":"main","commit_sha":"$sha"}}"""),
                origin
            )
            val fixture = acceptance(records)[1]
            assertEquals(JsonPrimitive("PASS"), fixture["acceptance_state"])
            assertFalse((fixture["evidence_receipt_ids"] as JsonArray).contains(JsonPrimitive("graph-index")))
            records.remove("creation")
            records.remove("cleanup")
            val absent = acceptance(records)[1]
            assertFalse(absent["acceptance_state"] == JsonPrimitive("PASS"))
            assertFalse((absent["evidence_receipt_ids"] as JsonArray).contains(JsonPrimitive("graph-index")))
        }
    }

    @Test fun confirmedLocalProposalsPreserveVerifiedFixtureCleanupWithoutQualifyingPublication() {
        val records = receipts()
        records["draft"] = JsonObject(
            receipt("draft", "github_stage_patch", json("""{"commit_immediately":false}"""), json("""{"status":"STAGED","stage_id":"local-draft","committed":false}"""), "LOCAL") +
                ("remote_mutation" to JsonPrimitive(false))
        )
        records["approval"] = JsonObject(
            receipt("approval", "github_commit", json("""{"action":"commit"}"""), json("""{"status":"AWAITING_APPROVAL","committed":false}"""), "LOCAL") + mapOf(
                "remote_mutation" to JsonPrimitive(true),
                "execution" to json("""{"mutation_requests":0,"accepted_mutations":0,"unknown_mutations":0}""")
            )
        )
        assertTrue(GitHubSelfTestFixtures.complete(records))
        assertEquals(JsonPrimitive("PASS"), acceptance(records)[1]["acceptance_state"])
        val expanded = tools.map { if (it.name == "github_commit") tool("github_commit", "branch", "delete_branch", "commit") else it }
        val publication = GitHubTestChecklist.rows(records, expanded, task).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_commit:commit") }
        assertEquals(JsonPrimitive(true), publication["waiting_for_approval"])
        assertEquals(JsonPrimitive(false), publication["live_verified"])
        assertFalse(publication["status"] in setOf(JsonPrimitive("PASSED"), JsonPrimitive("RECOVERED")))
    }

    @Test fun pendingNativeApprovalIsPausedAndShownAsItsOwnChecklistState() {
        val records = receipts()
        val branch = (records.getValue("creation")["arguments"] as JsonObject)["branch"] as JsonPrimitive
        records["approval"] = JsonObject(
            receipt(
                "approval",
                "github_commit",
                json("""{"action":"commit","branch":"${branch.content}","expected_head_sha":"$sha"}"""),
                json("""{"status":"AWAITING_APPROVAL","committed":false,"engineering_task_id":"saved-task","branch":"${branch.content}","expected_head_sha":"$sha"}"""),
                "LOCAL"
            ) + mapOf("execution" to json("""{"mutation_requests":0,"accepted_mutations":0,"unknown_mutations":0}"""))
        )
        val expanded = tools.map { if (it.name == "github_commit") tool("github_commit", "branch", "delete_branch", "commit") else it }
        val row = GitHubTestChecklist.rows(records, expanded, task).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_commit:commit") }
        assertEquals(JsonPrimitive("WAITING_FOR_APPROVAL"), row["status"])
        assertEquals(JsonPrimitive("WAITING_FOR_APPROVAL"), row["acceptance_state"])
        assertEquals(JsonPrimitive("WAITING_FOR_APPROVAL"), row["applicability"])
        assertEquals(JsonPrimitive("APPROVAL_REQUIRED"), row["blocker_code"])
        val progress = GitHubTestChecklist.progressSummary(GitHubTestChecklist.checkpoint(task, records, expanded), null)
        assertTrue(progress.contains("waiting for approval"))
        assertFalse(progress.contains("1 blocked"))
    }

    @Test fun manualApprovalModeMakesFixtureCoverageConditionalBeforeAnyBranchMutation() {
        val preflight = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.ASK, "task", "owner/repo", "main", runtime)
        assertEquals(JsonPrimitive("CONDITIONAL"), preflight["state"])
        assertEquals(JsonPrimitive(false), preflight["mutation_dispatched"])
        val expanded = tools.map { if (it.name == "github_commit") tool("github_commit", "branch", "delete_branch") else it }
        val checkpoint = GitHubTestChecklist.checkpoint(task, emptyMap(), expanded, 256, preflight)
        val branch = GitHubTestChecklist.rows(emptyMap(), expanded, task, preflight).filterIsInstance<JsonObject>()
            .single { it["id"] == JsonPrimitive("github_commit:branch") }
        assertEquals(JsonPrimitive("CONDITIONAL"), branch["status"])
        assertEquals(JsonPrimitive("CONDITIONAL_APPROVAL_MODE"), branch["applicability"])
        assertEquals(JsonPrimitive("FIXTURE_APPROVAL_MODE_REQUIRED"), branch["blocker_code"])
        assertEquals(JsonPrimitive("CONDITIONAL"), (checkpoint["fixture_approval_preflight"] as JsonObject)["state"])
        val next = GitHubTestChecklist.nextCall(task, expanded, emptyMap(), 256, preflight)
        assertFalse(next?.name?.substringBefore("__") == "github_commit" && next.arguments["action"] == JsonPrimitive("branch"))
        assertFalse(GitHubIntegrationAcceptance.requirements(task, emptyMap(), expanded, runtime, preflight).filterIsInstance<JsonObject>().any { it["acceptance_state"] == JsonPrimitive("PASS") && it["requirement"].toString().contains("fixture", true) })
    }

    @Test fun missingOrUncertainMutationCountersCannotExcuseAnUnverifiedRemoteProposal() {
        val proposal = receipt("unverified", "github_commit", json("""{"action":"commit"}"""), json("""{"status":"AWAITING_APPROVAL","committed":false}"""), "LOCAL")
        for (counters in listOf(
            json("{}"),
            json("""{"mutation_requests":0,"accepted_mutations":0}"""),
            json("""{"mutation_requests":1,"accepted_mutations":0,"unknown_mutations":0}"""),
            json("""{"mutation_requests":0,"accepted_mutations":1,"unknown_mutations":0}"""),
            json("""{"mutation_requests":0,"accepted_mutations":0,"unknown_mutations":1}"""),
            json("""{"mutation_requests":0,"accepted_mutations":0,"unknown_mutations":null}"""),
            json("""{"mutation_requests":"0","accepted_mutations":"0","unknown_mutations":"0"}"""),
            json("""{"mutation_requests":0,"accepted_mutations":0,"unknown_mutations":"000"}""")
        )) {
            val records = receipts()
            records["unverified"] = JsonObject(proposal + mapOf("remote_mutation" to JsonPrimitive(true), "execution" to counters))
            assertFalse(counters.toString(), GitHubSelfTestFixtures.complete(records))
            assertEquals(JsonPrimitive("NOT_TESTED"), acceptance(records)[1]["acceptance_state"])
        }
        val records = receipts()
        records["contradiction"] = JsonObject(proposal + mapOf("remote_mutation" to JsonPrimitive(false), "execution" to json("""{"unknown_mutations":1}""")))
        assertFalse(GitHubSelfTestFixtures.complete(records))
    }

    @Test fun absentBuildBindingDoesNotEraseCatalogFixtureAndSeparationCredits() {
        val records = receipts().mapValues { (_, value) -> JsonObject(value - "runtime_identity") }
        val rows = acceptance(records)
        assertEquals(3, rows.count { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(JsonPrimitive("NOT_TESTED"), rows[2]["acceptance_state"])
    }

    @Test fun anUnsupportedDeviceRequirementDoesNotPoisonOtherCriteria() {
        val rows = acceptance(receipts(), task + "\n- Run Android device smoke tests")
        assertEquals(4, rows.count { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(JsonPrimitive("NOT_TESTED"), rows.last()["acceptance_state"])
        assertFalse(GitHubTestChecklist.apiComplete(task + "\n- Run Android device smoke tests", receipts(), tools))
    }

    @Test fun catalogContinuationIsExactAndTheDenominatorRemainsProvisional() {
        val records = linkedMapOf("catalog-0" to catalog(0, 2))
        val state = GitHubAuthorizedCatalog.snapshot(records, tools)
        assertEquals(JsonPrimitive(false), state["denominator_final"])
        val next = requireNotNull(GitHubAuthorizedCatalog.next(tools, records))
        assertEquals(json("""{"inventory_cursor":2,"inventory_version":"version-1"}"""), next.arguments)
        records["catalog-2"] = catalog(2, 1)
        assertEquals(JsonPrimitive(true), GitHubAuthorizedCatalog.snapshot(records, tools)["denominator_final"])
        assertNull(GitHubAuthorizedCatalog.next(tools, records))
    }

    @Test fun completeSeventeenToolCatalogNamesMissingRepresentativeReadWithoutInventingACursor() {
        val authorized = tools + (1..14).map { tool("utility_$it", "read") }
        val records = linkedMapOf("catalog-0" to catalog(0, 17, authorized))
        val request = "Discover the authorized tool catalog and observe representative reads before pagination"
        val rows = GitHubIntegrationAcceptance.requirements(request, records, authorized, runtime)
        val requirement = rows.single().jsonObject
        assertEquals(JsonPrimitive("NOT_TESTED"), requirement["acceptance_state"])
        assertEquals(JsonPrimitive("REPRESENTATIVE_READ_NOT_OBSERVED"), requirement["blocker_code"])
        val diagnostic = GitHubAcceptanceDiagnostics.snapshot(GitHubAcceptanceLedger.snapshot(requirements = rows), records)
        val projected = diagnostic.getValue("criteria").let { it as JsonArray }.single().jsonObject
        assertEquals(JsonPrimitive("REPRESENTATIVE_READ_NOT_OBSERVED"), projected["blocker"])
        assertEquals(JsonPrimitive("OBSERVE_REPRESENTATIVE_LIVE_READ_BEFORE_PAGINATION"), projected["next_action"])
        assertTrue(GitHubAcceptanceDiagnostics.valid(diagnostic))
        assertNull(GitHubAuthorizedCatalog.next(authorized, records))
        records["source"] = receipts().getValue("source")
        assertEquals(JsonPrimitive("PASS"), GitHubIntegrationAcceptance.requirements(request, records, authorized, runtime).single().jsonObject["acceptance_state"])
    }

    @Test fun catalogContinuationBlockerRequiresAnObservedVersionBoundCursor() {
        val request = "Discover the authorized tool catalog"
        assertEquals(JsonPrimitive("CATALOG_NOT_OBSERVED"), acceptance(emptyMap(), request).single()["blocker_code"])
        assertEquals(JsonPrimitive("CATALOG_NOT_EXHAUSTED"), acceptance(mapOf("catalog-0" to catalog(0, 2)), request).single()["blocker_code"])
        val complete = catalog(0, 3)
        val corrupted = JsonObject(complete + ("result" to JsonObject(complete.getValue("result").jsonObject + ("returned" to JsonPrimitive(17)))))
        assertEquals(JsonPrimitive("CATALOG_EVIDENCE_INVALID"), acceptance(mapOf("catalog-0" to corrupted), request).single()["blocker_code"])
    }

    @Test fun missingDiscoveryBudgetIsUnknownAndAnObservedBreachRemainsExhausted() {
        val request = "Preserve exact-sha continuation reserve"
        fun record(budget: JsonObject?) = JsonObject(catalog(0, 3) + listOfNotNull(budget?.let { "tool_budget" to it }).toMap())
        for (budget in listOf(null, json("""{"used":"1","limit":256}"""), json("""{"used":257,"limit":256}"""))) {
            val row = acceptance(mapOf("discovery" to record(budget)), request).single()
            assertEquals(JsonPrimitive("UNKNOWN"), row["verification_reserve_state"])
            assertEquals(JsonPrimitive("VERIFICATION_RESERVE_NOT_OBSERVED"), row["blocker_code"])
            assertFalse(row.getValue("acceptance").toString().contains("false"))
        }
        val preserved = record(json("""{"used":1,"limit":256}"""))
        val exhausted = record(json("""{"used":255,"limit":256}"""))
        assertEquals(GitHubIntegrationAcceptance.VerificationReserveState.PRESERVED, GitHubIntegrationAcceptance.verificationReserve(listOf(preserved)))
        assertEquals(GitHubIntegrationAcceptance.VerificationReserveState.UNKNOWN, GitHubIntegrationAcceptance.verificationReserve(listOf(preserved, record(null))))
        assertEquals(GitHubIntegrationAcceptance.VerificationReserveState.EXHAUSTED, GitHubIntegrationAcceptance.verificationReserve(listOf(exhausted, record(null))))
        val row = acceptance(mapOf("discovery" to exhausted), request).single()
        assertEquals(JsonPrimitive("VERIFICATION_RESERVE_EXHAUSTED"), row["blocker_code"])
        assertEquals(JsonPrimitive("NOT_TESTED"), row["acceptance_state"])
    }

    @Test fun retainedPagesAndPreservedReserveCannotSubstituteForExactRevisionTestExecution() {
        val request = "Retain exact-sha test receipts and pending remote continuations without spending the final verification reserve on discovery"
        val discovery = JsonObject(catalog(0, 3) + ("tool_budget" to json("""{"used":1,"limit":256}""")))
        val row = acceptance(mapOf("discovery" to discovery), request).single()
        assertEquals(JsonPrimitive("NOT_TESTED"), row["status"])
        assertEquals(JsonPrimitive("WORKFLOW_RUN_OR_JOB_REQUIRED"), row["blocker_code"])
        val components = row.getValue("evidence_components").jsonObject
        assertEquals(JsonPrimitive("NOT_OBSERVED"), components["exact_sha_test_receipts"])
        assertEquals(JsonPrimitive(0), components["exact_sha_test_receipt_count"])
        assertEquals(JsonPrimitive("NONE_PENDING"), components["pending_continuations"])
        assertEquals(JsonPrimitive("PRESERVED"), components["verification_reserve"])
        assertEquals(JsonPrimitive(false), components["saved_pages_are_test_execution"])

        val available = listOf(tool("github_context", "status", "branches")) + tools.drop(1)
        val pending = receipt(
            "branches",
            "github_context",
            json("""{"action":"branches","page":1}"""),
            json("""{"has_more":true,"continuation_call":{"tool":"github_context","arguments":{"action":"branches","page":2}}}""")
        )
        val records = mapOf("discovery" to discovery, "branches" to pending)
        val withPages = GitHubIntegrationAcceptance.requirements(request, records, available, runtime).single().jsonObject
        assertEquals(JsonPrimitive("NOT_TESTED"), withPages["status"])
        assertEquals(JsonPrimitive("WORKFLOW_RUN_OR_JOB_REQUIRED"), withPages["blocker_code"])
        assertEquals(JsonPrimitive("PRESERVED"), withPages.getValue("evidence_components").jsonObject["pending_continuations"])
        assertEquals(JsonPrimitive(1), withPages.getValue("evidence_components").jsonObject["pending_continuation_count"])
        val withheld = GitHubIntegrationAcceptance.requirements(request, records, tools, runtime).single().jsonObject
        assertEquals(JsonPrimitive("INVALID_OR_UNAUTHORIZED"), withheld.getValue("evidence_components").jsonObject["pending_continuations"])
    }

    @Test fun catalogPagesFromAnotherAccountOrRepositoryCannotFinalizeTheDenominator() {
        for (field in listOf("binding", "repository")) {
            val records = linkedMapOf("catalog-0" to catalog(0, 2), "catalog-2" to JsonObject(catalog(2, 1) + (field to JsonPrimitive("another-scope"))))
            val state = GitHubAuthorizedCatalog.snapshot(records, tools)
            assertEquals(JsonPrimitive(false), state["denominator_final"])
            assertEquals(JsonPrimitive("CATALOG_AUTHORIZATION_CHANGED"), state["blocker"])
            assertNull(GitHubAuthorizedCatalog.next(tools, records))
        }
        val unidentified = mapOf("catalog-0" to JsonObject(catalog(0, tools.size) - "binding"))
        assertEquals(JsonPrimitive("CATALOG_IDENTITY_MISSING"), GitHubAuthorizedCatalog.snapshot(unidentified, tools)["blocker"])
        assertEquals(JsonPrimitive(false), GitHubAuthorizedCatalog.snapshot(unidentified, tools)["denominator_final"])
    }

    @Test fun changedSchemaAndDuplicateCatalogPagesCannotEstablishAllToolsCoverage() {
        val records = receipts()
        val changed = tools.map { if (it.name == "github_context") tool(it.name, "status", "branches") else it }
        assertEquals(JsonPrimitive("CATALOG_CONTRACT_CHANGED"), GitHubAuthorizedCatalog.snapshot(records, changed)["blocker"])
        val terminal = records.getValue("catalog-2")
        val data = terminal["result"] as JsonObject
        val duplicate = json("""{"name":"github_context","schema_fingerprint":"${GitHubEvidenceBook.digest(tools.first().inputSchema.toString())}"}""")
        records["catalog-2"] = JsonObject(terminal + ("result" to JsonObject(data + ("authorized_inventory" to JsonArray(listOf(duplicate))))))
        assertEquals(JsonPrimitive(false), GitHubAuthorizedCatalog.snapshot(records, tools)["complete"])
        assertNull(GitHubAuthorizedCatalog.next(tools, records))
    }

    @Test fun routeProofRequiresCompletedCheckAndUsesTheModelReturnedByThisProviderCall() {
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(name = "Remote", model = "selected", uid = "profile")
        val id = "a".repeat(64)
        val result = json("""{"repository":"owner/repo","branch":"feature","head_sha":"${"b".repeat(40)}","request_id":"check","state":"PASSED","scope":"exploratory","check_index":1,"exit_code":0,"executor":"gateway","image":"sha256:$id","output_sha256":"$id","policy_sha256":"$id","patch_identity":"$id","profile_binding":"$id"}""")
        val call = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall("call", "repository_workspace", json("""{"action":"status","request_id":"check"}"""))
        fun observe(model: String?, receipt: JsonObject = result) = workspaceCheckObservation(profile, call.copy(reportedModelId = model), receipt, "owner/repo", "feature", "run")
        assertEquals(JsonPrimitive("UNOBSERVED"), observe(null)?.get("model_identity"))
        assertEquals(JsonPrimitive("DIFFERENT"), observe("another")?.get("model_identity"))
        assertEquals(JsonPrimitive("MATCH"), observe("selected")?.get("model_identity"))
        assertNull(observe("selected", JsonObject(result + ("exit_code" to JsonPrimitive(5)))))
        assertNull(observe("selected", JsonObject(result + ("repository" to JsonPrimitive("other/repo")))))
    }

    @Test fun repairedAndroidTestNeedsTwoNamedObservationsOnTheSameModelAndSource() {
        val keys = json("""{"source_run_id":"run","profile_uid":"profile","provider":"OPENAI","observed_model":"selected","profile_binding":"binding","repository":"owner/repo","branch":"branch","source_sha":"head","policy_sha256":"policy","image":"image","check_index":0,"environment_profile":"Android / Kotlin","model_identity":"MATCH"}""")
        fun receipt(id: String, status: String, time: Long, case: String): JsonObject = JsonObject(
            keys + buildJsonObject {
                for (name in listOf("receipt_id", "request_id", "patch_identity")) put(name, id)
                put("state", status)
                put("started_at", time)
                put("finished_at", time + 1)
                put(
                    "case_results",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("name", case)
                                put("status", status)
                                put("report_sha256", id)
                            }
                        )
                    )
                )
            }
        )
        val failed = receipt("first", "FAILED", 1, "Example.sum")
        val repaired = receipt("second", "PASSED", 3, "Example.sum")
        val proof = pairedCodingRepairs(listOf(failed, repaired)).single().jsonObject
        assertEquals(repaired["receipt_id"], proof["after_receipt"])
        assertEquals(failed["receipt_id"], proof["before_receipt"])
        for (wrong in listOf(
            receipt("second", "PASSED", 3, "Example.unrelated"),
            receipt("second", "PASSED", 0, "Example.sum"),
            JsonObject(repaired + ("model_identity" to JsonPrimitive("DIFFERENT"))),
            JsonObject(repaired + ("source_sha" to JsonPrimitive("new head"))),
            JsonObject(repaired + ("patch_identity" to failed.getValue("patch_identity")))
        )) {
            assertTrue(pairedCodingRepairs(listOf(failed, wrong)).isEmpty())
        }
    }

    @Test fun directGitHubAndCopilotEvidenceNeedsMeasuredTransportAndExactRevision() {
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(name = "Remote", model = "selected", uid = "profile")
        val head = "a".repeat(40)
        val call = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall("id", "github_pr", json("""{"expected_base_sha":"$head"}""")).copy(reportedModelId = "selected")
        val api = json("""{"read_requests":1}""")
        val cloud = json("""{"schema":"github.copilot-task.v1","task_id":"opaque","orchestration_owner":"ANDROID_DIRECT","execution_owner":"GITHUB_CLOUD","status":"REMOTE_ACCEPTED"}""")
        assertNull(directCodingObservation(profile, call, "status", null, null, head, "run"))
        val read = requireNotNull(directCodingObservation(profile, call, "status", null, api, head, "run"))
        assertEquals(JsonPrimitive("github_api"), read["executor"])
        assertEquals(JsonPrimitive("RETURNED"), read["source_binding"])
        assertNull(directCodingObservation(profile, call, "copilot_create_task", null, api, null, "run"))
        assertNull(directCodingObservation(profile, call, "copilot_create_task", cloud, api, null, "run"))
        val accepted = json("""{"mutation_requests":1,"accepted_mutations":1}""")
        val hosted = requireNotNull(directCodingObservation(profile, call, "copilot_create_task", cloud, accepted, null, "run"))
        assertEquals(JsonPrimitive("github_copilot"), hosted["executor"])
        assertEquals(JsonPrimitive("REQUESTED"), hosted["source_binding"])
        assertEquals(JsonPrimitive("opaque"), hosted["task_id"])
    }

    @Test fun workspaceCheckReceiptBelongsToGatewayAndParticipatesInCatalogDiscovery() {
        val invocation = tool("repository_workspace__selected", "catalog", "run", "status")
        val catalog = GitHubAuthorizedCatalog.snapshot(emptyMap(), listOf(invocation))
        val gateway = json("""{"tool":"repository_workspace__selected","evidence_origin":"LIVE","receipt_id":"check","success":true,"trusted":true}""")
        val classes = GitHubIntegrationAcceptance.evidenceClasses(mapOf("check" to gateway))
        assertEquals(JsonPrimitive(1), (classes["APP_GATEWAY"] as JsonObject)["count"])
        assertEquals(JsonPrimitive(0), (classes["LIVE_ACCOUNT"] as JsonObject)["count"])
        assertEquals(JsonPrimitive(false), catalog["complete"])
    }

    @Test fun mockedReadCannotSatisfyRepresentativeLiveReads() {
        val records = receipts()
        records["source"] = JsonObject(records.getValue("source") + ("evidence_origin" to JsonPrimitive("MOCKED")))
        val rows = acceptance(records)
        assertEquals(JsonPrimitive("NOT_TESTED"), rows[0]["acceptance_state"])
        assertEquals(JsonPrimitive("NOT_TESTED"), rows[2]["acceptance_state"])
        assertEquals(JsonPrimitive("PASS"), rows[3]["acceptance_state"])
        val classes = GitHubIntegrationAcceptance.evidenceClasses(records)
        assertEquals(JsonPrimitive(1), (classes["MOCKED"] as JsonObject)["count"])
        assertEquals(JsonPrimitive(0), (classes["CURRENT_DEVICE_EXECUTION"] as JsonObject)["count"])
    }

    @Test fun failedLiveReadbackAndLateRepresentativeReadsDoNotAcquireCredit() {
        val records = receipts()
        records["source"] = JsonObject(records.getValue("source") + ("execution" to json("""{"live_read_status":"RESPONSE_NOT_FULLY_OBSERVED"}""")))
        assertEquals(JsonPrimitive("NOT_TESTED"), acceptance(records)[0]["acceptance_state"])
        val priorPage = receipt("page", "github_context", json("""{"action":"branches","page":2}"""), json("""{"items":[],"has_more":false}"""))
        val late = linkedMapOf("page" to priorPage).apply { putAll(receipts()) }
        assertEquals(JsonPrimitive("NOT_TESTED"), acceptance(late)[0]["acceptance_state"])
    }

    @Test fun stopReasonDistinguishesReservedCallsFromExhaustionAndMissingEvidence() {
        val records = receipts()
        val noProof = GitHubTestChecklist.checkpoint(task, records, tools, 2).getValue("stage_budget").jsonObject
        assertEquals(JsonPrimitive(0), noProof["proof_pending_criteria"])
        assertEquals(JsonPrimitive(0), noProof["verification_reserve"])
        assertEquals(JsonPrimitive(0), noProof["cleanup_reserve"])
        assertEquals(JsonPrimitive("ACCEPTANCE_EVIDENCE_MISSING"), GitHubIntegrationReport.stopReason(task, records, tools, 2)["code"])
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), GitHubIntegrationReport.stopReason(task, records, tools, 0)["code"])
        val missing = GitHubIntegrationReport.stopReason(task, records, tools, 200)
        assertEquals(JsonPrimitive("ACCEPTANCE_EVIDENCE_MISSING"), missing["code"])
        assertEquals(JsonPrimitive(false), missing["budget_exhausted"])
        val accepted = json("""{"tool_call_limit":100,"acceptance_criteria":["Run targeted tests for this revision."]}""")
        val observedWork = records + (
            "staged" to receipt(
                "staged",
                "github_write",
                json("{}"),
                json("""{"status":"STAGED","stage_id":"staged-proof","committed":false}"""),
                "LOCAL"
            )
            )
        for (remaining in listOf(2, 3)) {
            val budget = GitHubChecklistBudget.checkpoint(observedWork, remaining, acceptedContract = accepted)
            assertEquals(JsonPrimitive(1), budget["proof_pending_criteria"])
            assertEquals(JsonPrimitive(2), budget["verification_reserve"])
            assertEquals(JsonPrimitive(0), budget["cleanup_reserve"])
            val checkpoint = GitHubTestChecklist.checkpoint(task, records, tools, remaining, stageBudget = budget, acceptedContract = accepted)
            val stop = GitHubIntegrationReport.stopReason(task, records, tools, remaining, checkpoint)
            assertEquals(JsonPrimitive(if (remaining == 2) "VERIFICATION_RESERVE_REACHED" else "ACCEPTANCE_EVIDENCE_MISSING"), stop["code"])
        }
    }

    @Test fun optionalInventoryDoesNotMaskMissingCapabilitiesOrIndependentAcceptance() {
        for (missingCapability in listOf(false, true)) {
            val actions = if (missingCapability) arrayOf("status", "branches", "commits") else arrayOf("status", "branches")
            val authorizedTools = tools.map { if (it.name == "github_context") tool(it.name, *actions) else it }
            val records = inventoryReceipts(authorizedTools)
            val requirements = GitHubIntegrationAcceptance.requirements(task, records, authorizedTools)
            assertFalse(GitHubChecklistScope.exhaustive(task))
            assertEquals(!missingCapability, GitHubTestChecklist.capabilitiesComplete(task, records, authorizedTools))
            assertFalse(GitHubTestChecklist.apiComplete(task, records, authorizedTools))
            assertEquals(
                GitHubIntegrationAcceptance.requirements(task, inventoryReceipts(authorizedTools, pending = false), authorizedTools),
                requirements
            )

            val stop = GitHubIntegrationReport.stopReason(task, records, authorizedTools, 200)
            assertEquals(JsonPrimitive(if (missingCapability) "CAPABILITY_PREREQUISITES_MISSING" else "ACCEPTANCE_EVIDENCE_MISSING"), stop["code"])
            // The commit inventory has a validated independent read. It can
            // resume without consuming the optional branch continuation.
            assertEquals(JsonPrimitive("RESUME_UNVERIFIED_REQUIREMENTS"), stop["recovery_action"])
            if (missingCapability) {
                assertEquals(JsonPrimitive(1), stop["independent_read_candidates"])
                val checkpoint = GitHubTestChecklist.checkpoint(task, records, authorizedTools, 200)
                val revoked = GitHubIntegrationReport.stopReason(task, records, emptyList(), 200, checkpoint)
                assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), revoked["recovery_action"])
                assertFalse("independent_read_candidates" in revoked)
            } else {
                assertFalse("independent_read_candidates" in stop)
            }
            assertEquals(JsonPrimitive(1), stop["pending_continuations"])
            assertEquals(requirements, GitHubIntegrationAcceptance.requirements(task, records, authorizedTools))
            val budget = GitHubTestChecklist.checkpoint(task, records, authorizedTools, 2).getValue("stage_budget").jsonObject
            assertEquals(JsonPrimitive(0), budget["proof_pending_criteria"])
            assertEquals(JsonPrimitive(0), budget["verification_reserve"])
            assertEquals(JsonPrimitive(0), budget["cleanup_reserve"])
            assertEquals(stop["code"], GitHubIntegrationReport.stopReason(task, records, authorizedTools, 2)["code"])
            assertEquals(stop["code"], GitHubIntegrationReport.stopReason(task, records, authorizedTools, 1)["code"])
            assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), GitHubIntegrationReport.stopReason(task, records, authorizedTools, 0)["code"])
        }
    }

    @Test fun conditionalCiMutationDoesNotBlockVerifiedRequiredReads() {
        val operations = listOf(tool("github_context", "status"), tool("github_ci", "cancel"))
        val records = mapOf("source" to receipts().getValue("source"))
        val request = "test all tools\n${GitHubIntegrationTestMode.READ_ONLY.marker}"
        val rows = GitHubTestChecklist.rows(records, operations, request).filterIsInstance<JsonObject>()
        val cancellation = rows.single { it["id"] == JsonPrimitive("github_ci:cancel") }
        assertEquals(JsonPrimitive(false), cancellation["required"])
        assertEquals(JsonPrimitive("EXCLUDED_BY_READ_ONLY_MODE"), cancellation["exclusion_reason"])
        assertTrue(GitHubTestChecklist.capabilitiesComplete(request, records, operations))
        assertFalse(GitHubTestChecklist.capabilitiesComplete(request, emptyMap(), operations))
        val generic = GitHubTestChecklist.rows(records, operations, "test all tools").filterIsInstance<JsonObject>()
        assertEquals(JsonPrimitive(true), generic.single { it["id"] == JsonPrimitive("github_ci:cancel") }["required"])
        assertFalse(GitHubTestChecklist.capabilitiesComplete("test all tools", records, operations))
    }

    @Test fun explicitlyRequestedInventoryRemainsAnAcceptanceBlocker() {
        val authorizedTools = tools.map { if (it.name == "github_context") tool(it.name, "status", "branches") else it }
        val records = inventoryReceipts(authorizedTools)
        val request = "$task\nRetrieve all branches."
        assertTrue(GitHubChecklistScope.exhaustive(request))
        assertFalse(GitHubTestChecklist.capabilitiesComplete(request, records, authorizedTools))
        assertFalse(GitHubTestChecklist.apiComplete(request, records, authorizedTools))
        val stop = GitHubIntegrationReport.stopReason(request, records, authorizedTools, 200)
        assertEquals(JsonPrimitive("INVENTORY_CONTINUATION_BLOCKED"), stop["code"])
        assertEquals(JsonPrimitive("RESUME_UNVERIFIED_REQUIREMENTS"), stop["recovery_action"])
        assertEquals(JsonPrimitive(1), stop["pending_continuations"])
    }

    @Test fun jobAndRunIdentifiersKeepObservationGroupsDistinct() {
        val records = (1..2).associate { id -> "job-$id" to receipt("job-$id", "github_ci", json("""{"action":"logs","job_id":$id,"run_id":10}"""), json("{}")) }
        val rows = GitHubTaskCoverage.rows(records)
        assertEquals(2, rows.size)
        assertEquals(setOf(JsonPrimitive("1"), JsonPrimitive("2")), rows.map { it.getValue("job_id") }.toSet())
        assertTrue(rows.all { it["run_id"] == JsonPrimitive("10") })
    }

    @Test fun reportUsesObservedCountsAndKeepsUnknownTransportCountersExplicit() {
        val rendered = GitHubIntegrationReport.render(task, receipts(), tools)
        assertTrue(rendered.contains("2/2 known authorized GitHub tools"))
        assertTrue(rendered.contains("recorded HTTP reads: unknown"))
        assertTrue(rendered.contains("CURRENT_DEVICE_EXECUTION"))
        assertTrue(rendered.contains("MOCKED"))
        assertTrue(rendered.contains("cleanup"))
        assertEquals(
            "Recorded tool receipts: 5; dispatched tool calls: 3; recorded HTTP reads: unknown; mutation requests: unknown",
            rendered.lineSequence().single { it.startsWith("Recorded tool receipts: ") }.substringBefore(". ")
        )
        // Build identities may contain any digits; counter assertions belong to their own metric lines.
        assertEquals(
            "| App source commit | ${BuildConfig.APP_COMMIT} |",
            rendered.lineSequence().single { it.startsWith("| App source commit |") }
        )
        val bounded = GitHubIntegrationReport.render(task, receipts(), tools, 2)
        assertTrue(bounded.contains("Budget remaining: 2"))
        assertTrue(bounded.contains("ACCEPTANCE_EVIDENCE_MISSING"))
        assertFalse(bounded.contains("VERIFICATION_RESERVE_REACHED"))
    }

    @Test fun discoveryCountsCannotBeSuppliedByPayloadAndIncludeOnlyRetainedReceipts() {
        val observed = catalog(0, 2)
        val payload = observed.getValue("result").jsonObject
        val poisonedCounts = JsonObject(observed + ("result" to JsonObject(payload + ("coverage" to json("""{"successful_calls":87,"dispatched_calls":87,"pages":9}""")))))
        val records = mapOf("only-receipt" to poisonedCounts)
        val state = GitHubAuthorizedCatalog.snapshot(records, tools)
        assertEquals(JsonPrimitive(1), state["discovery_calls_observed"])
        assertEquals(JsonPrimitive(1), state["discovery_calls_succeeded"])
        assertEquals(JsonPrimitive(1), state["inventory_pages_verified"])
        assertEquals(JsonPrimitive(false), state["complete"])
        val report = GitHubIntegrationReport.render(task, records, tools)
        assertEquals(
            "Discovery: 1/1 retained calls succeeded; 1 version-bound pages verified",
            report.lineSequence().single { it.startsWith("Discovery: ") }.substringBefore(". ")
        )
        assertEquals(
            "Recorded tool receipts: 1; dispatched tool calls: 0; recorded HTTP reads: unknown; mutation requests: unknown",
            report.lineSequence().single { it.startsWith("Recorded tool receipts: ") }.substringBefore(". ")
        )
    }

    @Test fun staleCatalogOffersOneExactReadRestartWithoutAuthorityChanges() {
        fun stale(id: String) = JsonObject(receipt(id, GitHubAuthorizedCatalog.TOOL, json("""{"inventory_cursor":0,"inventory_version":"1"}"""), json("""{"schema":"tools.inventory-restart.v1","error_code":"STALE_INVENTORY","permissions_changed":false,"restart_offered":true,"correction_call":{"tool":"discover_available_tools","arguments":{}}}"""), "LOCAL") + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("STALE_INVENTORY")))
        val records = linkedMapOf("bad-first" to stale("bad-first"))
        val next = requireNotNull(GitHubAuthorizedCatalog.next(tools, records))
        assertEquals(JsonObject(emptyMap()), next.arguments)
        assertTrue(next.callId.startsWith("catalog-restart-"))
        records["bad-second"] = stale("bad-second")
        assertNull(GitHubAuthorizedCatalog.next(tools, records))
    }
}
