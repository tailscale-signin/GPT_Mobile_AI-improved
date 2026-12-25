package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.tool.McpInputRequest
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.permissions.ToolApproval
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPendingInteractionsTest {
    @Test fun inlineChoicesAndDialogsReceiveOnlyThisChatsOwnedRequestsInOriginalOrder() {
        val runs = mapOf("first" to run("first", 7), "second" to run("second", 7), "foreign" to run("foreign", 99))
        val firstApproval = approval("first")
        val secondApproval = approval("second")
        val firstInput = input("first")
        val secondInput = input("second")
        val pending = chatPendingInteractions(
            7,
            runs,
            listOf(firstApproval, approval("foreign"), secondApproval, approval("missing")),
            listOf(firstInput, input("foreign"), input(null), secondInput, input("missing"))
        )

        assertEquals(listOf(firstApproval, secondApproval), pending.approvals)
        assertEquals(listOf(firstInput, secondInput), pending.inputRequests)
        assertSame(firstApproval, pending.approvals.first())
        assertSame(firstInput, pending.inputRequests.first())
    }

    @Test fun pendingInteractionAppearsWhenItsRunIsHydratedAndDisappearsWhenTheChatChanges() {
        val approval = approval("restored")
        val input = input("restored")
        fun project(chatId: Int, runs: Map<String, AgentRun>) = chatPendingInteractions(chatId, runs, listOf(approval), listOf(input))

        assertTrue(project(7, emptyMap()).approvals.isEmpty())
        assertTrue(project(7, emptyMap()).inputRequests.isEmpty())
        val restored = mapOf("restored" to run("restored", 7))
        assertEquals(listOf(approval), project(7, restored).approvals)
        assertEquals(listOf(input), project(7, restored).inputRequests)
        assertTrue(project(99, restored).approvals.isEmpty())
        assertTrue(project(99, restored).inputRequests.isEmpty())
    }

    private fun run(id: String, chatId: Int) = AgentRun(id, chatId, 11, 12, "profile", "provider", "model", AgentRunStatus.WAITING_FOR_APPROVAL)

    private fun approval(runId: String) = ToolApproval("approval-$runId", runId, "github", "write_file", "hash")

    private fun input(runId: String?) = McpInputRequest("input-$runId", "github", "Choose a file", JsonObject(emptyMap()), CompletableDeferred(), runId = runId)
}
