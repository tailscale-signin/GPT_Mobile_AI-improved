package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.COMBINED_RECOVERY_MARKER
import dev.chungjungsoo.gptmobile.data.agent.ChartIntelligence
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.GatewayMessagePartRecord
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.github.GatewayLogicalMessageAssembler
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter
import dev.chungjungsoo.gptmobile.data.research.feature.researchResponseBlocks
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceReplyProjectionCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Check that the actual inputs to the chat renderer still contain one intact, selectable dataset. */
class AnswerChartRouteTest {
    private val question = MessageV2(id = 1, chatId = 8, platformType = null, content = "Compare results")
    private val reply = MessageV2(id = 2, chatId = 8, linkedMessageId = 1, platformType = "a", currentRunId = "run-a", ownershipFence = 7, content = chart(42))

    private fun chart(value: Int): String = """
        ```json
        {"type":"bar","title":"Comparison","labels":["PR #12","Baseline"],

        "values":[$value,0]}
        ```
    """.trimIndent()

    private fun assertChart(text: String, expected: Int) {
        val range = AnswerDatasetProjection.visualRanges(text).single()
        val fence = text.substring(range).trimEnd()
        assertEquals(chart(expected), fence)
        val body = fence.substringAfter('\n').substringBeforeLast('\n')
        val dataset = requireNotNull(VisualFenceAdapter.parse("json", body))
        assertTrue(dataset.supportsSeriesChart)
        assertEquals(listOf(listOf("PR #12", expected.toString()), listOf("Baseline", "0")), dataset.rows)
    }

    @Test fun allNineDeliveryPathsPreserveRankedRowsAtEveryEffort() = runBlocking {
        val prompts = mutableSetOf<String>()
        val cases = mutableSetOf<Pair<String, IntelligenceEffort>>()
        for (effort in IntelligenceEffort.entries.take(6)) {
            val task = "Show a chart of benchmark rankings"
            val guidance = ChartIntelligence.instruction(task, effort, 8192)
            assertTrue("grouped-bar" in guidance)
            prompts.add(guidance)
            val score = 100 + effort.ordinal
            val fence = "```gptmobile-visual\n" +
                """{"version":2,"type":"bar","title":"Results","columns":["Device","Score"],"rows":[["PR #12",$score],["Other",23]],"valueUnit":"pts","dataStatus":"observed"}""" +
                "\n```"
            val message = reply.copy(content = fence)
            val second = reply.copy(id = 3, platformType = "b")
            val single = groupPersistedMessages(listOf(question, message), listOf("a"), question.chatId)
            val multi = groupPersistedMessages(listOf(question, second, message), listOf("a", "b"), question.chatId)
            val combined = combinedVisibleAnswer("$fence\n\n$COMBINED_RECOVERY_MARKER\n${chart(0)}", debugMode = false)
            val research = researchResponseBlocks("Result [S1].\n\n$fence", splitParagraphs = true)
            val voice = VoiceReplyProjectionCache().update(single.assistantMessages, AgentRunStatus.COMPLETED) { AgentRunStatus.COMPLETED }.single()
            val routes = linkedMapOf(
                "Single" to prepareAssistantDisplay(single.assistantMessages.single().single().effectiveContent(), combined = false).response,
                "Multi" to ConversationTurnIndex().replies(multi, question.id).single { it.platformType == "a" }.effectiveContent(),
                "Combined" to prepareAssistantDisplay(combined, combined = true).response,
                "GitHub" to linkifyGitHubAssistantReferences("PR #12\n\n$fence", GitHubAssistantReferenceContext("owner", "project", "https://github.com")),
                "Research" to research.single { "```gptmobile-visual" in it.text }.text,
                "Gateway" to assembleGatewayAnswer(fence),
                "Voice" to voice.text
            )
            for (room in listOf(ChatRoomV2(title = "Private", privacyModeEnabled = true), ChatRoomV2(title = "Temporary", isTemporary = true))) {
                assertTrue(room.ephemeralCharts())
                routes[room.title] = prepareAssistantDisplay(message.effectiveContent(), combined = false).response
            }
            for ((name, text) in routes) {
                val local = requireNotNull(ChartIntelligence.display("Use charts", text)) { "$name / $effort" }
                val block = local.substring(AnswerDatasetProjection.visualRanges(local).single())
                val dataset = requireNotNull(VisualFenceAdapter.parse(null, block.trim().substringAfter('\n').substringBeforeLast('\n')))
                assertEquals("grouped-bar", dataset.type)
                assertEquals("pts", dataset.valueUnit)
                assertEquals("observed", dataset.dataStatus)
                assertEquals(listOf("PR #12", score.toString()), dataset.rows.first())
                assertEquals(ChartView.OVERVIEW, ChartSelection().view)
                assertEquals(ChartPalette.SPECTRUM, ChartPalette.from(null))
                ChartView.entries.forEach { view ->
                    val selection = ChartSelection(view).bounded(dataset)
                    assertEquals(listOf(0, 1), selection.visibleRows(selection.orderedRows(dataset)))
                    assertEquals((score - 23).toBigDecimal().stripTrailingZeros(), selection.difference(dataset))
                    val mode = when (view) {
                        ChartView.OVERVIEW -> "overview"
                        ChartView.SPOTLIGHT -> "grouped-bar"
                        ChartView.HEAD_TO_HEAD -> "head-to-head"
                    }
                    val exports = ChartPalette.entries.map { palette ->
                        val tones = ChartExportInk(palette, listOf(0, 1), listOf(1))
                        val svg = ChartExport.svg(dataset, mode, dataset.seriesScale(), tones)
                        assertTrue("PR #12" in svg && "Other" in svg && "pts" in svg)
                        svg
                    }
                    assertEquals(3, exports.distinct().size)
                }
                cases += name to effort
            }
        }
        assertEquals(7, prompts.size)
        assertEquals(63, cases.size)
    }

    @Test fun singleStreamKeepsPartialJsonHiddenAndRejectsUpdatesFromSupersededRuns() {
        val partial = reply.copy(content = reply.content.dropLast(3))
        val stored = groupPersistedMessages(listOf(question, partial), listOf("a"), question.chatId)
        val overlay = ConversationLiveOverlay()
        fun visible(update: MessageV2): String = overlay.project(stored, mapOf(reply.id to update)).assistantMessages.single().single().effectiveContent()

        val incomplete = visible(reply.copy(ownershipFence = 6))
        assertEquals(partial.content, incomplete)
        assertEquals(incomplete, visible(reply.copy(currentRunId = "superseded")))
        assertTrue(AnswerDatasetProjection.visualRanges(incomplete).isEmpty())
        assertEquals("Pending", AnswerDatasetProjection.streamingPreview(incomplete, "Pending"))
        assertChart(prepareAssistantDisplay(visible(reply), combined = false).response, 42)
    }

    @Test fun multiProfileRowsRetainTheirOwnChartsWhenRepliesArriveOutOfOrder() {
        val second = reply.copy(id = 3, platformType = "b", currentRunId = "run-b", content = chart(-17))
        val next = question.copy(id = 4)
        val grouped = groupPersistedMessages(listOf(question, second, next, reply), listOf("a", "b"), question.chatId)
        val index = ConversationTurnIndex()
        val responses = index.replies(grouped, question.id)
        assertEquals(listOf("a", "b"), responses.map { it.platformType })
        assertChart(responses[0].effectiveContent(), 42)
        assertChart(responses[1].effectiveContent(), -17)
        assertTrue(index.replies(grouped, next.id).all { it.content.isBlank() })
    }

    @Test fun combinedFinalAndOriginalTabKeepSeparateChartsAndExcludeRecoveryAppendix() {
        val source = CombinedModelResponse("a", "Original", content = chart(24), attemptId = "run-a")
        val synthesis = reply.copy(
            currentRunId = "combined-synthesis:1",
            content = "${chart(42)}\n\n$COMBINED_RECOVERY_MARKER\n${chart(99)}",
            combinedSources = listOf(source)
        )
        val shown = combinedVisibleAnswer(synthesis.effectiveContent(), debugMode = false)
        assertChart(prepareAssistantDisplay(shown, combined = true).response, 42)
        val original = sourceMessage(synthesis, source)
        assertEquals(source.attemptId, original.currentRunId)
        assertChart(prepareAssistantDisplay(original.effectiveContent(), combined = false).response, 24)
    }

    @Test fun researchCitationCardsAndPassageIndicatorsKeepBlankLinesInsideAFence() {
        val body = "Earlier result [S1].\n\n${reply.content}\n\nLater result [S2]."
        for (split in listOf(false, true)) {
            val blocks = researchResponseBlocks(body, splitParagraphs = split)
            assertTrue(blocks.first().citationText.contains("[S1]"))
            assertTrue(blocks.last().citationText.contains("[S2]"))
            assertChart(blocks.single { "```json" in it.text }.text, 42)
        }
    }

    @Test fun gitHubLinksOnlyTheReferenceOutsideTheChart() {
        val context = GitHubAssistantReferenceContext("owner", "project", "https://github.com")
        val linked = linkifyGitHubAssistantReferences("Compare PR #12.\n\n${reply.content}", context)
        assertTrue("[#12](https://github.com/owner/project/pull/12)" in linked)
        assertChart(linked, 42)
    }

    @Test fun gatewayReassemblesTheFenceBeforeTheLongAnswerIsPaged() = runBlocking {
        val body = "Intro\n\n" + chart(42) + "\n\n" + "Details. ".repeat(500)
        val answer = assembleGatewayAnswer(body)
        assertEquals(body, answer)
        assertTrue(requiresPagedAssistantResponse(answer.length))
        val pages = inlineAssistantFrames(answer).map { answer.substring(it.start, it.end) }
        assertEquals(answer, pages.joinToString(""))
        assertChart(pages.single { "```json" in it }, 42)
    }

    @Test fun voiceTerminalProjectionAndTranscriptAgreeAfterSubjectRemoval() {
        val spoken = reply.copy(content = "<!-- chat_subject: Charts -->\n${reply.content}")
        val replies = groupPersistedMessages(listOf(question, spoken), listOf("a"), question.chatId).assistantMessages
        val voice = VoiceReplyProjectionCache()
        val pending = voice.update(replies, AgentRunStatus.RUNNING) { AgentRunStatus.RUNNING }.single()
        assertFalse(pending.complete)
        val terminal = voice.update(replies, AgentRunStatus.COMPLETED) { AgentRunStatus.COMPLETED }.single()
        assertTrue(terminal.complete)
        assertEquals(spoken.ownershipFence, voice.fenceFor(terminal.identity))
        val transcript = ConversationSubject.withoutMetadata(replies.single().single().effectiveContent())
        assertEquals(transcript, terminal.text)
        assertChart(prepareAssistantDisplay(transcript, combined = false).response, 42)
    }
}

internal suspend fun assembleGatewayAnswer(body: String): String {
    val chunks = body.chunked(43)
    val digest = researchHash(body)
    val parts = chunks.mapIndexed { index, text ->
        GatewayMessagePartRecord("room", "logical", 1, index, chunks.size, "part-$index", "turn", "assistant", "message", text, "completed", null, null, digest, 1.0)
    }
    val assembled = GatewayLogicalMessageAssembler.assemble(parts.first()) { offset -> parts.drop(offset).take(8) }
    return requireNotNull(assembled.content)
}
