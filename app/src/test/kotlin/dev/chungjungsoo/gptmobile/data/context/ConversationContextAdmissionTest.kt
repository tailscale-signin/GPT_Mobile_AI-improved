package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationContextAdmissionTest {
    private fun turn(id: Int, text: String, current: Boolean = false) = ConversationTurn(MessageV2(id = id, content = text, platformType = null), null, current)

    @Test fun conversationSubjectTakesCapacityBeforeOptionalToolDescriptions() {
        val turns = listOf(turn(1, "source evidence ".repeat(70)), turn(2, "Analyze this conversation.", true))
        val tools = listOf(AgentToolDefinition("optional_tool", "description ".repeat(200), buildJsonObject {}))
        val plan = ContextBudgetService.plan(turns, "", tools, TokenBudgetSettings(contextTokens = 1024, outputTokens = 128))
        assertEquals(turns, plan.turns)
        assertTrue(plan.tools.isEmpty())
        assertEquals(ToolOmissionReason.CONTEXT_BUDGET, plan.toolOmissions["optional_tool"])
        assertTrue(plan.conversationCoverage!!.complete)
        assertEquals(2, plan.conversationCoverage!!.rows.count { it.state == "PRESENT" })
    }

    @Test fun oversizedReferencedConversationFailsBeforeDispatchWithItsMissingSources() {
        val turns = listOf(turn(1, "critical original evidence ".repeat(200)), turn(2, "Examine our interaction.", true))
        val failure = assertThrows(ConversationContextIncompleteException::class.java) {
            ContextBudgetService.plan(turns, "", emptyList(), TokenBudgetSettings(contextTokens = 1024, outputTokens = 128))
        }
        assertEquals("CONTEXT_SUBJECT_INCOMPLETE", failure.code)
        assertEquals(1, failure.manifest.missingRequiredTurnDigests.size)
        assertEquals("CONVERSATION_ANALYSIS", failure.manifest.subject)
    }

    @Test fun ordinaryContinuationCanOmitUnrelatedOldHistoryWithoutInventingFullCoverage() {
        val turns = listOf(turn(1, "older evidence ".repeat(200)), turn(2, "Continue with all features.", true))
        val plan = ContextBudgetService.plan(turns, "", emptyList(), TokenBudgetSettings(contextTokens = 512, outputTokens = 128))
        assertEquals(listOf(turns.last()), plan.turns)
        assertEquals("OMITTED", plan.conversationCoverage!!.rows.first().state)
        assertTrue(plan.conversationCoverage!!.complete)
        assertFalse(plan.conversationCoverage!!.rows.first().required)
    }

    @Test fun previousResponseAnalysisProtectsOnlyTheLastExchange() {
        val turns = listOf(turn(1, "unrelated long history ".repeat(200)), turn(2, "bounded previous response"), turn(3, "Analyze the previous response.", true))
        val plan = ContextBudgetService.plan(turns, "", emptyList(), TokenBudgetSettings(contextTokens = 512, outputTokens = 128))
        assertEquals(turns.takeLast(2), plan.turns)
        assertEquals(listOf(false, true, false), plan.conversationCoverage!!.rows.map { it.required })
        assertTrue(plan.conversationCoverage!!.complete)
    }

    @Test fun acceptedOriginalTaskProtectsHistoryWhenCurrentPromptWasRewritten() {
        val turns = listOf(turn(1, "needed interaction evidence ".repeat(100)), turn(2, "Continue from recovery checkpoint", true))
        assertThrows(ConversationContextIncompleteException::class.java) {
            ContextBudgetService.plan(turns, "", emptyList(), TokenBudgetSettings(contextTokens = 512, outputTokens = 128), requestedTask = "Analyze this conversation.")
        }
    }

    @Test fun unboundedPlanningStillDetectsMissingReferencedConversation() {
        val turns = listOf(turn(1, "Analyze this conversation.", true))
        assertThrows(ConversationContextIncompleteException::class.java) {
            ContextBudgetService.plan(turns, "", emptyList(), TokenBudgetSettings())
        }
    }
}
