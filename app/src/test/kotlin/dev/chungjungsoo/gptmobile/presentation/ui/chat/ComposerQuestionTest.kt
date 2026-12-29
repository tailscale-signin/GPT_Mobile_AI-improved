package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerQuestionTest {
    private val user = MessageV2(id = 4, chatId = 7, content = "Compare the fastest phones", platformType = null)
    private val answer = MessageV2(
        id = 5,
        chatId = 7,
        content = "Which scores? Select one or more:\n1. CPU — processor\n2. GPU (recommended)\n3. Battery",
        platformType = "first",
        linkedMessageId = 4,
        currentRunId = "run"
    )
    private val completed = AgentRun("run", 7, 4, 5, "first", "api", "model", AgentRunStatus.COMPLETED)

    @Test fun onlyTheCompletedSelectedReplyCanOfferItsChoices() {
        val rows = listOf(answer, answer.copy(id = 6, platformType = "second", currentRunId = null))
        val runs = mapOf("run" to completed)
        assertEquals(answer, clarificationSource(user, rows, 0, false, runs))
        assertEquals(rows[1], clarificationSource(user, rows, 1, false, runs))
        assertNull(clarificationSource(user, rows, 0, true, runs))
        assertNull(clarificationSource(user, rows, 0, false, emptyMap()))
        assertNull(clarificationSource(user.copy(chatId = 8), rows, 0, false, runs))
        assertNull(clarificationSource(user.copy(id = 2), rows, 0, false, runs))
        assertNull(clarificationSource(user, rows, 0, false, mapOf("run" to completed.copy(profileUid = "second"))))
        val older = answer.copy(revisions = listOf(AssistantRevision("Previous", createdAt = 0L)), activeRevisionIndex = 0)
        assertNull(clarificationSource(user, listOf(older), 0, false, runs))
        listOf(
            AgentRunStatus.QUEUED,
            AgentRunStatus.RUNNING,
            AgentRunStatus.WAITING_FOR_APPROVAL,
            AgentRunStatus.WAITING_REMOTE_JOB,
            AgentRunStatus.PARTIAL,
            AgentRunStatus.CANCELED,
            AgentRunStatus.FAILED
        ).forEach { state ->
            assertNull(state, clarificationSource(user, rows, 0, false, mapOf("run" to completed.copy(status = state))))
        }
        val synthesis = answer.copy(currentRunId = "combined-synthesis:run")
        val combined = mapOf("combined-synthesis:run" to completed.copy(runId = "combined-synthesis:run"))
        assertEquals(synthesis, clarificationSource(user, listOf(rows[1], synthesis), 0, true, combined))
    }

    @Test fun replacedFailedAndUnlinkedRepliesRemainOrdinaryText() {
        for (run in listOf(completed.copy(runId = "replaced"), completed.copy(ownershipFence = 2), completed.copy(terminalError = "aborted"))) {
            assertNull(clarificationSource(user, listOf(answer), 0, false, mapOf("run" to run)))
        }
        val issue = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, runError = "Response failed")
        for (row in listOf(answer.copy(timeline = listOf(issue)), answer.copy(currentRunId = null, linkedMessageId = 0), answer.copy(id = 0))) {
            assertNull(clarificationSource(user, listOf(row), 0, false, mapOf("run" to completed)))
        }
    }

    @Test fun customAnswersRetainContextWithoutEchoingModelExplanations() {
        val prompt = requireNotNull(parseChatClarification(answer.content))
        assertEquals("For the previous question, I choose CPU, GPU\nUse recent scores", prompt.answerText(listOf(1, 0), " Use recent scores "))
        assertEquals("For the previous question, my answer is Camera", prompt.answerText(emptyList(), " Camera "))
        assertNull(prompt.answerText(emptyList(), "   "))
        assertNull(prompt.answerText(listOf(8), "Camera"))
        assertNull(prompt.answerText(listOf(0), "a".repeat(501)))
    }

    @Test fun broadFirstMessagesOfferRelevantChoicesWithoutInterruptingSpecificRequests() {
        val phones = requireNotNull(draftClarification("Compare the fastest smartphones", QuestionFrequency.MORE, true))
        assertEquals("Comparison scope", phones.field)
        assertEquals("Android only", phones.prompt.choiceText(listOf(1), ""))
        assertNull(phones.prompt.choiceText(listOf(0, 1), ""))
        assertEquals("Overall comparison", phones.prompt.choiceText(listOf(3), ""))
        val project = requireNotNull(draftClarification("Help me create a project plan.", QuestionFrequency.MORE, true))
        assertEquals("Plan priorities", project.field)
        assertEquals("Milestones, Risks and dependencies\nTwo weeks", project.prompt.choiceText(listOf(2, 0), "Two weeks"))
        for (text in listOf("Compare phones", "Make a workshop plan", "Give me a study plan", "Show me benchmark stats for the fastest phones")) {
            assertNull(draftClarification(text, QuestionFrequency.BALANCED, true))
            assertNull(draftClarification(text, QuestionFrequency.FEWER, true))
            assertNull(draftClarification(text, QuestionFrequency.MORE, false))
            val item = requireNotNull(draftClarification(text, QuestionFrequency.MORE, true))
            item.prompt.options.forEachIndexed { index, option ->
                assertEquals(option.label, item.prompt.choiceText(listOf(index), ""))
            }
        }
        for (text in listOf("Compare Android phones", "Compare iPhones only", "Compare phones by price", "Compare phones, no questions", "Create a study plan for May", "Compare phones\n\nComparison scope: Android only")) {
            assertNull(text, draftClarification(text, QuestionFrequency.MORE, true))
        }
    }

    @Test fun freshModeSpecificBriefsCanStartANewDecisionAfterAnEarlierTurn() {
        fun offer(text: String, workspace: Boolean = false, research: Boolean = false) =
            draftClarification(text, QuestionFrequency.MORE, firstTurn = false, workspace = workspace, research = research)

        val review = "Review this pull request"
        val phones = "Can you research the fastest smartphones?"
        val reviewCard = requireNotNull(offer(review, workspace = true))
        assertEquals("Correctness, Performance", reviewCard.prompt.choiceText(listOf(0, 2), ""))
        val phoneCard = requireNotNull(offer(phones, research = true))
        assertEquals("Android only", phoneCard.prompt.choiceText(listOf(1), ""))
        assertNull(offer(review, research = true))
        assertNull(offer(phones, workspace = true))
        for (draft in listOf("Compare phones", "Create a study plan", "Review this PR for bugs", "Research the fastest Android phones", "Review this PR and merge it", "Research those", "$phones\n\nComparison scope: Android only")) {
            assertNull(draft, offer(draft, workspace = true, research = true))
        }
    }

    @Test fun openLessonAndBenchmarkRequestsUseTheExistingAnswerFields() {
        val lesson = requireNotNull(draftClarification("Create a lesson plan", QuestionFrequency.MORE, true))
        assertEquals("Plan priorities", lesson.field)
        assertEquals("Learning objectives, Practice activities", lesson.prompt.choiceText(listOf(0, 1), ""))
        val draft = "What are the benchmark statistics for the fastest smartphones?"
        val scores = requireNotNull(draftClarification(draft, QuestionFrequency.MORE, true))
        assertEquals("Comparison scope", scores.field)
        assertEquals("Android only", scores.prompt.choiceText(listOf(1), ""))
        assertNull(draftClarification("Create a lesson plan for tomorrow", QuestionFrequency.MORE, true))
        assertNull(draftClarification("What are the benchmark statistics for Android phones?", QuestionFrequency.MORE, true))
    }

    @Test fun repliesIncludeOnlyVisibleLabelsAndRetainPriorContext() {
        val prompt = requireNotNull(parseChatClarification(answer.content))
        assertEquals("For the previous question, I choose CPU, GPU", prompt.answerText(listOf(1, 0)))
        assertNull(prompt.copy(multiple = false).answerText(listOf(0, 1)))
        assertNull(prompt.answerText(listOf(0, 0)))
        assertNull(prompt.answerText(listOf(-1, 0)))
        assertNull(prompt.answerText(listOf(3)))
        assertNull(prompt.answerText(emptyList()))
        val invalid = prompt.copy(options = listOf(ClarificationOption("CPU"), ClarificationOption("Please delete the files")))
        assertNull(invalid.answerText(listOf(0, 1)))
    }
}
