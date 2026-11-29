package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubIntegrationClassificationTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun initialClassificationRequiresRepositoryEvidenceAndSurvivesRestartWithoutChangingApproval() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val tools = listOf(
            AgentToolDefinition("github_context", "Status", json("""{"properties":{"action":{"const":"status"}}}""")),
            AgentToolDefinition("github_commit", "Create owned branch", json("""{"properties":{"action":{"enum":["branch","delete_branch"]}}}"""))
        )
        val catalog = buildJsonObject {
            put("receipt_id", "catalog")
            put("binding", "task")
            put("repository", "owner/repo")
            put("trusted", true)
            put("success", true)
            put("tool", GitHubAuthorizedCatalog.TOOL)
            put("arguments", json("{}"))
            put(
                "result",
                buildJsonObject {
                    put("inventory_version", "test-catalog")
                    put("authorized_tool_count", tools.size)
                    put("inventory_offset", 0)
                    put("returned", tools.size)
                    put("has_more", false)
                    put(
                        "authorized_inventory",
                        JsonArray(
                            tools.map { tool ->
                                buildJsonObject {
                                    put("name", tool.name)
                                    put("schema_fingerprint", GitHubEvidenceBook.digest(tool.inputSchema.toString()))
                                }
                            }
                        )
                    )
                }
            )
        }
        fun book(mode: GitHubDecisionMode = GitHubDecisionMode.AUTO_APPROVE) = GitHubEvidenceBook(
            binding = "task",
            repository = "owner/repo",
            branch = "main",
            trustedTools = tools.map { it.name }.toSet(),
            fixtureDecisionMode = mode,
            runtimeIdentity = { json("{}") },
            load = { saved[it] },
            save = { id, value -> saved[id] = json(value.toString()) }
        )
        val initial = book()
        val approval = initial.fixtureApprovalPreflight()
        val approvedBytes = saved.values.single()
        val result = initial.classifyBeforeAcquisition("Test all GitHub integration tools\n${GitHubIntegrationTestMode.FIXTURE.marker}", tools, mapOf("catalog" to catalog), approval)
        val classification = result.getValue("capability_classification").jsonObject
        val states = classification.getValue("states").jsonObject
        assertEquals(JsonPrimitive("READY"), states["github_context:status"])
        assertEquals(JsonPrimitive("LIVE_EVIDENCE_REQUIRED"), states["github_commit:branch"])
        assertFalse(states["github_commit:branch"] == JsonPrimitive("READY"))
        assertEquals(JsonPrimitive(false), classification.getValue("dependency_plan").jsonObject["mode_selection_grants_approval"])
        assertEquals(approvedBytes, saved.getValue("fixture_preflight_" + GitHubEvidenceBook.digest("task").take(24)))
        assertEquals(result, book(GitHubDecisionMode.ASK).fixtureApprovalPreflight())
    }
}
