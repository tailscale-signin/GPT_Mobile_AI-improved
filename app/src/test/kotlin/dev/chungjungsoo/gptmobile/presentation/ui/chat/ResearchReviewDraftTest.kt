package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReviewDraftTest {
    private val question = "Which lighting technique gives the lowest frame time?"
    private val draft = ResearchReviewDraft(question)

    @Test fun eachEffortScopeAndFormatPreservesEditedQuestionIdentityAndDeadline() {
        val targets = listOf(2, 5, 10, 30, 100, 100)
        val limits = ResearchIntelligenceSettings(wallDeadlineSeconds = 1200)
        assertEquals(targets.size, IntelligenceEffort.entries.size)
        IntelligenceEffort.entries.forEachIndexed { i, level ->
            ResearchContentScope.entries.forEach { scope ->
                val choice = MultiSearchResearchSelection(scope = scope, intelligence = limits)
                    .withEffortPreset(level).forResearchEditor()
                assertEquals(level, choice.effortPreset)
                assertEquals(targets[i], choice.presetSourceTarget)
                assertEquals(scope, choice.scope)
                assertEquals(limits, choice.intelligence)
                ResearchOutputFormat.entries.forEach { format ->
                    val edited = draft.copy(rows = draft.rows + "Which scenes exceed 11 ms?", excluded = setOf(1), format = format)
                    assertTrue(edited.valid)
                    val plan = ReviewedResearchPlan.approve(question, edited.selected, edited.format.label)
                    assertEquals(listOf("Q1", "Q3", "Q4"), plan.contract(question).questions.map { it.id })
                    assertEquals("Which scenes exceed 11 ms?", plan.questions.last().text)
                    assertEquals(format, plan.format)
                    assertFalse(plan.matches("Another scene"))
                }
            }
        }
    }

    @Test fun draftRejectsBlankDuplicateAndEmptySelections() {
        assertFalse(draft.copy(rows = emptyList()).valid)
        assertFalse(draft.copy(rows = listOf("  ")).valid)
        assertFalse(draft.copy(rows = listOf("First", " FIRST ")).valid)
        assertFalse(draft.copy(excluded = draft.rows.indices.toSet()).valid)
        assertTrue(draft.copy(rows = listOf("First", ""), excluded = setOf(1)).valid)
    }
}
