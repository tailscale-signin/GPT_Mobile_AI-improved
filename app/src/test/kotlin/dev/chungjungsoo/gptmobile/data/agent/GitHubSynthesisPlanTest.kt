package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSynthesisPlanTest {
    private fun limited(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
            flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
    }

    private fun context(output: Int, route: String = "b", task: String = "a") = buildJsonObject {
        put("task_binding", task.repeat(64))
        put("capacity_scope", route.repeat(64))
        put("tool_checkpoint_binding", "bound-$output")
        put("continuation_capacity", output)
    }

    @Test fun capacityChangesKeepTheSameScopeWithoutIgnoringPermissionOrPolicyChanges() {
        fun capture(settings: AppFeatureSettings) = CapturedProviderAuthority(
            "p", "model", "registered", ConfiguredDispatchAuthority.policyRevision(settings, "p", 4), "allowed", "route", 4,
            acceptedTokenBudget = settings.tokenBudget, profileWithoutOutputLimitRevision = "profile"
        )
        val low = AppFeatureSettings(tokenBudget = TokenBudgetSettings(8192, 512, profileContextCeilings = mapOf("p" to 8192)))
        val high = low.copy(tokenBudget = low.tokenBudget.copy(contextTokens = 32768, outputTokens = 4096, profileContextCeilings = emptyMap()))
        val owner = capture(high)
        val scope = requireNotNull(GitHubSynthesisPlan.capacityScope(capture(low), low))
        assertEquals(scope, GitHubSynthesisPlan.capacityScope(owner, high))
        assertFalse(scope == GitHubSynthesisPlan.capacityScope(owner.copy(permissionRevision = "changed"), high))
        assertFalse(scope == GitHubSynthesisPlan.capacityScope(owner.copy(routeRevision = "different"), high))
        val changed = high.copy(tokenBudget = high.tokenBudget.copy(repetitionGuardEnabled = false))
        assertFalse(scope == GitHubSynthesisPlan.capacityScope(capture(changed), changed))
        assertNull(GitHubSynthesisPlan.capacityScope(owner.copy(policyRevision = "stale"), high))
        assertNull(GitHubSynthesisPlan.capacityScope(owner.copy(acceptedTokenBudget = null), high))
    }

    @Test fun finalRequestClosesTheDraftAndOnlyItsLocalFailureOwnsThePrivateCandidate() = runBlocking {
        val plans = mutableListOf<GitHubSynthesisPlan>()
        val checkpoints = mutableListOf<JsonObject>()
        val text = "# Review\n\n" + "a".repeat(12_000)
        val output = GitHubOutputContinuationSession(limited(text), saveCheckpoint = { checkpoints += it }) { draft, _, _ ->
            assertTrue(draft.startsWith(text))
            plans += this
            limited("\n\nFinding $attempt")
        }
        val events = output.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(GitHubSynthesisPlan(1, 2, true), GitHubSynthesisPlan(2, 2, true)), plans)
        assertFalse(plans.first().instruction(4096, "inspect", text).contains("last length request"))
        assertTrue(plans.last().instruction(4096, "inspect", text).contains("last length request"))
        assertTrue(plans.last().instruction(4096, "write 4000 words", text).contains("4000-word"))
        assertFalse(plans.last().instruction(4096, "output JSON", "{").contains("additional words"))
        assertTrue(events.none { it is ProviderEvent.TextDelta || it is ProviderEvent.Completed })
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", failure.errorCode)
        assertEquals(JsonPrimitive(false), checkpoints.last()["resume_allowed"])
        assertEquals(JsonPrimitive(2), checkpoints.last()["continuations"])
        assertNull(output.takeExhaustedDraft(failure.copy()))
        assertEquals("$text\n\nFinding 1\n\nFinding 2", output.takeExhaustedDraft(failure))
        assertNull(output.takeExhaustedDraft(failure))
    }

    @Test fun onlyALargerBoundWindowCanReopenOnceWithoutReplayingTheOriginalRequest() = runBlocking {
        var saved: JsonObject? = null
        GitHubOutputContinuationSession(limited("Original"), continuationRevision = "old", checkpointContext = context(1024), saveCheckpoint = { saved = it }) { _, _, _ ->
            limited(" section $attempt.")
        }.streamRound(emptyList(), emptyList()).toList()
        val old = requireNotNull(saved)
        val neverRestart = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Must not restart")
        }
        var requests = 0
        suspend fun resume(scope: JsonObject, revision: String = "new") = GitHubOutputContinuationSession(
            neverRestart,
            continuationRevision = revision,
            checkpointContext = scope,
            readCheckpoint = { saved },
            saveCheckpoint = { saved = it }
        ) { draft, _, _ ->
            requests++
            assertEquals(GitHubSynthesisPlan(2, 2, true), this)
            assertEquals("Original section 1. section 2.", draft)
            limited(" New finding.")
        }.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed

        for (rejected in listOf(context(512), context(1024), context(2048, route = "c"), context(2048, task = "d"))) {
            assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", resume(rejected).errorCode)
            assertEquals(old, saved)
        }
        val legacy = JsonObject(old + ("context" to JsonObject(context(1024) - "capacity_scope")))
        saved = legacy
        assertTrue(resume(context(2048)).message.contains("new request"))
        assertEquals(legacy, saved)
        saved = old
        assertEquals(0, requests)
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", resume(context(2048)).errorCode)
        assertTrue((saved?.get("draft") as JsonPrimitive).content.endsWith(" New finding."))
        assertEquals("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", resume(context(2048)).errorCode)
        assertEquals(1, requests)
    }

    @Test fun unsentPlanningRejectionReturnsOnlyTheUnspentLengthClaim() = runBlocking {
        val output = GitHubOutputContinuationSession(limited("Existing text"), initialContinuationAttempts = 1) { _, _, _ ->
            throw IllegalArgumentException("CONTINUATION_CONTEXT_CAPACITY: Cannot fit required input")
        }
        val failure = output.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(1, output.continuationAttemptsUsed())
        assertNull(output.takeExhaustedDraft(failure))
    }
}
