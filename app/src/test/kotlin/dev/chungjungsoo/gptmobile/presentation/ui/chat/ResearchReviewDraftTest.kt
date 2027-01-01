package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchContinuation
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReviewDraftTest {
    private val question = "Which lighting technique gives the lowest frame time?"
    private val draft = ResearchReviewDraft(question)

    @Test fun eachEffortScopeAndFormatPreservesEditedQuestionIdentityAndDeadline() {
        val targets = listOf(2, 5, 10, 30, 100, 100, 8)
        val limits = ResearchIntelligenceSettings(wallDeadlineSeconds = 1200)
        assertEquals(targets.size, IntelligenceEffort.entries.take(6).size)
        IntelligenceEffort.entries.take(6).forEachIndexed { i, level ->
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

    @Test fun cancelledConsentRetainsPlanOnlyForTheSameQuestion() {
        val closed = draft.copy(open = false, rows = listOf("Edited"), format = ResearchOutputFormat.DECISION_BRIEF)
        assertTrue(closed.matchesQuestion("  $question  "))
        assertEquals("Edited", closed.copy(open = true).selected.single().text)
        assertEquals(ResearchOutputFormat.DECISION_BRIEF, closed.copy(open = true).format)
        assertFalse(closed.matchesQuestion(""))
        assertFalse(closed.matchesQuestion("A different question"))
    }

    @Test fun disablingUltraAffectsOnlyNewDrafts() {
        IntelligenceEffort.entries.take(6).forEach { level ->
            val original = MultiSearchResearchSelection().withEffortPreset(level)
            assertEquals(level, original.availableForReview(true).effortPreset)
            assertEquals(if (level == IntelligenceEffort.ULTRA) IntelligenceEffort.PRO else level, original.availableForReview(false).effortPreset)
            assertEquals(level, original.effortPreset)
        }
    }

    @Test fun draftRejectsBlankDuplicateAndEmptySelections() {
        assertFalse(draft.copy(rows = emptyList()).valid)
        assertFalse(draft.copy(rows = listOf("  ")).valid)
        assertFalse(draft.copy(rows = listOf("First", " FIRST ")).valid)
        assertFalse(draft.copy(excluded = draft.rows.indices.toSet()).valid)
        assertTrue(draft.copy(rows = listOf("First", ""), excluded = setOf(1)).valid)
    }

    private val origin = ResearchContinuation("report-1", 8, "root", researchHash(question))

    @Test fun recheckMigratesOnlyItsDraftAndNeverTheSourceChat() {
        val pending = PendingResearchRecheck(origin, 0)
        assertTrue(pending.matches(0, question, false))
        val allocated = requireNotNull(pending.allocated(0, 7))
        val restored = requireNotNull(PendingResearchRecheck.restore(Json.encodeToString(allocated)))
        assertEquals(origin, restored.origin)
        assertTrue(restored.matches(7, " $question ", false))
        assertFalse(restored.matches(8, question, false))
        assertFalse(restored.matches(7, "Changed", false))
        assertFalse(restored.matches(7, question, true))
        assertNull(restored.allocated(0, 10))
        assertNull(pending.allocated(7, 10))
        assertNull(pending.allocated(0, 0))
    }

    @Test fun oldPointersAreUsableOnlyInTheirOriginalChat() {
        val legacy = requireNotNull(PendingResearchRecheck.restore(Json.encodeToString(origin)))
        assertTrue(legacy.matches(8, question, false))
        assertFalse(legacy.matches(7, question, false))
        assertNull(PendingResearchRecheck.restore("{"))
    }

    @Test fun narrowedReviewSurvivesRotationAndNewRowsCannotReuseIds() {
        val selected = draft.copy(rows = draft.rows + "A new objective", excluded = setOf(1)).selected
        for (format in ResearchOutputFormat.entries) {
            val approved = ReviewedResearchPlan.approve(question, selected, format.label)
            val source = PendingResearchRecheck(origin, 7, 4L, approved)
            val recheck = requireNotNull(PendingResearchRecheck.restore(Json.encodeToString(source))).draft(question)
            val edited = recheck.copy(rows = recheck.rows + "Compare the remaining scenes", open = false)
            val restored = requireNotNull(ResearchReviewDraft.restore(edited.save(7, false), 7, false))
            assertEquals(edited, restored)
            assertEquals(format, restored.format)
            assertEquals(4L, restored.sourceRevision)
            assertEquals(origin.reportId, restored.sourceReportId)
            assertEquals(listOf("Q1", "Q3", "Q4", "Q5"), restored.selected.map { it.id })
            assertEquals(selected.map { it.text }, restored.rows.take(3))
            assertTrue(restored.valid)
        }
    }

    @Test fun draftRestorationRejectsWrongOwnersPrivateStateAndMalformedRows() {
        val saved = draft.save(7, false)
        assertTrue(draft.save(7, true).isEmpty())
        assertNull(ResearchReviewDraft.restore(saved, 7, true))
        assertNull(ResearchReviewDraft.restore(saved, 8, false))
        assertNull(ResearchReviewDraft.restore(saved.take(3), 7, false))
        assertNull(ResearchReviewDraft.restore(saved.toMutableList().apply { set(3, "obsolete") }, 7, false))
        assertNull(ResearchReviewDraft.restore(saved.toMutableList().apply { set(5, "-1") }, 7, false))
    }

    @Test fun validationNamesOnlyTheOffendingIncludedRow() {
        val edited = draft.copy(rows = listOf("Sun", "SUN ", "  "))
        assertNull(edited.problem(0))
        assertTrue(edited.problem(1).orEmpty().contains("question 1"))
        assertTrue(edited.problem(2).orEmpty().contains("uncheck"))
        assertTrue(edited.copy(excluded = setOf(0, 2)).valid)
        assertFalse(draft.copy(rows = List(13) { "Question $it" }).valid)
    }
}
