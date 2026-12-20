package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptivePlanningOutputTest {
    private fun policy(
        effort: IntelligenceEffort,
        output: Int = 4096,
        task: String = "Research and compare multiple sources"
    ) =
        IntelligenceExecutionPolicy.accept(
            task,
            effort,
            IntelligenceExecutionOwner.ORDINARY,
            "profile",
            64,
            output,
            4,
            1000L
        )

    @Test fun freshPlansGetMoreRoomWithinAcceptedCeiling() {
        val role = IntelligenceWorkflowSession.PLAN_ROLE
        assertEquals(1024, policy(IntelligenceEffort.BALANCED).outputFor(role))
        assertEquals(1536, policy(IntelligenceEffort.DEEP).outputFor(role))
        assertEquals(2048, policy(IntelligenceEffort.PRO).outputFor(role))
        assertEquals(600, policy(IntelligenceEffort.PRO, 600).outputFor(role))
    }

    @Test fun complexResearchCannotUseTheSingleQuestionShortcut() {
        for (task in listOf(
            "Research and compare multiple sources",
            "Research competing explanations: evaluate alternatives",
            "Research the topic and list its trade-offs",
            "Research the topic; research the alternatives",
            "Research the topic in comprehensive detail"
        )) {
            val accepted = policy(IntelligenceEffort.PRO, task = task)
            assertTrue(task, accepted.planningEnabled)
            assertFalse(task, "PRO_RESEARCH_PLAN_SKIPPED" in accepted.limitReasons)
            assertEquals(task, 2048, accepted.outputFor(IntelligenceWorkflowSession.PLAN_ROLE))
            assertEquals(task, 2, accepted.reviewPasses)
            assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
        }
        val single = policy(IntelligenceEffort.PRO, task = "Research pregnancy risks for mothers over 40")
        assertFalse(single.planningEnabled)
        assertTrue("PRO_RESEARCH_PLAN_SKIPPED" in single.limitReasons)
        assertEquals(2, single.reviewPasses)
    }

    @Test fun contextDependentResearchRetainsPlanning() {
        for (task in listOf(
            "Research this topic",
            "Research my previous request",
            "Research the same approach",
            "Research it"
        )) {
            val accepted = policy(IntelligenceEffort.PRO, task = task)
            assertTrue(task, accepted.planningEnabled)
            assertFalse(task, "PRO_RESEARCH_PLAN_SKIPPED" in accepted.limitReasons)
            assertEquals(task, 2048, accepted.outputFor(IntelligenceWorkflowSession.PLAN_ROLE))
            assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
        }
        val selfContained = policy(IntelligenceEffort.PRO, task = "Research Ottawa population")
        assertFalse(selfContained.planningEnabled)
        assertTrue("PRO_RESEARCH_PLAN_SKIPPED" in selfContained.limitReasons)
    }

    @Test fun contextDependentVitalStatusRetainsPlanning() {
        for (task in listOf(
            "Is he alive?",
            "Has she died?",
            "Did my previous professor die?",
            "Is that person dead?",
            "ia he alive?"
        )) {
            val accepted = policy(IntelligenceEffort.PRO, task = task)
            assertFalse(task, IntelligenceExecutionPolicy.atomicLookup(task))
            assertTrue(task, accepted.planningEnabled)
            assertFalse(task, "ATOMIC_FACT_PLAN_SKIPPED" in accepted.limitReasons)
            assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
        }
        val named = "Is William Shakespeare alive?"
        assertTrue(IntelligenceExecutionPolicy.atomicLookup(named))
        val accepted = policy(IntelligenceEffort.PRO, task = named)
        assertFalse(accepted.planningEnabled)
        assertTrue("ATOMIC_FACT_PLAN_SKIPPED" in accepted.limitReasons)
        assertEquals(2, accepted.reviewPasses)
    }

    @Test fun possessiveAndIndefiniteReferencesRetainPlanning() {
        for (task in listOf(
            "Research his career",
            "Research her biography",
            "Research their publication history",
            "Research its history",
            "Research somebody's biography"
        )) {
            assertTrue(task, AdaptiveIntelligenceController.classify(task).ambiguous)
            val accepted = policy(IntelligenceEffort.PRO, task = task)
            assertTrue(task, accepted.planningEnabled)
            assertFalse(task, "PRO_RESEARCH_PLAN_SKIPPED" in accepted.limitReasons)
            assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
        }
        for (task in listOf(
            "Is his father alive?",
            "Has her sister died?",
            "Did their manager die?",
            "Is its owner alive?",
            "Is someone alive?",
            "ia his father alive?"
        )) {
            assertFalse(task, IntelligenceExecutionPolicy.atomicLookup(task))
            assertEquals(task, IntelligenceExecutionPolicy.lookupQuery(task))
            val accepted = policy(IntelligenceEffort.PRO, task = task)
            assertTrue(task, accepted.planningEnabled)
            assertFalse(task, "ATOMIC_FACT_PLAN_SKIPPED" in accepted.limitReasons)
        }
        assertTrue(IntelligenceExecutionPolicy.atomicLookup("Is William Shakespeare alive?"))
        val narrow = policy(IntelligenceEffort.PRO, task = "Research Ottawa population")
        assertFalse(narrow.planningEnabled)
        assertTrue("PRO_RESEARCH_PLAN_SKIPPED" in narrow.limitReasons)
    }

    @Test fun factShapedComplexQuestionsRetainAdaptivePlanning() {
        for (task in listOf(
            "What are the differences between Kotlin and Java?",
            "What are 5 examples of renewable resources?",
            "What is the population of Ottawa and Toronto?"
        )) {
            assertEquals(task, IntelligenceTaskKind.FACT_LOOKUP, IntelligenceExecutionPolicy.classify(task))
            val accepted = policy(IntelligenceEffort.PRO, output = 600, task = task)
            assertTrue(task, accepted.planningEnabled)
            assertEquals(task, 600, accepted.outputFor(IntelligenceWorkflowSession.PLAN_ROLE))
            assertFalse(task, "DIRECT_TASK_SUFFICIENT" in accepted.limitReasons)
            assertTrue(
                task,
                IntelligenceExecutionPolicy.shouldBufferAnswer(task, IntelligenceEffort.PRO, IntelligenceExecutionOwner.ORDINARY, 600, 4)
            )
            assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
        }
        val direct = "What is the population of Ottawa?"
        assertFalse(policy(IntelligenceEffort.PRO, task = direct).planningEnabled)
        assertFalse(
            IntelligenceExecutionPolicy.shouldBufferAnswer(direct, IntelligenceEffort.PRO, IntelligenceExecutionOwner.ORDINARY, 4096, 4)
        )
    }

    @Test fun highRiskFactQuestionsRetainAdaptivePlanning() {
        for (task in listOf(
            "What dose of ibuprofen can a child take?",
            "What are the tax rules for contractors?",
            "What is a safe dose of lithium?"
        )) {
            assertEquals(task, IntelligenceTaskKind.FACT_LOOKUP, IntelligenceExecutionPolicy.classify(task))
            assertTrue(task, AdaptiveIntelligenceController.classify(task).highRisk)
            for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
                val accepted = policy(effort, output = 600, task = task)
                assertTrue(task, accepted.planningEnabled)
                assertEquals(task, 600, accepted.outputFor(IntelligenceWorkflowSession.PLAN_ROLE))
                assertFalse(task, "DIRECT_TASK_SUFFICIENT" in accepted.limitReasons)
                assertTrue(
                    task,
                    IntelligenceExecutionPolicy.shouldBufferAnswer(task, effort, IntelligenceExecutionOwner.ORDINARY, 600, 4)
                )
                assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
            }
        }
        val ordinary = "What is the population of Ottawa?"
        assertFalse(policy(IntelligenceEffort.PRO, task = ordinary).planningEnabled)
        assertFalse(policy(IntelligenceEffort.PRO, output = 128, task = "What is a safe dose of lithium?").planningEnabled)
    }

    @Test fun contextDependentFactQuestionsRetainAdaptivePlanning() {
        for (task in listOf(
            "What is his name?",
            "Where is her office?",
            "What is their address?",
            "Who is that person?",
            "What is the previous result?",
            "Where is it?"
        )) {
            assertEquals(task, IntelligenceTaskKind.FACT_LOOKUP, IntelligenceExecutionPolicy.classify(task))
            assertTrue(task, AdaptiveIntelligenceController.classify(task).ambiguous)
            for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
                val accepted = policy(effort, output = 600, task = task)
                assertTrue(task, accepted.planningEnabled)
                assertEquals(task, 600, accepted.outputFor(IntelligenceWorkflowSession.PLAN_ROLE))
                assertFalse(task, "DIRECT_TASK_SUFFICIENT" in accepted.limitReasons)
                assertFalse(task, "BOUNDED_FACT_REVIEW" in accepted.limitReasons)
                assertTrue(
                    task,
                    IntelligenceExecutionPolicy.shouldBufferAnswer(task, effort, IntelligenceExecutionOwner.ORDINARY, 600, 4)
                )
                assertEquals(accepted.receipt(), IntelligenceExecutionPolicy.restore(accepted.receipt()).receipt())
            }
        }
        val direct = "Where is Ottawa?"
        assertFalse(policy(IntelligenceEffort.PRO, task = direct).planningEnabled)
        assertFalse(policy(IntelligenceEffort.PRO, output = 128, task = "Where is it?").planningEnabled)
        assertFalse(policy(IntelligenceEffort.INSTANT, task = "Where is it?").planningEnabled)
    }

    @Test fun retainedPlansKeepOriginalAllocation() {
        val role = IntelligenceWorkflowSession.PLAN_ROLE
        val fresh = policy(IntelligenceEffort.PRO)
        assertTrue("ADAPTIVE_PLAN_OUTPUT" in fresh.limitReasons)
        assertEquals(fresh.outputFor(role), IntelligenceExecutionPolicy.restore(fresh.receipt()).outputFor(role))
        val oldReasons = JsonArray(fresh.limitReasons.filterNot { it == "ADAPTIVE_PLAN_OUTPUT" }.map(::JsonPrimitive))
        val oldPayload = JsonObject(fresh.receipt().filterKeys { it != "policyId" } + ("limitReasons" to oldReasons))
        val oldReceipt = JsonObject(oldPayload + ("policyId" to JsonPrimitive(IntelligenceExecutionPolicy.digest(oldPayload.toString()))))
        assertEquals(768, IntelligenceExecutionPolicy.restore(oldReceipt).outputFor(role))
    }
}
