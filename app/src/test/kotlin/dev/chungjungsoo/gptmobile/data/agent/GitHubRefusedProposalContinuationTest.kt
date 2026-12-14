package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubProposalRefusal
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRefusedProposalContinuationTest {
    @Test fun oversizedRefusedProposalNeverReserializesArgumentsOrBorrowsAnUnknownFingerprint() = runBlocking {
        var nested: JsonElement = JsonPrimitive("private")
        repeat(5000) { nested = buildJsonObject { put("nested", nested) } }
        for (hasPriorWitness in listOf(false, true)) {
            val fingerprint = "a".repeat(64)
            val call = ProviderEvent.ToolCall("proposal", "github_ci", nested as JsonObject, originalInvocationFingerprint = fingerprint.takeIf { hasPriorWitness })
            val original = buildJsonObject {
                put("state", "TOOL_HANDOFF")
                put("pending_calls", JsonArray(listOf(JsonPrimitive(fingerprint))))
            }
            var checkpoint = original
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("A local refusal never dispatches the provider")
            }
            val session = GitHubOutputContinuationSession(provider, readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }, reopen = { _, _, _ -> error("Refusal cannot reopen") })
            val failure = GitHubProposalRefusal.failure(GitHubProposalRefusal.Reason.INVALID_ARGUMENTS, call)
            assertEquals(JsonPrimitive("DEPTH_LIMIT_EXCEEDED"), failure.failureDetails?.get("normalized_arguments_state"))
            session.observeRefusedProposal(call, failure)
            if (hasPriorWitness) {
                assertEquals(JsonPrimitive("LOCAL_PROPOSAL_REFUSED"), checkpoint["state"])
                assertEquals(0, (checkpoint.getValue("pending_calls") as JsonArray).size)
            } else {
                assertEquals(original, checkpoint)
            }
        }
    }

    @Test fun localRefusalSettlesOnlyItsProposalAndDoesNotRewriteSuccessfulProviderOutcome() = runBlocking {
        for (siblings in listOf(false, true)) {
            val call = ProviderEvent.ToolCall(
                "proposal",
                "github_ci",
                buildJsonObject {
                    put("action", "rerun")
                    put("run_id", 17)
                }
            )
            val other = call.copy(callId = "sibling")
            var invocations = 0
            var checkpoint: JsonObject? = null
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                    ProviderEvent.RequestConfigured(invocationId = "completed-provider-call"),
                    call,
                    *(if (siblings) arrayOf<ProviderEvent>(other) else emptyArray()),
                    ProviderEvent.Usage(finishReason = "tool_calls", invocationId = "completed-provider-call"),
                    ProviderEvent.Completed
                ).also { invocations++ }
            }
            val session = GitHubOutputContinuationSession(provider, readCheckpoint = { checkpoint }, saveCheckpoint = { checkpoint = it }, reopen = { _, _, _ -> error("No retry is authorized by a rejected tool proposal") })
            session.streamRound(emptyList(), emptyList()).toList()
            val completedBefore = requireNotNull(checkpoint)["completed_results"]
            val refusal = GitHubProposalRefusal.failure(GitHubProposalRefusal.Reason.NON_READ_OPERATION, call, "completed-provider-call")
            session.observeRefusedProposal(call, refusal)
            val saved = requireNotNull(checkpoint)
            assertEquals(completedBefore, saved["completed_results"])
            assertEquals(JsonPrimitive(false), saved["resume_allowed"])
            assertEquals(if (siblings) 1 else 0, (saved.getValue("pending_calls") as JsonArray).size)
            assertEquals(JsonPrimitive(if (siblings) "TOOL_HANDOFF" else "LOCAL_PROPOSAL_REFUSED"), saved["state"])
            assertTrue(saved.getValue("rejected_proposals").toString().contains("READ_ONLY_EVIDENCE_RECOVERY"))
            assertFalse(saved.getValue("rejected_proposals").toString().contains("secret"))
            assertEquals(1, invocations)
            if (!siblings) {
                val events = session.streamRound(emptyList(), emptyList()).toList()
                assertTrue(events.filterIsInstance<ProviderEvent.Failed>().isNotEmpty())
                assertEquals(1, invocations)
            }
        }
    }
}
