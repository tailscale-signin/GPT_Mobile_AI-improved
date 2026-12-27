package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.COMBINED_RECOVERY_MARKER
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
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
