package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scheduling starts with planner-issued candidates; it cannot grant graph preparation or replay permission. */
class GitHubChecklistGraphScheduleTest {
    private val graph = AgentToolDefinition(
        "repository_graph__github_api",
        "Graph",
        json("""{"type":"object","required":["action"],"properties":{"action":{"type":"string","enum":["status","index","note","provider"]},"map_source":{"type":"string","enum":["phone","gateway"]},"options":{"type":"object"}},"additionalProperties":false}""")
    )
    private val release = AgentToolDefinition(
        "github_release__github_api",
        "Release",
        json("""{"type":"object","required":["action"],"properties":{"action":{"type":"string","enum":["list","tags"]}},"additionalProperties":false}""")
    )
    private val directory = AgentToolDefinition(
        "discover_available_tools",
        "Discover",
        json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}""")
    )
    private val authorized = listOf(graph, release, directory)
    private val index = ProviderEvent.ToolCall("graph-preparation-bound", graph.name, json("""{"action":"index","map_source":"phone"}"""))
    private val tags = ProviderEvent.ToolCall("tags", release.name, json("""{"action":"tags"}"""))

    @Test fun breadthEvidenceIsScopedToTheExactToolAndQuery() {
        val first = json("""{"action":"list","state":"open","page":1,"per_page":30}""")
        val observation = receipt(release.name, first)
        assertTrue(GitHubChecklistSchedule.sameInitialRead(observation, release.name, json("""{"action":"list","state":"open","per_page":100}""")))
        assertFalse(GitHubChecklistSchedule.sameInitialRead(observation, release.name, json("""{"action":"list","state":"closed"}""")))
        assertFalse(GitHubChecklistSchedule.sameInitialRead(observation, "github_release__other", first))
        assertTrue(GitHubChecklistSchedule.sameInitialRead(observation, release.name, first, "OWNER/REPO"))
        assertFalse(GitHubChecklistSchedule.sameInitialRead(observation, release.name, first, "other/repo"))
        val later = receipt(release.name, json("""{"action":"list","state":"open","page":2}"""))
        assertFalse(GitHubChecklistSchedule.sameInitialRead(later, release.name, first))
    }

    @Test fun newlyAcquiredGraphPreparationRunsBeforeAnotherActionSchemaDisplacesIt() {
        for (action in listOf(null, "index")) {
            val receipts = linkedMapOf(
                "release-schema" to acquired(release.name, "list"),
                "graph-schema" to acquired(graph.name, action)
            )
            val plan = select(receipts, listOf(tags, index), listOf(directory, requireNotNull(GitHubActionSchema.project(graph, "index"))))
            assertEquals(index, plan.next)
            assertEquals(JsonPrimitive("ACQUIRED_SCHEMA_PREPARATION"), plan.snapshot["selection_reason"])
            assertFalse(GitHubAuthorizationBoundary.isReplayableRead(index.name, index.arguments))
            assertTrue(GitHubAuthorizationBoundary.isLocalGraphIndexing(index.name, index.arguments))
            val projected = GitHubConformanceAdmissionDiagnostics.project(
                buildJsonObject {
                    put("schema", "github.conformance-admission.v1")
                    put("plan_current", true)
                    put("readiness_is_execution_proof", false)
                    put("selection_reason", plan.snapshot.getValue("selection_reason"))
                    put("selected_next_call", plan.snapshot.getValue("next_call"))
                }
            )
            assertEquals(plan.snapshot["selection_reason"], projected?.get("selection_reason"))
            assertNotNull(GitHubConformanceAdmissionDiagnostics.retained(projected))
        }
    }

    @Test fun displacedSingleNameGraphDiscoveryGetsOneExactActionAcquisition() {
        val receipts = linkedMapOf("graph-schema" to acquired(graph.name))
        assertNull(select(receipts).next)
        receipts["release-schema"] = acquired(release.name, "tags")
        val recovered = requireNotNull(select(receipts).next)
        assertEquals(directory.name, recovered.name)
        assertEquals(discoveryArguments(graph.name, "index"), recovered.arguments)
        assertEquals(recovered, select(receipts).next)
        receipts["graph-exact"] = receipt(directory.name, recovered.arguments)
        assertNull(select(receipts).next)
        assertEquals(index, select(receipts, advertised = listOf(directory, graph)).next)
    }

    @Test fun exactGraphSchemaCanBeReacquiredOnceAfterBoundOperationalProgress() {
        val receipts = linkedMapOf("graph-exact" to acquired(graph.name, "index"))
        assertNull(select(receipts).next)
        receipts["release-read"] = receipt(release.name, tags.arguments)
        val recovered = requireNotNull(select(receipts).next)
        assertEquals(discoveryArguments(graph.name, "index"), recovered.arguments)
        assertFalse(recovered.callId == "checklist-discovery-" + GitHubEvidenceBook.digest(recovered.arguments.toString()).take(20))
        assertEquals(recovered, select(receipts).next)
        receipts["graph-reacquired"] = receipt(directory.name, recovered.arguments)
        assertNull(select(receipts).next)
        assertEquals(index, select(receipts, advertised = listOf(directory, graph)).next)
    }

    @Test fun foreignUntrustedOrFailedProgressCannotReopenTheGraphSchema() {
        val good = receipt(release.name, tags.arguments)
        val variants = listOf(
            JsonObject(good + ("binding" to JsonPrimitive("another-task"))),
            JsonObject(good + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(good + ("branch" to JsonPrimitive("other-branch"))),
            JsonObject(good + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(good + ("trusted" to JsonPrimitive(false))),
            JsonObject(good + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(good + ("success" to JsonPrimitive(false))),
            JsonObject(good + ("tool" to JsonPrimitive("github_release__another_connection"))),
            receipt(graph.name, json("""{"action":"note"}"""))
        )
        for (progress in variants) {
            val receipts = linkedMapOf("graph-exact" to acquired(graph.name, "index"), "other" to progress)
            assertNull(progress.toString(), select(receipts, tools = authorized + release.copy(name = "github_release__another_connection")).next)
        }
        val foreignDiscovery = JsonObject(acquired(release.name, "tags") + ("binding" to JsonPrimitive("another-task")))
        assertNull(select(linkedMapOf("graph-broad" to acquired(graph.name), "foreign-schema" to foreignDiscovery)).next)
    }

    @Test fun consumedGraphPreparationDoesNotKeepAcquiredPriorityOrBecomeReplayable() {
        for (success in listOf(true, false)) {
            val continuation = index.copy(callId = "graph-next-page", arguments = json("""{"action":"index","map_source":"phone","options":{"index_cursor":"next-cursor"}}"""))
            val receipts = linkedMapOf(
                "release-schema" to acquired(release.name, "list"),
                "graph-schema" to acquired(graph.name, "index"),
                "graph-used" to JsonObject(receipt(graph.name, index.arguments) + ("success" to JsonPrimitive(success)))
            )
            val plan = select(receipts, listOf(tags, continuation), listOf(directory, graph))
            assertEquals(directory.name, plan.next?.name)
            assertEquals(discoveryArguments(release.name, "tags"), plan.next?.arguments)
            assertFalse(GitHubAuthorizationBoundary.isReplayableRead(continuation.name, continuation.arguments))
        }
    }

    @Test fun graphWritesDoNotReceivePreparationPriority() {
        for (action in listOf("note", "provider")) {
            val write = index.copy(arguments = json("""{"action":"$action"}"""))
            val receipts = linkedMapOf(
                "release-schema" to acquired(release.name, "list"),
                "graph-schema" to acquired(graph.name, action)
            )
            val plan = select(receipts, listOf(tags, write), listOf(directory, graph))
            assertEquals(directory.name, plan.next?.name)
            assertEquals(discoveryArguments(release.name, "tags"), plan.next?.arguments)
        }
    }

    @Test fun graphPriorityPreservesAuthorizationArgumentsAndAcquisitionReserves() {
        val receipts = mapOf("graph-schema" to acquired(graph.name, "index"))
        assertNull(select(receipts, tools = listOf(release, directory), advertised = listOf(graph, directory)).next)
        assertNull(select(receipts, tools = listOf(graph.copy(modelVisible = false), directory), advertised = listOf(graph, directory)).next)
        assertNull(select(receipts, advertised = listOf(graph, directory), acquisitionAllowed = false).next)
        val malformed = index.copy(arguments = JsonObject(index.arguments + ("undeclared_selector" to JsonPrimitive(true))))
        val rejected = select(receipts, candidates = listOf(malformed), advertised = listOf(graph, directory))
        assertNull(rejected.next)
        assertEquals(JsonPrimitive("ACTION_ARGUMENTS_REJECTED"), rejected.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
        val foreign = graph.copy(name = "repository_graph__another_connection")
        val hidden = select(receipts, advertised = listOf(directory, foreign), tools = authorized + foreign)
        assertNull(hidden.next)
    }

    private fun select(
        receipts: Map<String, JsonObject>,
        candidates: List<ProviderEvent.ToolCall> = listOf(index),
        advertised: List<AgentToolDefinition> = listOf(directory),
        tools: List<AgentToolDefinition> = authorized,
        acquisitionAllowed: Boolean = true
    ) = GitHubChecklistSchedule.select(tools, advertised, receipts, candidates, null, null, acquisitionAllowed)

    private fun acquired(name: String, action: String? = null) = receipt(directory.name, discoveryArguments(name, action))

    private fun discoveryArguments(name: String, action: String? = null) = buildJsonObject {
        put("names", JsonArray(listOf(JsonPrimitive(name))))
        action?.let { put("action", it) }
    }

    private fun receipt(tool: String, arguments: JsonObject) = buildJsonObject {
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("binding", "task-binding")
        put("repository", "owner/repo")
        put("branch", "main")
        put("repository_role", "WRITE_DESTINATION")
        put("tool", tool)
        put("arguments", arguments)
        put("result", JsonObject(emptyMap()))
    }

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
}
