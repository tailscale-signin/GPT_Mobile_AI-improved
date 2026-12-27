package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadOnlyAcceptanceTest {
    private val sha = "a".repeat(40)

    // Retained contracts from before explicit representative selection retain their full denominator.
    private val task = GitHubFixtureTestMode.EXISTING_READ_ONLY.prompt(GitHubWorkflowPreset.selected("test_integration").prompt())
        .lineSequence().filterNot { it.startsWith("[github-integration-sample:") }.joinToString("\n")
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun tool(name: String, vararg actions: String) = AgentToolDefinition(name, name, json("""{"properties":{"action":{"enum":${JsonArray(actions.map(::JsonPrimitive))}}}}"""))
    private fun tools(branches: Boolean = false) = listOf(
        tool("github_context", *if (branches) arrayOf("status", "branches") else arrayOf("status")),
        tool("github_commit", "branch", "delete_branch"),
        AgentToolDefinition(GitHubAuthorizedCatalog.TOOL, "Catalog", json("""{"properties":{"inventory_cursor":{"type":"integer"},"inventory_version":{"type":"string"},"names":{"type":"array","items":{"type":"string"}}}}"""))
    )
    private fun record(id: String, tool: AgentToolDefinition, arguments: JsonObject, result: JsonObject, live: Boolean = true) = buildJsonObject {
        put("receipt_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", true)
        put("dispatched", live)
        put("evidence_origin", if (live) "LIVE" else "LOCAL")
        put("observed_at_ms", 1000)
        put("api_version", "2026-03-10")
        put("tool_schema_sha256", GitHubEvidenceBook.digest(tool.inputSchema.toString()))
        put(GitHubPolicyReadRecovery.AUTHORITY, "b".repeat(64))
        put("tool", tool.name)
        put("arguments", arguments)
        put("result", result)
    }

    private fun records(available: List<AgentToolDefinition>) = linkedMapOf(
        "catalog" to record(
            "catalog",
            available.single { it.name == GitHubAuthorizedCatalog.TOOL },
            json("{}"),
            buildJsonObject {
                put("inventory_version", "version-1")
                put("authorized_tool_count", available.size)
                put("inventory_offset", 0)
                put("returned", available.size)
                put("has_more", false)
                put(
                    "authorized_inventory",
                    JsonArray(
                        available.map { item ->
                            buildJsonObject {
                                put("name", item.name)
                                put("schema_fingerprint", GitHubEvidenceBook.digest(item.inputSchema.toString()))
                            }
                        }
                    )
                )
            },
            false
        ),
        "source" to record("source", available.first(), json("""{"action":"status"}"""), json("""{"branch":"main","commit_sha":"$sha","repository":{"full_name":"owner/repo","default_branch":"main"}}"""))
    )

    private fun checkpoint(available: List<AgentToolDefinition>, observations: Map<String, JsonObject>) = GitHubTestChecklist.checkpoint(task, observations, available, 100)
    private fun criteria(value: JsonObject) = value.getValue("requirements").jsonArray.map { it.jsonObject }.associateBy { (it.getValue("requirement") as JsonPrimitive).content }

    @Test fun declaredSampleCanPassWhileUnselectedReadsRemainUntestedAndMissingSelectedToolsBlock() {
        val available = tools(branches = true)
        val sample = task + "\n" + GitHubRepresentativeScope.marker(4)
        val observed = GitHubTestChecklist.checkpoint(sample, records(available), available, 4)
        assertEquals(JsonPrimitive("PASS"), criteria(observed).getValue(GitHubReadOnlyAcceptance.INSPECTION)["acceptance_state"])
        val rows = observed.getValue("capabilities").jsonArray.map { it.jsonObject }
        val branches = rows.single { it["id"] == JsonPrimitive("github_context:branches") }
        assertEquals(JsonPrimitive(false), branches["required"])
        assertFalse(branches["status"] == JsonPrimitive("PASSED"))
        assertEquals(JsonPrimitive(false), observed["full_inventory_claim"])
        val broader = GitHubTestChecklist.checkpoint(task + "\n" + GitHubRepresentativeScope.marker(10), records(available), available, 10)
        assertFalse(criteria(broader).getValue(GitHubReadOnlyAcceptance.INSPECTION)["acceptance_state"] == JsonPrimitive("PASS"))
        val missing = broader.getValue("capabilities").jsonArray.map { it.jsonObject }.single { it["id"] == JsonPrimitive("github_context:repository") }
        assertEquals(JsonPrimitive(true), missing["required"])
        assertFalse(missing["status"] == JsonPrimitive("PASSED"))
    }

    @Test fun representativeRevisionReadsUseTheAcceptedCommitDespiteAnAvailablePullList() {
        fun revisionTool(name: String, action: String) = AgentToolDefinition(
            name,
            name,
            json("""{"properties":{"action":{"enum":["status","$action"]},"commit_sha":{"type":"string"},"per_page":{"type":"integer"}}}""")
        )
        for ((name, action) in listOf("github_context" to "checks", "github_ci" to "runs")) {
            val selected = if (name == "github_context") {
                listOf(revisionTool(name, action)) + tools().drop(1)
            } else {
                tools() + revisionTool(name, action)
            }
            val available = selected + tool("github_pr", "list")
            val sample = task + "\n" + GitHubRepresentativeScope.marker(32)
            val other = "b".repeat(40)
            val listed = record(
                "unselected-pr",
                available.last(),
                json("""{"action":"list"}"""),
                json("""{"pull_requests":[{"number":17,"state":"open","head_sha":"$other"}],"has_more":false}""")
            )
            val observed = records(available)
            val stalePage = json("""{"tool":"$name","arguments":{"action":"$action","commit_sha":"$other","page":2}}""")
            val stale = record(
                "old-head",
                available.single { it.name == name },
                json("""{"action":"$action","commit_sha":"$other"}"""),
                json("""{"commit_sha":"$other","has_more":true,"continuation_call":$stalePage}""")
            )
            for (mode in GitHubIntegrationExecutionMode.entries) {
                val request = mode.prompt(sample)
                val history = observed + ("unselected-pr" to listed) + ("old-head" to stale)
                val row = GitHubTestChecklist.rows(history, available, request).single { it.jsonObject["id"] == JsonPrimitive("$name:$action") }.jsonObject
                assertFalse(row["status"] == JsonPrimitive("PASSED"))
                assertFalse(GitHubPaginationConformance.required(request, stalePage, history.values.toList()))
                for (read in listOf(
                    GitHubTestChecklist.nextCall(request, available, observed, 32),
                    GitHubTestChecklist.nextIndependentRead(request, available, history, 32),
                    GitHubTestChecklist.schedule(request, available, available, history, 32).read
                )) {
                    requireNotNull(read) { "Expected $name:$action in $mode" }
                    assertEquals(name, read.name)
                    assertEquals(JsonPrimitive(action), read.arguments["action"])
                    assertEquals(JsonPrimitive(sha), read.arguments["commit_sha"])
                    assertFalse("page" in read.arguments)
                }
                assertEquals(null, GitHubTestChecklist.nextCall(request, available, history, 0))
            }
        }
    }

    @Test fun completedReadOnlyPresetCanPassWithoutCreatingAnyFixture() {
        val available = tools()
        val observed = checkpoint(available, records(available))
        val rows = criteria(observed)
        assertEquals(5, rows.size)
        assertTrue(rows.toString(), rows.values.all { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(JsonPrimitive(true), observed.getValue("acceptance_ledger").jsonObject["completion_verified"])
        assertTrue(observed.getValue("capabilities").jsonArray.map { it.jsonObject }.filter { it["test_lane"] == JsonPrimitive("FIXTURE") }.all { it["required"] == JsonPrimitive(false) })
        assertTrue(GitHubSelfTestFixtures.checkpoint(records(available)).isEmpty())
    }

    @Test fun catalogOnlyAndNoObservationCannotPassTheInspectionContract() {
        val available = tools()
        for (observations in listOf(emptyMap(), records(available).filterKeys { it == "catalog" })) {
            val rows = criteria(checkpoint(available, observations))
            for (criterion in listOf(GitHubReadOnlyAcceptance.INSPECTION, GitHubReadOnlyAcceptance.SCOPE, GitHubReadOnlyAcceptance.PRESERVATION)) {
                assertFalse(rows.getValue(criterion).toString(), rows.getValue(criterion)["acceptance_state"] == JsonPrimitive("PASS"))
            }
        }
    }

    @Test fun savedContinuationDoesNotCompleteRequiredTraversalUntilItsPageArrives() {
        val available = tools(branches = true)
        val observations = records(available)
        observations["branches-1"] = record("branches-1", available.first(), json("""{"action":"branches","page":1}"""), json("""{"items":[{"name":"main","commit":{"sha":"$sha"}}],"has_more":true,"continuation_call":{"tool":"github_context","arguments":{"action":"branches","page":2}}}"""))
        val pending = checkpoint(available, observations)
        assertEquals(JsonPrimitive("PASS"), criteria(pending).getValue(GitHubReadOnlyAcceptance.PRESERVATION)["acceptance_state"])
        assertEquals(JsonPrimitive("CONTINUATION_REQUIRED"), criteria(pending).getValue(GitHubReadOnlyAcceptance.INSPECTION)["blocker_code"])
        assertEquals(JsonPrimitive(false), pending.getValue("acceptance_ledger").jsonObject["completion_verified"])
        observations["branches-2"] = record("branches-2", available.first(), json("""{"action":"branches","page":2}"""), json("""{"items":[],"has_more":false}"""))
        val complete = checkpoint(available, observations)
        assertEquals(JsonPrimitive("PASS"), criteria(complete).getValue(GitHubReadOnlyAcceptance.INSPECTION)["acceptance_state"])
        assertEquals(JsonPrimitive(true), complete.getValue("acceptance_ledger").jsonObject["completion_verified"])
    }

    @Test fun changedRevisionAndMissingReceiptIdentityDoNotEarnInspectionCredit() {
        val available = tools()
        val original = records(available)
        val changed = LinkedHashMap(original).apply {
            put("later", record("later", available.first(), json("""{"action":"status"}"""), json("""{"branch":"main","commit_sha":"${"c".repeat(40)}","repository":{"default_branch":"main"}}""")))
        }
        val missingIdentity = LinkedHashMap(original).apply { put("source", JsonObject(getValue("source") - "tool_schema_sha256")) }
        for (observations in listOf(changed, missingIdentity)) {
            assertFalse(criteria(checkpoint(available, observations)).getValue(GitHubReadOnlyAcceptance.INSPECTION)["acceptance_state"] == JsonPrimitive("PASS"))
        }
    }

    @Test fun unexpectedlyDispatchedMutationCannotBeHiddenByReadOnlyExclusions() {
        val available = tools()
        val observations = records(available).apply {
            put("write", record("write", available[1], json("""{"action":"branch","branch":"codex-self-test/${"d".repeat(20)}","from_branch":"main","expected_head_sha":"$sha"}"""), json("""{"created":true,"receipt_verified":true,"head_sha":"$sha"}""")))
        }
        val rows = criteria(checkpoint(available, observations))
        for (criterion in listOf(GitHubReadOnlyAcceptance.INSPECTION, GitHubReadOnlyAcceptance.SCOPE, GitHubReadOnlyAcceptance.PRESERVATION)) {
            assertFalse(rows.getValue(criterion)["acceptance_state"] == JsonPrimitive("PASS"))
        }
    }

    @Test fun missingReadIdentifierRemainsBlockedWithoutDemandingAWrittenFixture() {
        val available = tools() + tool("github_ci", "logs")
        val observed = checkpoint(available, records(available))
        val row = criteria(observed).getValue(GitHubReadOnlyAcceptance.INSPECTION)
        assertFalse(row["acceptance_state"] == JsonPrimitive("PASS"))
        assertFalse(row["blocker_code"] == JsonPrimitive("OWNED_FIXTURE_REQUIRED"))
        assertEquals(JsonPrimitive("PASS"), criteria(observed).getValue(GitHubReadOnlyAcceptance.SCOPE)["acceptance_state"])
    }
}
