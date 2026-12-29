package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoProjection
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDemoGenerationTest {
    private val task = "Design an interactive settings menu."
    private val example = UiDemoIntent.instruction(task, 8192)
    private val valid = example.substring(requireNotNull(UiDemoProjection.range(example)))
    private val invalid = "```nexus-ui\n{}\n```"

    @Test fun revisionRequiresTheSelectedDesignFromTheSameConversation() {
        val edit = "Make it lilac."
        val user = MessageV2(id = 1, chatId = 8, content = task, platformType = null)
        val answer = user.copy(id = 2, linkedMessageId = 1, content = valid, platformType = "writer")
        val previous = ConversationTurn(user, answer, false)
        val current = ConversationTurn(user.copy(id = 3, content = edit), null, true)
        assertTrue(UiDemoGeneration.instruction(edit, 8192, listOf(previous, current)).contains("preserve unchanged IDs"))
        assertFalse(UiDemoGeneration.requested(edit, listOf(current)))
        listOf(null, answer.copy(chatId = 9), answer.copy(content = invalid), answer.copy(platformType = null)).forEach { other ->
            assertFalse(UiDemoGeneration.requested(edit, listOf(previous.copy(assistantMessage = other), current)))
        }
    }

    @Test fun aRepairCannotRewriteNeighboringProseOrAcceptAnInvalidControl() {
        val failures = listOf(AnswerBlockRepair.INVALID_DEMO)
        val draft = "Before\n$invalid\nAfter"
        val repair = requireNotNull(AnswerBlockRepair.plan(draft, failures))
        assertEquals(invalid, repair.block)
        assertEquals("Before\n$valid\nAfter", repair.apply(valid))
        assertNull(repair.apply("Changed\n$valid"))
        assertNull(repair.apply(invalid))
        assertNull(repair.apply("$valid\n$valid"))
        assertNull(AnswerBlockRepair.plan("$draft\n$invalid", failures))
        assertNull(AnswerBlockRepair.plan(draft, failures + "UNRELATED"))
        assertNull(AnswerBlockRepair.plan(valid, failures))
    }

    @Test fun correctionReceivesOnlyOneBadFenceAndKeepsTheSummary() = runBlocking {
        fun session(text: String) = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
        }
        var attempts = 0
        val prompt = "Try this interactive settings menu."
        val validator = AnswerValidationSession(session("$prompt\n$invalid"), task) { block, failures, _ ->
            attempts++
            assertEquals(invalid, block)
            assertEquals(listOf(AnswerBlockRepair.INVALID_DEMO), failures)
            session(valid)
        }
        val events = validator.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, attempts)
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals("$prompt\n$valid", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
    }
}
