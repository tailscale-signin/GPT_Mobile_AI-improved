package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceRunWrapperTest {
    private val request = "Explain why leaves change color."
    private val original = "Leaves change color as their chlorophyll breaks down."

    private class Route(private val review: List<ProviderEvent>) {
        var primaryCalls = 0
        var continuations = 0
        var rewrites = 0
        val checkpoints = mutableListOf<Pair<String, Boolean>>()
        val provider = object : AgentProviderSession {
            override val supportsIntelligenceRunControl = true
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                primaryCalls++
                if (primaryCalls == 1) {
                    emit(ProviderEvent.TextDelta("Leaves change color as their chlorophyll breaks down."))
                    emit(ProviderEvent.Completed)
                } else {
                    assertTrue(tools.isEmpty())
                    assertEquals(IntelligenceRunAction.THINK_DEEPER, currentCoroutineContext()[IntelligenceRunRequestScope]?.action)
                    review.forEach { emit(it) }
                }
            }
        }
        val continued = OutputLimitRecoverySession(provider, maxContinuations = 3, recoverTransientFailures = true) { _, _ ->
            continuations++
            error("Unexpected continuation")
        }
        val validated = AnswerValidationSession(
            continued,
            "Explain why leaves change color.",
            save = { text, valid -> checkpoints += text to valid },
            replaceDraft = { _, _ -> error("The active review must append without replacing the original answer.") }
        ) { _, _, _ ->
            rewrites++
            error("Unexpected rewrite")
        }
    }

    @Test fun realOutputAndAnswerWrappersForwardCapabilityAndUseOneBoundedReview() = runBlocking {
        val route = Route(listOf(ProviderEvent.TextDelta("Other pigments become visible; species and weather also affect the color."), ProviderEvent.Completed))
        assertTrue(route.validated.supportsIntelligenceRunControl)
        route.validated.streamRound(emptyList(), emptyList()).toList()
        val scope = IntelligenceRunRequestScope("run", 1, IntelligenceRunAction.THINK_DEEPER, original)
        val events = withContext(scope) { route.validated.streamRound(emptyList(), emptyList()).toList() }
        assertEquals(2, route.primaryCalls)
        assertEquals(0, route.continuations)
        assertEquals(0, route.rewrites)
        assertTrue(events.last() is ProviderEvent.Completed)
        assertTrue(route.checkpoints.last().first.startsWith(original + scope.separator))
        assertTrue(route.checkpoints.last().second)
    }

    @Test fun truncatedOptionalReviewKeepsTheOriginalCompletedCheckpointAndDoesNotContinue() = runBlocking {
        val route = Route(listOf(ProviderEvent.TextDelta("An unfinished additional discussion"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed))
        route.validated.streamRound(emptyList(), emptyList()).toList()
        val completed = route.checkpoints.toList()
        val scope = IntelligenceRunRequestScope("run", 1, IntelligenceRunAction.THINK_DEEPER, original)
        val events = withContext(scope) { route.validated.streamRound(emptyList(), emptyList()).toList() }
        assertEquals(2, route.primaryCalls)
        assertEquals(0, route.continuations)
        assertEquals(0, route.rewrites)
        assertEquals(completed, route.checkpoints)
        assertTrue(events.any { it is ProviderEvent.Failed })
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun aProviderRefusalIsNotACompletedReviewOrAReasonToRetry() = runBlocking {
        val route = Route(listOf(ProviderEvent.Failed("The remaining allowance is exhausted.", errorCode = "POLICY_BLOCKED")))
        route.validated.streamRound(emptyList(), emptyList()).toList()
        val completed = route.checkpoints.toList()
        val events = withContext(IntelligenceRunRequestScope("run", 1, IntelligenceRunAction.THINK_DEEPER, original)) { route.validated.streamRound(emptyList(), emptyList()).toList() }
        assertEquals(2, route.primaryCalls)
        assertEquals(0, route.continuations)
        assertEquals(0, route.rewrites)
        assertEquals(completed, route.checkpoints)
        assertTrue(events.last() is ProviderEvent.Failed)
    }

    @Test fun constrainedOutputAndUnmeteredOrOpaqueSessionsDoNotAdvertiseControls() {
        val provider = Route(emptyList()).provider
        for (text in listOf("Return only JSON.", "Return only CSV.", "Write exactly 20 words.", "Return only the number.", "Return only code.", "Write 20-30 words.")) {
            val continued = OutputLimitRecoverySession(provider) { _, _ -> error("unused") }
            val validated = AnswerValidationSession(continued, text, replaceDraft = { _, _ -> true }) { _, _, _ -> error("unused") }
            assertFalse(text, validated.supportsIntelligenceRunControl)
        }
        val unavailable = object : AgentProviderSession by provider {
            override val supportsIntelligenceRunControl = false
        }
        assertFalse(AnswerValidationSession(OutputLimitRecoverySession(unavailable) { _, _ -> error("unused") }, request, replaceDraft = { _, _ -> true }) { _, _, _ -> error("unused") }.supportsIntelligenceRunControl)
        assertFalse(AnswerValidationSession(provider, request) { _, _, _ -> error("unused") }.supportsIntelligenceRunControl)
        val opaque = object : AgentProviderSession by provider {
            override val handlesToolsInternally = true
        }
        assertFalse(OutputLimitRecoverySession(opaque) { _, _ -> error("unused") }.supportsIntelligenceRunControl)
    }
}
