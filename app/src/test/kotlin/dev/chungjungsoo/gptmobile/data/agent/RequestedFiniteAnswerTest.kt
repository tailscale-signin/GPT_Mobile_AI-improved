package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestedFiniteAnswerTest {
    private val boxes = "Exactly one of three boxes contains a coin. Label A says the coin is in B; label B says it is not in B; label C says it is not in C. Exactly one label is true. Which box contains the coin?"
    private val jobs = "Jobs A, B, C take 2, 3, 4 minutes. B needs A finished; C is independent. Two workers each do one job at a time. What is the earliest time all jobs finish?"

    @Test fun uniqueLogicAndRequestedScheduleTargetUseParsedPremises() {
        assertNull(RequestedFiniteAnswer.failure(boxes, "C"))
        assertNull(RequestedFiniteAnswer.failure(boxes, "Box C"))
        assertEquals("INCORRECT_FINITE_LOGIC_TARGET", RequestedFiniteAnswer.failure(boxes, "A"))
        val receipt = requireNotNull(RequestedFiniteAnswer.observe(jobs, "5"))
        assertEquals("MINIMUM_ALL_JOBS_FINISHED_MINUTES", receipt.target)
        assertEquals(true, receipt.matches)
        assertEquals("INCORRECT_FINITE_SCHEDULE_TARGET", RequestedFiniteAnswer.failure(jobs, "6"))
        assertEquals(false, RequestedFiniteAnswer.observe(jobs.replace("Two workers", "One worker"), "5")?.matches)
        assertEquals(true, RequestedFiniteAnswer.observe(jobs.replace("Two workers", "One worker"), "9")?.matches)
    }

    @Test fun ambiguousContradictoryOrUnparsedPremisesNeverForceAnAnswer() {
        assertEquals("FINITE_LOGIC_PREMISES_UNRESOLVED", RequestedFiniteAnswer.failure(boxes.replace("Exactly one label is true", "Exactly two labels are true"), "A"))
        assertEquals("FINITE_LOGIC_PREMISES_UNRESOLVED", RequestedFiniteAnswer.failure(boxes.replace("Exactly one label is true", "Exactly three labels are true"), "C"))
        assertNull(RequestedFiniteAnswer.observe(boxes + " Also assume A is empty.", "C"))
        assertNull(RequestedFiniteAnswer.observe(jobs.replace("C is independent", "C needs B finished"), "5"))
        assertNull(RequestedFiniteAnswer.observe(jobs.replace("earliest time all jobs finish", "time at which B starts"), "2"))
    }

    @Test fun answerCompletionPipelineUsesTheFiniteVerifier() {
        assertEquals(listOf("INCORRECT_FINITE_LOGIC_TARGET"), AnswerCompletionChecks.failures(boxes, "A"))
        assertEquals(emptyList<String>(), AnswerCompletionChecks.failures(jobs, "5"))
        assertEquals(listOf("INCORRECT_ARITHMETIC_VALUE"), AnswerCompletionChecks.failures("Solve 2*x+3*y=19 and x-y=2. Give x+y. Return only the number.", "5"))
    }

    @Test fun productionAnswerSessionRepairsTheWrongFiniteTargetOnceWithoutTools() = runBlocking {
        fun session(answer: String) = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                assertTrue(tools.isEmpty())
                emit(ProviderEvent.TextDelta(answer))
                emit(ProviderEvent.Completed)
            }
        }
        var repairs = 0
        val saved = mutableListOf<Pair<String, Boolean>>()
        val guarded = AnswerValidationSession(session("A"), boxes, save = { answer, complete -> saved += answer to complete }) { draft, failures, _ ->
            assertEquals("A", draft)
            assertEquals(listOf("INCORRECT_FINITE_LOGIC_TARGET"), failures)
            repairs++
            session("C")
        }
        val events = guarded.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, repairs)
        assertEquals(listOf("A" to false, "C" to true), saved)
        assertEquals(listOf("C"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
        assertTrue(events.last() == ProviderEvent.Completed)
    }
}
