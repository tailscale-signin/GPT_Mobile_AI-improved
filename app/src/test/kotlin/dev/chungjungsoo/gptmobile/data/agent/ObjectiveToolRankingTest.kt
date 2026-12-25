package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class ObjectiveToolRankingTest {
    private val empty = JsonObject(emptyMap())
    private val current = AgentToolDefinition("check_status", "Inspect the active revision and test status.", empty)
    private val historical = AgentToolDefinition("read_archive", "Look up activity at the previous release.", empty)
    private val overview = AgentToolDefinition("organization_overview", "Inspect the repository owner.", empty)
    private val catalog = listOf(overview, historical, current)

    @Test fun objectiveChangesRankingWithoutRemovingOrModifyingAnyTool() {
        for ((objective, first) in listOf("Verify the active revision" to current, "Read the previous release archive" to historical, "Find the organization owner" to overview)) {
            val ranked = ObjectiveToolRanking(objective).forSession(catalog, emptyList())
            assertEquals(catalog.toSet(), ranked.toSet())
            assertEquals(first, ranked.first())
        }
    }

    @Test fun visiblePrerequisitesPrecedeTheirDependentUntilTheSourceActionReturns() {
        val context = current.copy(name = "read_context")
        val write = current.copy(
            name = "commit_change",
            description = "Commit requested change",
            workflowLinks = listOf(AgentToolWorkflowLink("commit", context.name, "read", "Read the current context"))
        )
        val planner = ObjectiveToolRanking("Commit change")
        val catalog = listOf(write, context)
        assertEquals(context, planner.forSession(catalog, emptyList()).first())
        val call = ProviderEvent.ToolCall(
            "c",
            context.name,
            kotlinx.serialization.json.buildJsonObject {
                put("action", kotlinx.serialization.json.JsonPrimitive("read"))
            }
        )
        val result = AgentToolResult("c", ToolResultContent.Text("current"), false)
        fun first(results: List<AgentToolResult>) = planner.forSession(catalog, listOf(AgentToolExchange(listOf(call), results))).first()
        assertEquals(write, first(listOf(result)))
        assertEquals(context, first(listOf(result, result)))
        assertEquals(context, first(listOf(result.copy(errorCode = "STALE"))))
        assertEquals(context, first(listOf(result.copy(sharedResult = true))))
        assertEquals(context, first(listOf(result.copy(outputBudgetExhausted = true))))
        assertEquals(listOf(write), planner.forSession(listOf(write), emptyList()))
    }

    @Test fun contradictoryOrOrphanReceiptsAcrossExchangesDoNotDeprioritizeLookups() {
        val other = current.copy(name = "check_status_again")
        val call = ProviderEvent.ToolCall("a", current.name, empty)
        val result = AgentToolResult("a", ToolResultContent.Text("ready"), false)
        val completed = AgentToolExchange(listOf(call), listOf(result))
        val planner = ObjectiveToolRanking("Inspect status")
        fun first(vararg exchanges: AgentToolExchange) =
            planner.forSession(listOf(current, other), exchanges.toList()).first()
        assertEquals(other, first(completed))
        assertEquals(current, first(completed, AgentToolExchange(listOf(call), listOf(result.copy(errorCode = "STALE")))))
        assertEquals(current, first(completed, AgentToolExchange(listOf(call), emptyList())))
        assertEquals(current, first(completed, AgentToolExchange(emptyList(), listOf(result))))
        assertEquals(current, first(completed, completed))
        assertEquals(current, first(AgentToolExchange(listOf(call.copy(callId = "")), listOf(result.copy(callId = "")))))
        assertEquals(other, first(completed, AgentToolExchange(listOf(call.copy(callId = "b")), listOf(result.copy(callId = "b")))))
    }

    @Test fun malformedActionDoesNotSatisfyDefaultPrerequisiteSelection() {
        val context = current.copy(name = "read_context")
        val write = current.copy(
            name = "commit_change",
            description = "Commit requested change",
            workflowLinks = listOf(AgentToolWorkflowLink("commit", context.name, "default", "Read the current context"))
        )
        val planner = ObjectiveToolRanking("Commit change")
        val result = AgentToolResult("c", ToolResultContent.Text("current"), false)
        fun ranked(arguments: JsonObject): List<AgentToolDefinition> = planner.forSession(
            listOf(write, context),
            listOf(AgentToolExchange(listOf(ProviderEvent.ToolCall("c", context.name, arguments)), listOf(result)))
        )
        assertEquals(write, ranked(empty).first())
        for (action in listOf(JsonPrimitive(1), JsonPrimitive(true), JsonPrimitive(""), JsonObject(emptyMap()))) {
            assertEquals(context, ranked(JsonObject(mapOf("action" to action))).first())
        }
        assertEquals(setOf(write, context), ranked(empty).toSet())
    }

    @Test fun onlyACompletedArgumentFreeLookupIsDeprioritized() {
        val other = current.copy(name = "check_status_again")
        val call = ProviderEvent.ToolCall("a", current.name, empty)
        val result = AgentToolResult("a", ToolResultContent.Text("ready"), false)
        val planner = ObjectiveToolRanking("Inspect status")
        fun first(response: AgentToolResult) = planner.forSession(listOf(current, other), listOf(AgentToolExchange(listOf(call), listOf(response)))).first()
        assertEquals(other, first(result))
        assertEquals(current, first(result.copy(dispatched = false)))
        assertEquals(current, first(result.copy(sharedResult = true)))
        assertEquals(current, first(result.copy(outputBudgetExhausted = true)))
        assertEquals(current, first(result.copy(callId = "unrelated")))
    }

    @Test fun currentHistoricalAndComparisonIntentPreserveTheAuthorizedCatalog() {
        val live = AgentToolDefinition("getLatestRelease", "Read release metadata", empty)
        val archived = AgentToolDefinition("getReleaseHistory", "Read release metadata", empty)
        val comparison = AgentToolDefinition("compareRelease", "Compare current and previous release metadata", empty)
        val overview = AgentToolDefinition("organizationOverview", "Inspect repository owner", empty)
        val available = listOf(archived, comparison, overview, live)
        val cases = listOf(
            "Verify release" to live,
            "Read latest release" to live,
            "Read release history" to archived,
            "Compare current and previous release" to comparison,
            "Find organization owner" to overview,
            "Compare latest and archived releases" to comparison
        )
        for ((objective, first) in cases) {
            val ranked = ObjectiveToolRanking(objective).forSession(available, emptyList())
            assertEquals(first, ranked.first())
            assertEquals(available.toSet(), ranked.toSet())
            assertEquals(available.size, ranked.size)
        }
        val dependent = live.copy(name = "publish_release", description = "Publish the latest release", dependsOn = setOf(live.name))
        assertEquals(live, ObjectiveToolRanking("Publish latest release").forSession(listOf(dependent, live), emptyList()).first())
    }

    @Test fun latestFailedOrUnknownObservationRestoresPrerequisitePriority() {
        val context = current.copy(name = "read_context")
        val write = current.copy(
            name = "publish_release",
            description = "Publish release",
            workflowLinks = listOf(AgentToolWorkflowLink("publish_release", context.name, "read", "Read context"))
        )
        val planner = ObjectiveToolRanking("Publish release")
        val catalog = listOf(write, context)
        fun call(id: String) = ProviderEvent.ToolCall(id, context.name, JsonObject(mapOf("action" to JsonPrimitive("read"))))
        fun receipt(id: String) = AgentToolResult(id, ToolResultContent.Text("current"), false)
        fun exchange(id: String, result: AgentToolResult?) = AgentToolExchange(listOf(call(id)), listOfNotNull(result))
        val good = exchange("a", receipt("a"))
        val failed = exchange("b", receipt("b").copy(errorCode = "STALE"))
        val unknown = exchange("c", null)
        val recovered = exchange("d", receipt("d"))
        val shared = exchange("s", receipt("s").copy(sharedResult = true))
        val parallel = AgentToolExchange(
            listOf(call("e"), call("f")),
            listOf(receipt("e"), receipt("f").copy(isError = true))
        )
        val cases = listOf(
            emptyList<AgentToolExchange>() to context,
            listOf(good) to write,
            listOf(good, failed) to context,
            listOf(good, unknown) to context,
            listOf(good, shared) to context,
            listOf(good, shared, recovered) to write,
            listOf(good, failed, recovered) to write,
            listOf(good, parallel) to context,
            listOf(good, good) to context
        )
        for ((history, expected) in cases) {
            val ranked = planner.forSession(catalog, history)
            assertEquals(expected, ranked.first())
            assertEquals(catalog.toSet(), ranked.toSet())
        }
    }

    @Test fun laterLookupFailureRevokesEarlierLookupPenalty() {
        val lookup = AgentToolDefinition("check_status", "Inspect status", empty)
        val other = lookup.copy(name = "check_status_again")
        val planner = ObjectiveToolRanking("Inspect status")
        fun receipt(id: String) = AgentToolResult(id, ToolResultContent.Text("ready"), false)
        fun exchange(id: String, result: AgentToolResult?) =
            AgentToolExchange(listOf(ProviderEvent.ToolCall(id, lookup.name, empty)), listOfNotNull(result))
        val good = exchange("a", receipt("a"))
        val failed = exchange("b", receipt("b").copy(dispatched = false))
        val unknown = exchange("c", null)
        val recovered = exchange("d", receipt("d"))
        val catalog = listOf(lookup, other)
        assertEquals(other, planner.forSession(catalog, listOf(good)).first())
        assertEquals(lookup, planner.forSession(catalog, listOf(good, failed)).first())
        assertEquals(lookup, planner.forSession(catalog, listOf(good, unknown)).first())
        assertEquals(other, planner.forSession(catalog, listOf(good, failed, recovered)).first())
    }

    @Test fun ambiguousActionSelectorsAndParallelScopesRestorePrerequisitePriority() {
        val context = current.copy(name = "read_context", description = "Read context")
        val write = current.copy(
            name = "publish_release",
            description = "Publish release",
            workflowLinks = listOf(AgentToolWorkflowLink("publish_release", context.name, "read", "Read context"))
        )
        val catalog = listOf(write, context)
        val planner = ObjectiveToolRanking("Publish release")
        fun call(id: String, scope: String, action: JsonPrimitive = JsonPrimitive("read"), name: String = context.name) =
            ProviderEvent.ToolCall(id, name, JsonObject(mapOf("action" to action, "repo" to JsonPrimitive(scope))))
        fun exchange(vararg calls: ProviderEvent.ToolCall) = AgentToolExchange(
            calls.toList(),
            calls.map { AgentToolResult(it.callId, ToolResultContent.Text("current"), false) }
        )
        val first = exchange(call("a", "one"))
        val malformed = exchange(call("b", "one", JsonPrimitive("")))
        val malformedOther = exchange(call("b", "one", JsonPrimitive(""), "other"))
        val mixed = exchange(call("b", "one"), call("c", "two"))
        val same = exchange(call("b", "one"), call("c", "one"))
        val mixedMalformed = exchange(call("b", "one"), call("c", "one", JsonPrimitive(1)))
        val retry = exchange(call("d", "one"))
        val unrelatedAction = exchange(call("e", "two", JsonPrimitive("history")))
        val histories = listOf(
            emptyList<AgentToolExchange>() to context,
            listOf(first) to write,
            listOf(first, malformed) to context,
            listOf(first, malformedOther) to write,
            listOf(first, mixed) to context,
            listOf(first, same) to write,
            listOf(first, mixedMalformed) to context,
            listOf(first, mixed, retry) to write,
            listOf(first, unrelatedAction) to write,
            listOf(mixed) to context,
            listOf(same) to write
        )
        for ((history, expected) in histories) {
            val ranked = planner.forSession(catalog, history)
            assertEquals(expected, ranked.first())
            assertEquals(catalog.toSet(), ranked.toSet())
        }
    }

    @Test fun scopedOrMixedLookupRevokesEarlierUnscopedPenalty() {
        val lookup = AgentToolDefinition("check_status", "Inspect status", empty)
        val other = lookup.copy(name = "check_status_again")
        val planner = ObjectiveToolRanking("Inspect status")
        val catalog = listOf(lookup, other)
        val scoped = JsonObject(mapOf("repo" to JsonPrimitive("another")))
        fun call(id: String, arguments: JsonObject = empty) = ProviderEvent.ToolCall(id, lookup.name, arguments)
        fun receipt(id: String) = AgentToolResult(id, ToolResultContent.Text("ready"), false)
        fun exchange(vararg calls: ProviderEvent.ToolCall) =
            AgentToolExchange(calls.toList(), calls.map { receipt(it.callId) })
        val good = exchange(call("a"))
        val changedScope = exchange(call("b", scoped))
        val failedScope = AgentToolExchange(listOf(call("b", scoped)), listOf(receipt("b").copy(isError = true)))
        val unknownScope = AgentToolExchange(listOf(call("b", scoped)), emptyList())
        val mixed = exchange(call("b"), call("c", scoped))
        val restored = exchange(call("d"))
        val cases = listOf(
            listOf(good) to other,
            listOf(good, changedScope) to lookup,
            listOf(good, failedScope) to lookup,
            listOf(good, unknownScope) to lookup,
            listOf(good, mixed) to lookup,
            listOf(mixed) to lookup,
            listOf(good, changedScope, restored) to other
        )
        for ((history, expected) in cases) {
            val ranked = planner.forSession(catalog, history)
            assertEquals(expected, ranked.first())
            assertEquals(catalog.toSet(), ranked.toSet())
            assertEquals(catalog.size, ranked.size)
        }
    }

    @Test fun paddedActionSelectorRevokesEarlierPrerequisiteHint() {
        val context = current.copy(name = "read_context", description = "Read context")
        val write = current.copy(
            name = "publish_release",
            description = "Publish release",
            workflowLinks = listOf(AgentToolWorkflowLink("publish_release", context.name, "read", "Read context"))
        )
        val catalog = listOf(write, context)
        val planner = ObjectiveToolRanking("Publish release")
        fun exchange(id: String, action: String): AgentToolExchange {
            val call = ProviderEvent.ToolCall(id, context.name, JsonObject(mapOf("action" to JsonPrimitive(action))))
            return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, ToolResultContent.Text("current"), false)))
        }
        val good = exchange("a", "read")
        assertEquals(write, planner.forSession(catalog, listOf(good)).first())
        for (action in listOf(" read", "read ", "read\t", "\nread")) {
            val malformed = exchange("b", action)
            val history = listOf(good, malformed)
            val ranked = planner.forSession(catalog, history)
            assertEquals(context, ranked.first())
            assertEquals(catalog.toSet(), ranked.toSet())
            assertEquals(write, planner.forSession(catalog, history + exchange("c", "read")).first())
        }
    }
}
