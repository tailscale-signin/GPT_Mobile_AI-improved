package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.AdaptiveIntelligenceController.Action
import dev.chungjungsoo.gptmobile.data.agent.AdaptiveIntelligenceController.Progress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveIntelligenceControllerTest {
    private val controller = AdaptiveIntelligenceController

    @Test
    fun classificationSeparatesFreshnessFromRiskAndScope() {
        val lookup = controller.classify("What is the current temperature in Toronto?")
        assertTrue(lookup.simple && lookup.research && lookup.fresh && !lookup.highRisk)
        val compound = controller.classify("Compare the last two budgets and identify disputed assumptions.")
        assertTrue(compound.complex && compound.analytical && compound.objectives == 2)
        for (text in listOf("What is a safe dosage?", "What is it?", "What are the latest election results?", "Which companies? Why?", "What is new? Give 4 examples", "List all releases", "What is the current tax rate?", "What is the latest price? Show a chart.")) {
            assertFalse(text, controller.classify(text).simple)
        }
    }

    @Test
    fun targetSizesVaryByLevelWithoutWeakeningComplexRequests() {
        val lookup = controller.classify("What is the latest Toronto weather?")
        val research = controller.classify("Investigate and compare three independent sources")
        val levels = listOf("INSTANT", "FAST", "BALANCED", "DEEP", "PRO")
        assertEquals(30000, controller.allocate(lookup, "ULTRA").targetMillis)
        assertEquals(listOf(3000, 6000, 12000, 20000, 30000), levels.map { controller.allocate(lookup, it).targetMillis })
        for (level in levels) {
            val brief = controller.allocate(lookup, level)
            val deeper = controller.allocate(research, level)
            assertTrue(brief.reads <= deeper.reads && brief.searches <= deeper.searches)
            assertTrue(brief.answerTokens <= deeper.answerTokens && brief.concurrency <= deeper.concurrency)
        }
    }

    @Test
    fun coverageWinsOnlyAfterConflictsAndChecksAreResolved() {
        val settled = Progress(3, 3, 0, 0, 0, 12, 15000, 2000, false)
        assertEquals(Action.FINISH, controller.next(settled.copy(callsLeft = 0)))
        assertEquals(Action.VERIFY_CONFLICT, controller.next(settled.copy(conflicts = 1)))
        assertEquals(Action.FILL_GAP, controller.next(settled.copy(stale = 1)))
        assertEquals(Action.CONTINUE, controller.next(settled.copy(independentCheckPending = true)))
        assertEquals(Action.CHANGE_SOURCE, controller.next(settled.copy(supported = 2, stagnantWaves = 2)))
        assertEquals(Action.DELIVER_PARTIAL, controller.next(settled.copy(supported = 2, stagnantWaves = 3)))
        assertEquals(Action.DELIVER_PARTIAL, controller.next(settled.copy(conflicts = 1, millisLeft = 2000)))
    }

    @Test
    fun boundedReviewRestoresWithoutChangingIdentityOrBuyingMoreWork() {
        val task = "What is the latest Toronto weather?"
        for (effort in IntelligenceEffort.entries.take(6)) {
            val policy = IntelligenceExecutionPolicy.accept(task, effort, IntelligenceExecutionOwner.ORDINARY, "test", 3, 8192, 4, 1200L)
            val restored = IntelligenceExecutionPolicy.restore(policy.receipt())
            assertEquals(policy.receipt(), restored.receipt())
            assertTrue("BOUNDED_FACT_REVIEW" in restored.limitReasons)
            assertFalse(restored.planningEnabled)
            assertEquals(3.coerceAtMost(effort.optionalToolCalls), restored.effectiveToolCalls)
            if (effort != IntelligenceEffort.INSTANT) {
                assertTrue(restored.reviewPasses >= 1)
                assertEquals(controller.simpleAllocation(effort.name).reviewTokens, restored.outputFor(IntelligenceWorkflowSession.REVIEW_ROLE))
            }
        }
        val other = IntelligenceExecutionPolicy.accept(task, IntelligenceEffort.PRO, IntelligenceExecutionOwner.GATEWAY, "test", 10, 4000, 4, 0L)
        assertFalse("BOUNDED_FACT_REVIEW" in other.limitReasons)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", IntelligenceExecutionPolicy.digest("abc"))
    }

    @Test
    fun compactReviewKeepsCitedAndContraryReportsWholeWithoutRenumbering() {
        val large = "[S1] Source\nhttps://one.test/a\n" + "Other information. ".repeat(500) + "\n"
        val second = "[S2] Weather\nhttps://two.test/b\nPage excerpt: Toronto reached 23 degrees.\n"
        val third = "[S3] Weather\nhttps://three.test/c\nPage excerpt: Correction, Toronto reached 22 degrees.\n"
        val text = "Evidence\n" + large + second + third
        val fitted = IntelligenceResearchPacket.reviewContext("Toronto weather", text, "It was 23 degrees [S2].", 600, true)
        assertEquals("Evidence\n" + second + third, fitted)
        assertEquals(text, IntelligenceResearchPacket.reviewContext("Toronto", text, "Toronto [S1]", 16000, false))
        val url = "Report https://example.org/article"
        assertEquals("Report ", IntelligenceResearchPacket.reviewContext("Report", url, "", 20, false))
    }

    @Test
    fun onlyCompleteUnrelatedHistoryIsOmittedFromAFactualCheck() {
        val history = listOf(
            "What is the capital of France?" to "Paris.",
            "When was Mars discovered?" to "Known since antiquity.",
            "What is the latest Toronto score?" to "The match was postponed.",
            "Who wrote Hamlet?" to "Shakespeare. Always include bibliographic details.",
            "What is the currency of Brazil?" to "The real."
        )
        assertEquals(setOf(1), controller.redundantForReview("What is the latest Toronto weather?", history))
        assertTrue(controller.redundantForReview("How does that relate to those earlier answers?", history).isEmpty())
        assertTrue(controller.redundantForReview("What dosage is safe?", history).isEmpty())
        assertTrue(controller.redundantForReview("Repeat everything", history).isEmpty())
    }

    @Test
    fun reviewEscalatesWithinTheExistingCeiling() {
        assertEquals(768, controller.reviewBudget(1024, 128, 900, false))
        assertEquals(1024, controller.reviewBudget(1024, 128, 900, true))
        assertEquals(512, controller.reviewBudget(512, 128, 900, false))
        assertEquals(1024, controller.reviewBudget(1024, 2000, 0, false))
    }

    @Test
    fun strictNumberRequestCannotBeSatisfiedByFindingADigitInProse() {
        for (contract in listOf("Answer with the integer only.", "Output only an integer.", "Return a whole number in digits.")) {
            val task = "What is 19 + 23? $contract"
            assertTrue(RequestedNumericAnswer.formatRequested(task))
            assertEquals(null, RequestedNumericAnswer.failure(task, "42"))
            assertEquals("EXPECTED_NUMBER_WITHOUT_UNITS", RequestedNumericAnswer.failure(task, "The answer is 42."))
            assertEquals("INCORRECT_ARITHMETIC_VALUE", RequestedNumericAnswer.failure(task, "43"))
        }
        assertFalse(RequestedNumericAnswer.formatRequested("Do not answer with the integer only."))
        assertFalse(RequestedNumericAnswer.formatRequested("Is the output an integer?"))
    }
}
