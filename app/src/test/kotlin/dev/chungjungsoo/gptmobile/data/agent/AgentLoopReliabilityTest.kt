package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter
import dev.chungjungsoo.gptmobile.data.queue.blockRepairContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replays the shapes captured from chat 4 of build 155, where finished answers were replaced by a failure report. */
class AgentLoopReliabilityTest {
    private val request = "Diagnose CI failures on the selected revision."
    private val capturedDiagram =
        """{"version":1,"type":"diagram","title":"Confirmed failure path","columns":["From","To"],"rows":[["main at c9fced250f4ef90490039ad6df25cff9f4f9a894","Speech engine smoke run 51981280002, attempt 1"],["Run","Job 160718080202: Real Kokoro JNI lifecycle and compiled contexts"],["Step 6: Prepare verified model, native build and runtime inputs","prepare_kokoro_native_host.py calls checked_download(MODEL, model.tar.bz2)"],["Pinned or bounded artifact-size guard","ValueError: Download exceeds the pinned or bounded artifact size; process exits with code 1"]]}"""

    private fun fence(body: String) = "```gptmobile-visual\n$body\n```\n"
    private fun draft(visual: String) = "The CI failure is a rejected model download.\n\n$visual\nUpdate the pinned archive after you check its origin."
    private fun session(vararg events: ProviderEvent) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events)
    }

    private fun run(draft: String, saved: MutableList<Pair<String, Boolean>> = mutableListOf(), rewrite: () -> AgentProviderSession): List<ProviderEvent> = runBlocking {
        AnswerValidationSession(
            session(ProviderEvent.TextDelta(draft), ProviderEvent.Completed),
            request,
            save = { text, satisfied -> saved += text to satisfied }
        ) { _, _, _ -> rewrite() }.streamRound(emptyList(), emptyList()).toList()
    }

    private fun List<ProviderEvent>.text() = filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }

    @Test fun capturedLongLabelsBecomeATableAndNeedNoRewrite() {
        val parsed = requireNotNull(VisualFenceAdapter.parse(null, capturedDiagram))
        assertEquals("table", parsed.type)
        assertEquals(4, parsed.rows.size)
        assertTrue(parsed.rows.flatten().any { it.startsWith("ValueError: Download exceeds") })

        val original = draft(fence(capturedDiagram))
        val events = run(original) { error("A valid answer must not open a paid rewrite") }
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(original, events.text())
    }

    @Test fun ordinaryDiagramsAndInvalidEdgesKeepTheirRules() {
        fun diagram(rows: String) = AnswerDataset.parse("""{"version":1,"type":"diagram","title":"Flow","columns":["From","To"],"rows":[$rows]}""")
        assertEquals("diagram", diagram("""["A","B"],["B","C"]""")?.type)
        assertEquals("diagram", diagram("""["${"a".repeat(64)}","B"]""")?.type)
        assertEquals("table", diagram("""["${"a".repeat(65)}","B"]""")?.type)
        assertNull(diagram("""["","B"]"""))
        assertNull(diagram("""["A","B"],["A","B"]"""))
        assertNull(diagram("""["${"a".repeat(257)}","B"]"""))
        assertNull(diagram((1..17).joinToString(",") { """["S$it","T$it"]""" }))
    }

    @Test fun rejectedChartCorrectionKeepsTheWrittenAnswer() {
        val broken = fence("""{"version":1,"type":"diagram","title":"Path","columns":["From","To"],"rows":[["A"]]}""")
        // The captured correction returned a second full answer instead of one fence.
        val corrections = listOf<() -> AgentProviderSession>(
            { session(ProviderEvent.TextDelta("# CI diagnosis\n\nA complete second answer."), ProviderEvent.Completed) },
            { session(ProviderEvent.Failed("Writer unavailable")) },
            { session(ProviderEvent.TextDelta("```gptmobile-visual\n{"), ProviderEvent.Failed("Connection closed")) }
        )
        for (correction in corrections) {
            val saved = mutableListOf<Pair<String, Boolean>>()
            val events = run(draft(broken), saved, correction)
            assertEquals(ProviderEvent.Completed, events.last())
            assertFalse(events.any { it is ProviderEvent.Failed })
            val shown = events.text()
            assertTrue(shown.startsWith("The CI failure is a rejected model download."))
            assertTrue(shown.endsWith("Update the pinned archive after you check its origin."))
            assertTrue(AnswerBlockRepair.OMITTED_VISUAL in shown)
            assertFalse("gptmobile-visual" in shown)
            assertEquals(shown to true, saved.last())
        }
    }

    @Test fun acceptedChartCorrectionStillReplacesOnlyItsFence() {
        val broken = fence("""{"version":1,"type":"diagram","title":"Path","columns":["From","To"],"rows":[["A"]]}""")
        val fixed = fence("""{"version":1,"type":"diagram","title":"Path","columns":["From","To"],"rows":[["A","B"]]}""")
        val events = run(draft(broken)) { session(ProviderEvent.TextDelta(fixed), ProviderEvent.Completed) }
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(draft(fixed), events.text())
        assertEquals(1, AnswerDatasetProjection.visualRanges(events.text()).size)
    }

    @Test fun chartCorrectionRequestHoldsOnlyTheRuleAndTheBlock() {
        val block = fence("""{"version":1,"type":"diagram","title":"Path","columns":["From","To"],"rows":[["A"]]}""")
        val turns = listOf("An older task", "Diagnose CI.\nAcceptance criteria: many").map { ConversationTurn(MessageV2(content = it, platformType = null), null, isCurrentTurn = it.startsWith("Diagnose")) }
        val repair = blockRepairContext(turns, AnswerBlockRepair.instruction(block), block).single().userMessage.content
        assertTrue(repair.startsWith("Return only one corrected gptmobile-visual"))
        assertTrue(repair.endsWith(block))
        assertTrue("1 to 64 characters" in repair)
        assertFalse("Acceptance criteria" in repair)
        assertFalse("older task" in repair)
    }

    @Test fun demoCorrectionKeepsItsStrictFailure() {
        val chart = AnswerBlockRepair.plan(draft(fence("{\"version\":1}")), listOf("INVALID_OR_INCOMPLETE_VISUAL"))
        assertNotNull(chart?.withoutVisual())
        // A requested demo is the answer itself, so leaving it out would hide a real failure.
        val demo = requireNotNull(AnswerBlockRepair.plan("Here is the demo.\n\n```nexus-ui\n{\"version\":1}\n```\n", listOf(AnswerBlockRepair.INVALID_DEMO)))
        assertTrue(demo.isDemo)
        assertNull(demo.withoutVisual())
    }
}
