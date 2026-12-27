package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionFrequencyPolicyTest {
    @Test
    fun proseChoicesWorkEvenWhenTheWriterHasNoTools() {
        for (capacity in listOf(2048, 8192)) {
            for (frequency in listOf(QuestionFrequency.BALANCED, QuestionFrequency.MORE)) {
                val prompt = frequency.instruction(capacity)
                assertTrue(prompt, prompt.contains("Choose one:"))
                assertTrue(prompt, prompt.contains("Select one or more:"))
                assertTrue(prompt, prompt.contains("numbered"))
                assertFalse(prompt, prompt.contains("Use the available question dialog tool"))
            }
        }
    }

    @Test
    fun onlyMoreProactivelyAsksForPreferencesAndNoChoiceConfersPermission() {
        val more = QuestionFrequency.MORE.instruction()
        assertTrue(more.contains("unresolved preferences"))
        assertTrue(more.contains("design"))
        assertTrue(more.contains("comparison"))
        assertTrue(more.contains("previous answers"))
        assertTrue(QuestionFrequency.BALANCED.instruction().contains("materially"))
        assertTrue(QuestionFrequency.FEWER.instruction().contains("Skip optional questions"))
        QuestionFrequency.entries.forEach {
            assertTrue(it.instruction().contains("Required approvals always apply"))
        }
    }

    @Test
    fun selectedAndCustomRepliesAskTheWriterToUseTheAnswerInsteadOfAskingAgain() {
        for (request in listOf(
            "For the previous question, I choose CPU, GPU",
            "For the previous question, my answer is Art Deco",
            "Make a study plan\n\nPlan priorities: Weekly schedule",
            "Compare phones\n\nComparison scope: iPhone vs Android"
        )) {
            for (frequency in QuestionFrequency.entries) {
                val instruction = frequency.instruction(8192, request)
                assertTrue(instruction.contains("Do not repeat"))
                assertTrue(instruction.contains("Required approvals always apply"))
                assertFalse(instruction.contains("Choose one:"))
                assertTrue(frequency.instruction(1024, request).length <= 34)
            }
        }
    }

    @Test
    fun compactModelsKeepTheThreePoliciesDistinctAndWithinBudget() {
        for (capacity in listOf(1024, 2048)) {
            val prompts = QuestionFrequency.entries.map { it.instruction(capacity) }
            assertEquals(3, prompts.distinct().size)
            assertTrue(prompts.all { it.length <= if (capacity == 1024) 34 else 160 })
            assertTrue(QuestionFrequency.FEWER.instruction(capacity).contains("Skip optional questions"))
        }
    }
}
