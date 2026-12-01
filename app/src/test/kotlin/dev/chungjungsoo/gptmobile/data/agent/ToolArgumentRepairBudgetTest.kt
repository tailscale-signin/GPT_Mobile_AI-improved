package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentRepairBudgetTest {
    private val schema = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject { put("type", "string") })
                put("issue_number", buildJsonObject { put("type", "integer") })
            }
        )
    }
    private val definition = AgentToolDefinition("github_issue__account", "Issue fixture", schema)

    @Test fun repeatedConstraintIsBoundedAcrossDifferentArgumentsAndNewCallIds() {
        val budget = ToolArgumentRepairBudget()
        val signatures = mutableSetOf<kotlinx.serialization.json.JsonElement?>()
        repeat(7) { index ->
            val arguments = buildJsonObject {
                put("action", "context")
                put("number", index + 1)
            }
            val result = budget.rejection("new-call-$index", definition, arguments, ToolArgumentValidator.errors(arguments, schema))
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
            assertFalse(result.dispatched)
            assertEquals(JsonPrimitive(index >= 1), result.executionReceipt?.get("argument_repair_exhausted"))
            assertEquals(JsonPrimitive((index + 1).coerceAtMost(2)), result.executionReceipt?.get("argument_repair_attempt"))
            assertEquals(index > 0, result.sharedResult)
            signatures += result.executionReceipt?.get("argument_repair_signature_hash")
        }
        assertEquals(1, signatures.size)
        assertTrue((signatures.single() as JsonPrimitive).content.matches(Regex("[a-f0-9]{64}")))
    }

    @Test fun exhaustedRepairRetainsOnlyIndependentValidatedReadGuidance() {
        val ci = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci", "github_ci__account")
        val jobs = buildJsonObject {
            put("action", "jobs")
            put("run_id", 4500000000L)
            put("view_cursor", "unverified:0:1536")
        }
        val budget = ToolArgumentRepairBudget()
        val errors = ToolArgumentValidator.errors(jobs, ci.inputSchema)
        assertTrue(errors.isNotEmpty())
        budget.rejection("first", ci, jobs, errors)
        val exhausted = budget.rejection("second", ci, jobs, errors)
        val payload = (exhausted.content as ToolResultContent.Json).value as JsonObject
        assertEquals(JsonPrimitive(true), payload["independent_read_available"])
        assertEquals(JsonPrimitive(0), payload["corrected_proposal_limit"])
        assertEquals(JsonPrimitive(false), exhausted.executionReceipt?.get("argument_repair_pending"))
        assertFalse(DiscoveryArgumentProgress.pending(exhausted))
        assertFalse(exhausted.dispatched)
        assertEquals(JsonObject(jobs - "view_cursor"), (payload["correction_call"] as JsonObject)["arguments"])

        val ambiguous = JsonObject(jobs + ("repo" to JsonPrimitive("other")))
        val ambiguousErrors = ToolArgumentValidator.errors(ambiguous, ci.inputSchema)
        budget.rejection("third", ci, ambiguous, ambiguousErrors)
        val rejected = budget.rejection("fourth", ci, ambiguous, ambiguousErrors)
        val rejectedPayload = (rejected.content as ToolResultContent.Json).value as JsonObject
        assertFalse("correction_call" in rejectedPayload)
        assertFalse("independent_read_available" in rejectedPayload)
        assertFalse(DiscoveryArgumentProgress.pending(rejected))
    }

    @Test fun correctedArgumentsDifferentConstraintsActionsAndSchemasRemainEligible() {
        val budget = ToolArgumentRepairBudget()
        fun reject(definition: AgentToolDefinition = this.definition, field: String = "number", action: String = "context"): AgentToolResult {
            val arguments = buildJsonObject {
                put("action", action)
                put(field, 4)
            }
            return budget.rejection("new-call", definition, arguments, ToolArgumentValidator.errors(arguments, definition.inputSchema))
        }
        repeat(3) { reject() }
        val corrected = buildJsonObject {
            put("action", "context")
            put("issue_number", 4)
        }
        assertTrue(ToolArgumentValidator.errors(corrected, schema).isEmpty())
        assertEquals(JsonPrimitive(false), reject(field = "unknown_selector").executionReceipt?.get("argument_repair_exhausted"))
        assertEquals(JsonPrimitive(false), reject(action = "comments").executionReceipt?.get("argument_repair_exhausted"))
        val changed = definition.copy(inputSchema = JsonObject(schema + ("required" to JsonArray(listOf(JsonPrimitive("issue_number"))))))
        assertEquals(JsonPrimitive(false), reject(changed).executionReceipt?.get("argument_repair_exhausted"))
        assertEquals(JsonPrimitive(false), ToolArgumentRepairBudget().rejection("new-turn", definition, buildJsonObject { put("number", 1) }, listOf("$.number: undeclared field")).executionReceipt?.get("argument_repair_exhausted"))
    }
}
