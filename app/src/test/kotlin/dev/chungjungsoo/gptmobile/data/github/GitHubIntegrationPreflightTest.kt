package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationPreflightTest {
    private val sha = "a".repeat(40)
    private val task = "Test all authorized GitHub integration tools"
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun tool(name: String, vararg actions: String) = AgentToolDefinition(name, name, json("""{"properties":{"action":{"enum":${JsonArray(actions.map(::JsonPrimitive))}}}}"""))
    private fun receipt(id: String, tool: String, arguments: String, result: String): JsonObject = json("""{"receipt_id":"$id","binding":"task","repository":"owner/repo","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"$tool","arguments":$arguments,"result":$result}""")
    private val source get() = receipt("source", "github_context", """{"action":"status"}""", """{"branch":"main","commit_sha":"$sha","repository":{"full_name":"owner/repo","default_branch":"main","private":true,"topics":["gpt-mobile-integration-fixtures"]}}""")
    private val tools get() = listOf(tool("github_context", "status"), tool("github_commit", "branch", "delete_branch"), tool("github_issue", "list", "create"), tool("github_pr", "merge"))
    private val approval get() = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.AUTO_APPROVE, "task", "owner/repo", "main", json("{}"))
    private fun rows(mode: GitHubIntegrationTestMode) = GitHubTestChecklist.rows(mapOf("source" to source), tools, "$task\n${mode.marker}", approval).map { it.jsonObject }

    @Test fun selectedModesHaveSeparateActiveDenominatorsAndRetainTheWholeCatalog() {
        val readonly = rows(GitHubIntegrationTestMode.READ_ONLY)
        assertEquals(6, readonly.size)
        assertEquals(2, readonly.count { it["required"] == JsonPrimitive(true) })
        assertTrue(readonly.filter { it["test_lane"] != JsonPrimitive("READ_ONLY") }.all { it["status"] == JsonPrimitive("NOT_REQUESTED") && it["exclusion_reason"] != null })
        val fixture = rows(GitHubIntegrationTestMode.FIXTURE)
        assertEquals(5, fixture.count { it["required"] == JsonPrimitive(true) })
        assertEquals(3, fixture.count { it["test_lane"] == JsonPrimitive("FIXTURE") })
        assertEquals(JsonPrimitive("FIXTURE"), fixture.single { it["id"] == JsonPrimitive("github_issue:create") }["test_lane"])
        val mutations = rows(GitHubIntegrationTestMode.MUTATION)
        assertEquals(5, mutations.count { it["required"] == JsonPrimitive(true) })
        assertEquals(JsonPrimitive("EXCLUDED_PROTECTED_RESOURCE_MODE_REQUIRED"), mutations.single { it["id"] == JsonPrimitive("github_pr:merge") }["exclusion_reason"])
        assertEquals(6, rows(GitHubIntegrationTestMode.PROTECTED_RESOURCE).count { it["required"] == JsonPrimitive(true) })
    }

    @Test fun exactMutationModeCannotCreateFixturesUnderAnUnrelatedAutomaticPolicy() {
        val selected = "$task\n${GitHubIntegrationTestMode.MUTATION.marker}"
        val writesOnly = tools.filter { it.name != "github_issue" }
        assertNull(GitHubTestChecklist.nextCall(selected, writesOnly, mapOf("source" to source), 100, approval))
        val checkpoint = GitHubTestChecklist.checkpoint(selected, mapOf("source" to source), writesOnly, 100, approval)
        val preparation = checkpoint.getValue("preparation").jsonObject
        assertEquals(JsonPrimitive(false), preparation["owned_fixture_creation_admissible"])
        assertEquals(JsonPrimitive("AWAITING_EXACT_APPROVAL"), preparation.getValue("fixture_approval_plan").jsonObject["approval_state"])
    }

    @Test fun fixtureCiNamesMissingDedicatedWorkflowAndDefinitionWhileReadonlyExcludesIt() {
        val available = listOf(
            tool("github_context", "status"),
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci"),
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_read"),
            AgentToolDefinition("github_watch_checks", "Bounded check observation", json("""{"type":"object"}"""))
        )
        fun dispatch(mode: GitHubIntegrationTestMode, records: Map<String, JsonObject>) = GitHubTestChecklist.rows(records, available, "$task\n${mode.marker}", approval)
            .map { it.jsonObject }.single { it["id"] == JsonPrimitive("github_ci:dispatch") }
        val records = mapOf("source" to source)
        assertEquals(JsonPrimitive("DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_REQUIRED"), dispatch(GitHubIntegrationTestMode.FIXTURE, records)["blocker_code"])
        assertEquals(JsonPrimitive("BLOCKED"), dispatch(GitHubIntegrationTestMode.FIXTURE, records)["status"])
        val absent = receipt("absent", "github_ci", """{"action":"workflows","page":1,"per_page":100,"verify_live":true}""", """{"workflows":[],"has_more":false}""")
        assertEquals(JsonPrimitive("DEDICATED_FIXTURE_WORKFLOW_REQUIRED"), dispatch(GitHubIntegrationTestMode.FIXTURE, records + ("absent" to absent))["blocker_code"])
        val registration = receipt("workflows", "github_ci", """{"action":"workflows"}""", """{"workflows":[{"id":73,"path":".github/workflows/integration-test.yml","state":"active"}]}""")
        assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_DEFINITION_REQUIRED"), dispatch(GitHubIntegrationTestMode.FIXTURE, records + ("workflows" to registration))["blocker_code"])
        val readonly = dispatch(GitHubIntegrationTestMode.READ_ONLY, records)
        assertEquals(JsonPrimitive("NOT_REQUESTED"), readonly["status"])
        assertEquals(JsonPrimitive(false), readonly["required"])
    }

    @Test fun readIdentifierBecomesRunnableOnlyAfterItsOwnInventorySuppliesIt() {
        val selected = "$task\n${GitHubIntegrationTestMode.READ_ONLY.marker}"
        val issueTool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_issue")
        val available = listOf(tool("github_context", "status"), issueTool)
        fun nodes(records: Map<String, JsonObject>) = GitHubTestChecklist.checkpoint(selected, records, available, 100).getValue("preparation").jsonObject
            .getValue("dependency_plan").jsonObject.getValue("nodes").jsonArray.map { it.jsonObject }
        val before = nodes(mapOf("source" to source))
        assertEquals(JsonPrimitive("READY_NOW"), before.single { it["capability"] == JsonPrimitive("github_issue:list") }["readiness"])
        val contextBefore = before.single { it["capability"] == JsonPrimitive("github_issue:context") }
        assertEquals(JsonPrimitive("REQUIRES_READ_IDENTIFIER"), contextBefore["readiness"])
        assertTrue(contextBefore.getValue("depends_on").jsonArray.contains(JsonPrimitive("github_issue:list")))
        val inventory = receipt("issue-list", "github_issue", """{"action":"list","state":"all"}""", """{"issues":[{"number":42}],"has_more":false}""")
        val ready = nodes(mapOf("source" to source, "issue-list" to inventory)).single { it["capability"] == JsonPrimitive("github_issue:context") }
        assertEquals(JsonPrimitive("READY_NOW"), ready["readiness"])
        assertEquals(JsonPrimitive(42), ready.getValue("next_call").jsonObject.getValue("arguments").jsonObject["issue_number"])
        val pullOnly = json(inventory.toString().replace("\"number\":42", "\"number\":42,\"pull_request\":{}"))
        assertEquals(JsonPrimitive("REQUIRES_READ_IDENTIFIER"), nodes(mapOf("source" to source, "issue-list" to pullOnly)).single { it["capability"] == JsonPrimitive("github_issue:context") }["readiness"])
    }

    @Test fun initialInventoryReadinessAndReadCountsMatchTheDispatchRecipe() {
        val selected = "$task\n${GitHubIntegrationTestMode.READ_ONLY.marker}"
        val available = listOf(tool("github_context", "status", "branches"))
        for (records in listOf(emptyMap(), mapOf("source" to source))) {
            val next = requireNotNull(GitHubTestChecklist.nextCall(selected, available, records, 100))
            val plan = GitHubTestChecklist.checkpoint(selected, records, available, 100).getValue("preparation").jsonObject
            val reads = plan.getValue("ready_reads").jsonArray.map { it.jsonObject }
            assertEquals(JsonPrimitive(reads.size), plan["ready_read_count"])
            assertTrue(reads.any { it["tool"] == JsonPrimitive(next.name) && it["arguments"] == next.arguments })
            val node = plan.getValue("dependency_plan").jsonObject.getValue("nodes").jsonArray.map { it.jsonObject }
                .single { it["capability"] == JsonPrimitive("github_context:${next.arguments["action"]?.let { value -> (value as JsonPrimitive).content }}") }
            assertEquals(JsonPrimitive("READY_NOW"), node["readiness"])
        }
    }

    @Test fun completeReadTraversalPrecedesNewFixtureCreation() {
        val next = json("""{"tool":"github_issue","arguments":{"action":"list","state":"all","page":2,"per_page":100}}""")
        val inventory = receipt("issue-list", "github_issue", """{"action":"list","state":"all","page":1,"per_page":100}""", """{"issues":[{"number":42}],"has_more":true,"continuation_call":$next}""")
        val selected = "$task\n${GitHubIntegrationTestMode.FIXTURE.marker}"
        val available = listOf(tool("github_context", "status"), tool("github_commit", "branch", "delete_branch"), tool("github_issue", "list"))
        val call = GitHubTestChecklist.nextCall(selected, available, mapOf("source" to source, "issue-list" to inventory), 100, approval)
        assertEquals("github_issue", call?.name)
        assertEquals(next["arguments"], call?.arguments)
    }

    @Test fun exactLifecycleApprovalIsStableAndChangesWithItsTargetOrSourceRevision() {
        val branch = "codex-self-test/" + "b".repeat(20)
        val arguments = json("""{"action":"branch","branch":"$branch","from_branch":"main","expected_head_sha":"$sha","select_created_branch":false,"fixture_plan":"content_v1"}""")
        val proposal = ProviderEvent.ToolCall("proposal", "github_commit", arguments)
        fun plan(args: JsonObject = arguments, record: JsonObject = source) = GitHubIntegrationPreflight.fixtureApprovalPlan(task, record, proposal.copy(arguments = args), json("""{"state":"CONDITIONAL"}"""))
        val original = plan()
        assertEquals(original, json(original.toString()))
        assertEquals(original["plan_id"], plan()["plan_id"])
        assertEquals(JsonPrimitive("owner/repo"), original["repository"])
        assertEquals(JsonPrimitive(branch), original["target_branch"])
        assertEquals(JsonPrimitive("AWAITING_EXACT_APPROVAL"), original["approval_state"])
        assertEquals(JsonPrimitive(false), original["selection_is_approval"])
        assertEquals(JsonPrimitive(false), original["default_branch_write_planned"])
        assertEquals(5, original.getValue("operations").jsonArray.size)
        assertTrue(original.getValue("operations").toString().contains("phase: created"))
        assertTrue(original.getValue("operations").toString().contains("phase: staged"))
        assertEquals(JsonArray(listOf(JsonPrimitive(GitHubOwnedFixtures.path(branch)))), original["changed_files"])
        assertNotEquals(original["plan_id"], plan(JsonObject(arguments + ("expected_head_sha" to JsonPrimitive("c".repeat(40)))))["plan_id"])
        assertNotEquals(original["plan_id"], plan(record = JsonObject(source + ("repository" to JsonPrimitive("other/repo"))))["plan_id"])
    }

    @Test fun exhaustedBudgetCannotAdvertiseAnExecutableReadRecipe() {
        val capabilities = JsonArray(listOf(json("""{"id":"github_issue:list","required":true,"fixture_state":"NOT_APPLICABLE","next_call":{"tool":"github_issue","arguments":{"action":"list"}},"readiness":{"authorization_state":"AUTHORIZED"}}""")))
        val revision = GitHubIntegrationRunContext.snapshot(mapOf("source" to source))
        val plan = GitHubIntegrationPreflight.snapshot(task, capabilities, revision, false, null)
        val row = plan.getValue("nodes").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("PAUSED_BY_ACCEPTED_BUDGET"), row["readiness"])
        assertNull(row["next_call"])
        assertEquals(JsonPrimitive(0), plan["ready_count"])
    }

    @Test fun invalidatedRevisionCannotAdvertisePreviousResponsesAsVerified() {
        val capabilities = JsonArray(listOf(json("""{"id":"github_issue:list","required":true,"status":"PASSED","fixture_state":"NOT_APPLICABLE"}""")))
        val plan = GitHubIntegrationPreflight.snapshot(task, capabilities, json("""{"state":"INVALIDATED"}"""), true, null)
        val row = plan.getValue("nodes").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("REQUIRES_NEW_REVISION"), row["readiness"])
        assertEquals(JsonPrimitive(false), row["execution_verified"])
        assertNull(row["next_call"])
    }

    @Test fun missingCatalogEntryAndLocalAuthPreflightAreNotExplicitAuthorizationDenials() {
        val failed = JsonObject(source + mapOf("success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(false), "error_code" to JsonPrimitive("AUTH_REQUIRED")))
        val row = GitHubTestChecklist.rows(mapOf("rejected" to failed), listOf(tool("github_context", "status")), task).single().jsonObject
        assertEquals(JsonPrimitive("UNVERIFIED"), row.getValue("readiness").jsonObject["authorization_state"])
        assertEquals(JsonPrimitive(false), row.getValue("readiness").jsonObject["tested"])
        val denied = JsonObject(failed + ("error_code" to JsonPrimitive("PERMISSION_DENIED")))
        val actualDenial = GitHubTestChecklist.rows(mapOf("denied" to denied), listOf(tool("github_context", "status")), task).single().jsonObject
        assertEquals(JsonPrimitive("DENIED"), actualDenial.getValue("readiness").jsonObject["authorization_state"])
        val history = GitHubTestChecklist.rows(mapOf("source" to source), listOf(tool("github_issue", "list")), task).map { it.jsonObject }.single { it["id"] == JsonPrimitive("github_context:status") }
        assertEquals(JsonPrimitive("NOT_ADVERTISED"), history.getValue("readiness").jsonObject["authorization_state"])
        assertFalse(history.getValue("readiness").jsonObject["authorization_state"] == JsonPrimitive("DENIED"))
    }
}
