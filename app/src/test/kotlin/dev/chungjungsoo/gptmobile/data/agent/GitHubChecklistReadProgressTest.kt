package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistReadProgressTest {
    private fun page(number: Int): AgentToolExchange {
        val call = ProviderEvent.ToolCall("page-$number", "github_ci", Json.parseToJsonElement("""{"action":"workflows","owner":"o","repo":"r","page":$number,"per_page":1}""").jsonObject)
        val progress = """{"schema":"github.pagination-progress.v1","remote_page":$number,"remote_pages_observed":[${(1..number).joinToString()}],"unique_records_observed":$number,"upstream_changed_during_traversal":false,"complete":false}"""
        val body = Json.parseToJsonElement("""{"workflows":[{"id":$number}],"has_more":true,"pagination_progress":$progress}""").jsonObject
        val receipt = Json.parseToJsonElement("""{"schema":"github.dispatch.v1","phase":"OBSERVED","parent_result_successful":true,"read_response_observations":1,"mutation_requests":0,"resource_context":{"owner":"o","repo":"r"},"pagination_progress":$progress}""").jsonObject
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(body), false, executionReceipt = receipt)))
    }

    @Test fun advancingChecklistPagesDoNotTriggerTheSourceOnlyStallGuard() {
        val progress = GitHubInvestigationProgress("Test all GitHub integration")
        (1..10).forEach { assertNull(progress.observe(page(it))) }
        repeat(3) { assertNull(progress.observe(page(10))) }
        assertNotNull(progress.observe(page(10)))
    }

    @Test fun restoringProgressDoesNotTurnPreviouslyObservedPagesIntoNewWork() {
        val progress = GitHubInvestigationProgress("Test all GitHub integration")
        progress.restore((1..6).map(::page))
        repeat(3) { assertNull(progress.observe(page(6))) }
        assertNotNull(progress.observe(page(6)))
        assertNull(progress.observe(page(7)))
    }

    @Test fun replayedPageCannotClaimNewAggregateCoverageAndMalformedPageIdentityIsRejected() {
        val first = page(1)
        val second = page(2)
        val call = first.calls.single()
        val result = first.results.single()
        val receipt = requireNotNull(result.executionReceipt)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        val later = second.results.single().executionReceipt!!.getValue("pagination_progress").jsonObject
        fun projected(progress: JsonObject) = result.copy(
            content = ToolResultContent.Json(JsonObject(body + ("pagination_progress" to progress))),
            executionReceipt = JsonObject(receipt + ("pagination_progress" to progress))
        )
        val aggregateReplay = JsonObject(later + ("remote_page" to JsonPrimitive(1)))
        val progress = GitHubChecklistReadProgress("Test all GitHub integration")
        assertTrue(progress.advances(call, result))
        assertFalse(progress.advances(call, projected(aggregateReplay)))
        assertTrue(progress.advances(second.calls.single(), second.results.single()))
        val duplicate = JsonObject(aggregateReplay + ("remote_pages_observed" to Json.parseToJsonElement("[1,1,2]")))
        assertFalse(GitHubChecklistReadProgress("Test all GitHub integration").advances(call, projected(duplicate)))
        val malformed = call.copy(arguments = JsonObject(call.arguments + ("page" to JsonPrimitive("1"))))
        assertFalse(GitHubChecklistReadProgress("Test all GitHub integration").advances(malformed, result))
        val foreignResource = JsonObject(receipt.getValue("resource_context").jsonObject + ("page" to JsonPrimitive(2)))
        val foreign = result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to foreignResource)))
        assertFalse(GitHubChecklistReadProgress("Test all GitHub integration").advances(call, foreign))
    }

    @Test fun uncertainOrUndeliveredResultsCannotRetireTheRequiredSchema() {
        val call = page(1).calls.single()
        val result = AgentToolResult(call.callId, ToolResultContent.Json(JsonObject(emptyMap())), false)
        fun complete(value: AgentToolResult) = githubSchemaPhaseComplete(call.name, value, call.arguments)
        assertTrue(complete(result))
        assertFalse(complete(result.copy(outputBudgetExhausted = true)))
        assertFalse(complete(result.copy(combinedWorkBudgetExhausted = true)))
        val failures = listOf(
            """{"requires_reconciliation":true}""",
            """{"unknown_mutations":1}""",
            """{"phase":"PARTIAL_ACCEPTED"}""",
            """{"phase":"OUTCOME_UNKNOWN"}""",
            """{"parent_result_successful":false}"""
        )
        for (failure in failures) {
            assertFalse(complete(result.copy(executionReceipt = Json.parseToJsonElement(failure).jsonObject)))
        }
    }

    @Test fun mismatchedSelectorsAndUnreconciledReceiptsCannotSpendProgress() {
        val exchange = page(1)
        val call = exchange.calls.single().copy(name = "github_release", arguments = Json.parseToJsonElement("""{"action":"detail","release_id":7}""").jsonObject)
        val original = exchange.results.single()
        val receipt = requireNotNull(original.executionReceipt) - "pagination_progress"
        fun observation(id: Int, extra: JsonObject = JsonObject(emptyMap())) = original.copy(
            content = ToolResultContent.Json(Json.parseToJsonElement("""{"id":$id}""")),
            executionReceipt = JsonObject(receipt + extra + ("resource_context" to Json.parseToJsonElement("""{"owner":"o","repo":"r","release_id":$id}""")))
        )
        val progress = GitHubChecklistReadProgress("Test all GitHub integration")
        assertFalse(progress.advances(call, observation(8)))
        assertFalse(progress.advances(call, observation(7, JsonObject(mapOf("requires_reconciliation" to JsonPrimitive(true))))))
        assertFalse(progress.advances(call, observation(7, JsonObject(mapOf("unknown_mutations" to JsonPrimitive(1))))))
        assertTrue(progress.advances(call, observation(7)))
        assertFalse(progress.advances(call, observation(7)))
        val next = call.copy(callId = "next", arguments = JsonObject(call.arguments + ("release_id" to JsonPrimitive(8))))
        assertTrue(progress.advances(next, observation(8).copy(callId = next.callId)))
    }

    @Test fun failedForeignReplayedAndUnboundObservationsCannotCreateChecklistProgress() {
        val exchange = page(1)
        val call = exchange.calls.single()
        val result = exchange.results.single()
        val receipt = requireNotNull(result.executionReceipt)
        val invalid = listOf(
            result.copy(isError = true),
            result.copy(sharedResult = true),
            result.copy(dispatched = false),
            result.copy(toolCallBudgetExhausted = true),
            result.copy(executionReceipt = JsonObject(receipt - "mutation_requests")),
            result.copy(executionReceipt = JsonObject(receipt + ("call_id" to JsonPrimitive("another-call")))),
            result.copy(executionReceipt = JsonObject(receipt - "pagination_progress")),
            result.copy(executionReceipt = JsonObject(receipt + ("parent_result_successful" to JsonPrimitive(false)))),
            result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to Json.parseToJsonElement("""{"owner":"o","repo":"foreign"}"""))))
        )
        invalid.forEach { assertFalse(GitHubChecklistReadProgress("Test all GitHub integration").advances(call, it)) }
        val progress = GitHubChecklistReadProgress("Test all GitHub integration")
        assertTrue(progress.advances(call, result))
        assertFalse(progress.advances(call, result))
        assertFalse(GitHubChecklistReadProgress("Diagnose CI failures").advances(call, result))
    }
}
