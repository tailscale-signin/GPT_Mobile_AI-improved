package dev.chungjungsoo.gptmobile.data.readiness

import org.junit.Assert.assertEquals
import org.junit.Test

class SendPreparationPlannerTest {
    @Test fun wholeGreetingHasNoOptionalWork() {
        listOf("hi", "  Hello!  ", "\u2003Good morning…", "hey?").forEach { text ->
            val plan = SendPreparationPlanner.classify(text.replace("…", "."))
            assertEquals(text, PreparationKind.DIRECT, plan.kind)
            assertEquals(0L, plan.optionalBudgetMillis)
        }
    }

    @Test fun continuationQuotedAndMixedMessagesAreConservative() {
        listOf("yes", "do it", "continue", "retry", "\"hi\"", "Hi, search this", "bonjour", "hi\nremember this").forEach {
            assertEquals(it, PreparationKind.CONTEXTUAL, SendPreparationPlanner.classify(it).kind)
        }
        assertEquals(PreparationKind.DIRECT, SendPreparationPlanner.classify("hi", hasHistory = true).kind)
    }

    @Test fun requiredWorkCannotBeBypassedByGreeting() {
        assertEquals(PreparationKind.REQUIRED_WORK, SendPreparationPlanner.classify("hi", hasAttachments = true).kind)
        assertEquals(PreparationKind.REQUIRED_WORK, SendPreparationPlanner.classify("hi", requiredWorkflow = true).kind)
        assertEquals(PreparationKind.REQUIRED_WORK, SendPreparationPlanner.classify("hi", recovery = true).kind)
        assertEquals(PreparationKind.REQUIRED_WORK, SendPreparationPlanner.classify("hi", synthesis = true).kind)
    }

    @Test fun contextualStagesShareOneDeadline() {
        val plan = SendPreparationPlanner.classify("Explain this algorithm")
        assertEquals(250L, plan.remainingMillis(1_000_000, 1_000_000))
        assertEquals(50L, plan.remainingMillis(1_000_000, 201_000_000))
        assertEquals(0L, plan.remainingMillis(1_000_000, 401_000_000))
    }

    @Test fun toolsGetLongerThanOptionalContextBecauseTheyDecideWhatTheAnswerCanDo() {
        val ordinary = SendPreparationPlanner.classify("What is new in Lisbon this week?")
        // Loading the saved tool settings took 640 to 760 ms on a phone.
        assertEquals(0L, ordinary.remainingMillis(0, 760_000_000))
        assertEquals(740L, ordinary.remainingToolMillis(0, 760_000_000))
        assertEquals(0L, ordinary.remainingToolMillis(0, 1_600_000_000))
        val photos = SendPreparationPlanner.classify("Display it in app", photosRequested = true)
        assertEquals(PreparationKind.CONTEXTUAL, photos.kind)
        assertEquals(250L, photos.optionalBudgetMillis)
        assertEquals(4_000L, photos.remainingToolMillis(0, 1_000_000_000))
        assertEquals(250L, SendPreparationPlanner.classify("Explain this algorithm", instant = true).remainingToolMillis(0, 0))
        assertEquals(0L, SendPreparationPlanner.classify("hi").remainingToolMillis(0, 0))
    }
}
