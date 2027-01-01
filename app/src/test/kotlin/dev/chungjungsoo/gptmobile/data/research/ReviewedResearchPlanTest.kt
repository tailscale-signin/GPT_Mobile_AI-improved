package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.combinedWriterSystemPrompt
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPacket
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewedResearchPlanTest {
    private val prompt = "Compare texture streaming techniques for VR"
    private val original = suggestResearchQuestions(prompt)
    private val edited = listOf(original.first(), original.last().copy(text = "Which technique avoids frame drops?"), ResearchQuestion("Q4", "How much RAM does each use?"))

    @Test fun longPlansKeepClosingConstraintsAndUseIntentFromAcrossThePrompt() {
        val task = "Investigate VR streaming " + "under load ".repeat(45) + "compare " + "in a studio ".repeat(34) + "on Android 16 only"
        val questions = suggestResearchQuestions(task)
        assertEquals(3, questions.size)
        assertTrue(questions.all { it.text.length <= 500 && "Android 16 only" in it.text && "VR streaming" in it.text })
        assertTrue(questions.any { "criteria" in it.text })
        val terms = archiveResearchTerms("Please research VR streaming from PC devices into Android XR, tracking battery temperature and latency")
        assertEquals(8, terms.size)
        assertEquals("vr", terms.first())
        assertEquals("latency", terms.last())
        val selected = listOf(ResearchQuestion("Q2", "Android 16 latency"))
        val plan = ReviewedResearchPlan.approve(task, selected, "Full report").contract(task)
        assertEquals(listOf("Q2"), plan.queries.flatMap { it.questionIds })
        assertFalse("studio" in plan.json().toString())
    }

    @Test fun savedTurnPreservesEditedIdsScopeAndEffortAcrossAllPresets() {
        val targets = listOf(2, 5, 10, 30, 100, 100)
        for ((index, effort) in IntelligenceEffort.entries.take(6).withIndex()) {
            for (scope in ResearchContentScope.entries) {
                val selection = MultiSearchResearchSelection(scope = scope).withEffortPreset(effort)
                val approved = ReviewedResearchPlan.approve(prompt, edited, "Comparison table")
                val tools = ChatMcpToolConfig(research = selection, reviewedResearchPlan = approved)
                val restored = Json.decodeFromString<ChatMcpToolConfig>(Json.encodeToString(tools))
                assertEquals(targets[index], restored.research?.presetSourceTarget)
                assertEquals(scope, restored.research?.scope)
                assertEquals(effort, restoredResearchEffort(restored.research?.effortPreset, targets[index]))
                assertEquals(approved, restored.reviewedResearchPlan)
                val plan = requireNotNull(restored.reviewedResearchPlan).contract(prompt)
                assertEquals(listOf("Q1", "Q3", "Q4"), plan.questions.map { it.id })
                assertEquals(edited.map { it.text }, plan.questions.map { it.text })
                assertEquals(plan.questions.map { it.id }, plan.queries.flatMap { it.questionIds })
            }
        }
        assertFalse(Json.encodeToString(ChatMcpToolConfig()).contains("reviewedResearchPlan"))
        assertNull(restoredResearchEffort(null, 100))
        assertNull(restoredResearchEffort(null, 87))
        assertEquals(IntelligenceEffort.DEEP, restoredResearchEffort(null, 30))
        assertEquals(IntelligenceEffort.ULTRA, restoredResearchEffort(IntelligenceEffort.ULTRA, 100))
    }

    @Test fun staleEmptyOversizedAndDuplicateQuestionsCannotBeAccepted() {
        val approved = ReviewedResearchPlan.approve(prompt, edited, "Full report")
        assertTrue(runCatching { approved.contract("Another task") }.isFailure)
        assertTrue(runCatching { ReviewedResearchPlan.approve(prompt, edited, "untrusted instructions") }.isFailure)
        for (invalid in listOf(
            emptyList(),
            edited + edited.first().copy(id = "other"),
            edited + edited.last().copy(text = "New text reusing the same ID"),
            listOf(ResearchQuestion("Q1", "   ")),
            listOf(ResearchQuestion("Q1", "x".repeat(501))),
            (1..13).map { ResearchQuestion("Q$it", "Scope $it") }
        )) {
            assertTrue(runCatching { ReviewedResearchPlan.approve(prompt, invalid, "Full report") }.isFailure)
        }
    }

    @Test fun acceptedPlanWinsOverConcurrentPlanningAndOnlyNarrowingIsAllowedAfterStop() = runBlocking {
        val directory = Files.createTempDirectory("approved-research-plan").toFile()
        try {
            val store = ResearchTaskStore(directory)
            val root = "7:4"
            val acceptedPlan = ReviewedResearchPlan.approve(prompt, edited, "Decision brief")
            val task = AcceptedResearchTask(
                taskId = researchHash("task:$root"), rootWorkId = root, chatId = 7, originatingUserMessageId = 4,
                taskText = prompt, intent = "REQUIRED", participantUids = listOf("worker", "writer"), primaryUid = "worker",
                settingsRevision = "settings", sourceAuthorityRevision = "authority", acceptedAt = 1,
                targetSources = 100, effortPreset = IntelligenceEffort.ULTRA, reviewedPlan = acceptedPlan
            )
            assertTrue(runCatching { store.accept(task.copy(taskText = "Unrelated"), false) }.isFailure)
            assertNull(store.accepted(root, false))
            store.accept(task, false)
            val contract = acceptedPlan.contract(prompt)
            assertEquals(contract.json().toString(), store.plan(root, persistent = false))
            val competing = ResearchPlanContract.fallback(prompt)
            assertEquals(contract.json().toString(), store.plan(root, competing.json().toString(), false))
            assertEquals(task, store.accept(task.copy(effortPreset = IntelligenceEffort.PRO, reviewedPlan = null), false))
            val before = requireNotNull(store.questionPlanReview(root, false))
            assertTrue(runCatching { store.narrowQuestionPlan(before, setOf("Q4"), false) }.isFailure)
            store.transition(root, before.attempt.attemptId, before.attempt.generation, ResearchAttemptState.CANCELLED, false)
            val selected = store.narrowQuestionPlan(requireNotNull(store.questionPlanReview(root, false)), setOf("Q4"), false)
            assertEquals(listOf("Q4"), selected.plan.questions.map { it.id })
            assertEquals(ResearchOutputFormat.DECISION_BRIEF, selected.reviewedFormat)
            assertEquals(task, store.accepted(root, false))
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun trustedFormatAloneEntersBothWriterInstructionsAfterRestore() {
        for (format in ResearchOutputFormat.entries) {
            val approved = ReviewedResearchPlan.approve(prompt, edited, format.label)
            val snapshot = ResearchSnapshot(
                task = prompt,
                questionPlan = approved.contract(prompt).questions,
                reviewedFormat = approved.format,
                taskChatId = 7,
                rootWorkId = "7:4",
                taskId = researchHash("task:7:4")
            )
            val restored = requireNotNull(ResearchSnapshot.parse(snapshot.json()))
            assertEquals(format, restored.reviewedFormat)
            val instruction = ResearchDeliveryPacket.build(restored).instruction()
            val combined = combinedWriterSystemPrompt(null, "v1", prompt, researchFormat = format)
            assertTrue(instruction.contains(format.instruction))
            assertTrue(combined.contains(format.instruction))
            assertFalse(combined.contains(edited.last().text))
            val corpus = ResearchCorpus.freeze(restored)
            assertEquals(format.name, corpus.activeQuestionScope(prompt, 7, "7:4")?.text("report_format"))
            assertTrue(runCatching { corpus.activeQuestionScope(prompt, 99, "7:4") }.isFailure)
        }
    }
}
