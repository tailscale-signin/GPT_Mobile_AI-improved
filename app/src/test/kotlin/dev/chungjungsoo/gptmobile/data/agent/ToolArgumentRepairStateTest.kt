package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentRepairStateTest {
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
    private val tool = AgentToolDefinition("github_issue__account", "Current repository", schema, githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
    private fun args(number: Int) = buildJsonObject {
        put("action", "context")
        put("number", number)
    }
    private fun record(state: ToolArgumentRepairState, number: Int = 1, definition: AgentToolDefinition = tool) = state.record(
        definition,
        args(number),
        ToolContractValidation.errors(args(number), definition.inputSchema),
        "validator-source"
    )

    @Test fun unchangedRejectedProposalRemainsExhaustedAcrossRestartAndNewIdentifiers() {
        val state = ToolArgumentRepairState()
        val initial = record(state)
        assertEquals(1, initial.attempt)
        assertFalse(initial.unchangedProposal)
        val restored = ToolArgumentRepairState().apply { restore(state.snapshot()) }
        val repeated = record(restored)
        assertEquals(initial.signature, repeated.signature)
        assertEquals(initial.proposal, repeated.proposal)
        assertEquals(2, repeated.attempt)
        assertTrue(repeated.unchangedProposal)
        repeat(8) { assertEquals(2, record(restored, number = it + 2).attempt) }
        val changed = record(restored, number = 19)
        assertEquals(initial.signature, changed.signature)
        assertNotEquals(initial.proposal, changed.proposal)
        assertFalse(changed.unchangedProposal)
        assertEquals(1, state.snapshot().size)
        assertEquals(1, restored.snapshot().size)
    }

    @Test fun onlyRealNativeContractStateChangesCreateADistinctRepairIdentity() {
        val state = ToolArgumentRepairState()
        val first = record(state)
        assertEquals(2, record(state, definition = tool.copy(description = "New help")).attempt)
        for (changed in listOf(
            tool.copy(githubSelectedRepository = "owner/other"),
            tool.copy(githubSelectedRef = "other"),
            tool.copy(contractVersion = AgentContractVersion(1, 1))
        )) {
            val next = record(state, definition = changed)
            assertEquals(1, next.attempt)
            assertNotEquals(first.signature, next.signature)
        }
        assertEquals(2, record(state).attempt)
        val valid = buildJsonObject {
            put("action", "context")
            put("issue_number", 1)
        }
        assertTrue(ToolContractValidation.errors(valid, schema).isEmpty())
        // This ledger is reached only for rejection; valid corrected proposals
        // continue through the existing validator and executor independently.
        assertEquals(4, state.snapshot().size)
    }

    @Test fun restoreCannotLowerConsumedAttemptsOrCreateUnboundedCorrectionAllowances() {
        val state = ToolArgumentRepairState()
        val first = record(state)
        val older = state.snapshot()
        record(state)
        state.restore(older)
        assertEquals(2, record(state).attempt)
        state.restore(
            listOf(
                buildJsonObject {
                    put("argument_repair_signature_hash", first.signature)
                    put("argument_repair_attempt", 0)
                }
            )
        )
        assertEquals(2, record(state).attempt)
        repeat(127) { index ->
            record(state, definition = tool.copy(name = "github_issue__scope$index"))
        }
        val full = record(state, definition = tool.copy(name = "github_issue__overflow"))
        assertTrue(full.capacityReached)
        assertEquals(2, full.attempt)
        assertEquals(128, state.snapshot().size)
        val restored = ToolArgumentRepairState().apply { restore(state.snapshot()) }
        assertTrue(record(restored, definition = tool.copy(name = "github_issue__overflow")).capacityReached)
    }

    @Test fun proposalHashPreservesArgumentsButCanonicalizesObjectKeyOrder() {
        val state = ToolArgumentRepairState()
        val arguments = args(1)
        val first = record(state)
        val reordered = JsonObject(arguments.entries.reversed().associate { it.toPair() })
        val next = state.record(tool, reordered, ToolContractValidation.errors(arguments, schema), "validator-source")
        assertEquals(first.proposal, next.proposal)
        assertTrue(next.unchangedProposal)
        val selectors = JsonObject(arguments + ("names" to JsonArray(listOf(JsonPrimitive("exact_tool")))))
        val changed = state.record(tool, selectors, ToolContractValidation.errors(arguments, schema), "validator-source", catalogSelection = true)
        assertNotEquals(first.signature, changed.signature)
    }
}
