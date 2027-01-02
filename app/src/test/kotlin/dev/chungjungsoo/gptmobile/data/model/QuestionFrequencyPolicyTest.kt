package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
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
    fun effortChangesChoiceDepthWithoutChangingFrequencyOrPermissions() {
        val expected = mapOf(
            IntelligenceEffort.INSTANT to "Give 2 concrete numbered options",
            IntelligenceEffort.FAST to "Give 2–3 concrete numbered options",
            IntelligenceEffort.MEDIUM to "Give 2–4 concrete numbered options",
            IntelligenceEffort.BALANCED to "Give 2–4 concrete numbered options",
            IntelligenceEffort.DEEP to "key trade-off",
            IntelligenceEffort.PRO to "costliest unresolved decision",
            IntelligenceEffort.ULTRA to "downstream decisions"
        )
        assertEquals(IntelligenceEffort.entries.toSet(), expected.keys)
        for ((effort, guidance) in expected) {
            val prompt = QuestionFrequency.MORE.instruction(effort = effort)
            assertTrue(prompt, prompt.contains(guidance))
            assertTrue(prompt, prompt.contains("Choose one:") && prompt.contains("Select one or more:"))
            assertTrue(prompt, prompt.contains("Required approvals always apply"))
            assertTrue(QuestionFrequency.BALANCED.instruction(effort = effort).contains("materially"))
            assertTrue(QuestionFrequency.FEWER.instruction(effort = effort).contains("Skip optional questions"))
        }
    }

    @Test
    fun voiceUsesShortSpokenChoicesAcrossEffortsAndKeepsTheSelectedLanguage() {
        for (effort in IntelligenceEffort.entries) {
            val prompt = QuestionFrequency.MORE.instruction(effort = effort, voice = true)
            assertTrue(prompt, prompt.contains("two brief numbered choices"))
            assertTrue(prompt, prompt.contains("selected reply language"))
            assertTrue(prompt, prompt.contains("No Markdown"))
            assertTrue(prompt, prompt.contains("Choose one:") && prompt.contains("Select one or more:"))
            assertFalse(prompt, prompt.contains("(recommended)"))
            assertFalse(prompt, prompt.contains("user's language"))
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
            "Compare phones\n\nComparison scope: iPhone vs Android",
            "Review this PR\n\nReview focus: Tests",
            "For the previous question, I choose Android only"
        )) {
            for (frequency in QuestionFrequency.entries) {
                val instruction = frequency.instruction(8192, request)
                assertTrue(instruction.contains("Do not repeat"))
                assertTrue(instruction.contains("Required approvals always apply"))
                assertFalse(instruction.contains("Choose one:"))
                assertTrue(frequency.instruction(1024, request).length <= 34)
                for (effort in IntelligenceEffort.entries) {
                    assertEquals(instruction, frequency.instruction(8192, request, effort))
                    assertEquals(instruction, frequency.instruction(8192, request, effort, voice = true))
                }
            }
        }
    }

    @Test
    fun compactModelsKeepTheThreePoliciesDistinctAndWithinBudget() {
        for (capacity in listOf(1024, 2048)) {
            for (effort in IntelligenceEffort.entries) {
                for (voice in listOf(false, true)) {
                    val prompts = QuestionFrequency.entries.map { it.instruction(capacity, effort = effort, voice = voice) }
                    assertEquals(3, prompts.distinct().size)
                    assertTrue(prompts.all { it.length <= if (capacity == 1024) 34 else 160 })
                    assertTrue(prompts.first().contains("Skip optional questions"))
                    if (capacity == 2048) assertTrue(prompts.drop(1).all { "numbered" in it })
                }
            }
        }
    }
}
