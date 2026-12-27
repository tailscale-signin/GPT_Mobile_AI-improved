package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTurnTest {
    private val saved = """
        ```gptmobile-visual
        {"version":2,"type":"bar","title":"Android phones v8","columns":["Phone","Score"],"rows":[["Device A","1234"],["Device B","1111"]],"valueUnit":"points","dataStatus":"observed"}
        ```
    """.trimIndent()
    private val user = MessageV2(id = 1, chatId = 8, content = "Android only", platformType = null)
    private val answer = user.copy(id = 2, linkedMessageId = user.id, content = saved, platformType = "writer")
    private val current = user.copy(id = 3, content = "Use charts")

    @Test fun localDisplayReadsOnlyTheSelectedSavedAnswer() {
        val users = listOf(user, current)
        val replies = listOf(listOf(answer, answer.copy(platformType = "second", content = "no data")))
        val text = requireNotNull(ChartTurn.localAnswer(users, replies, "writer"))
        assertTrue("grouped-bar" in text && "1234" in text && "1111" in text)
        assertNull(ChartTurn.localAnswer(users, replies, "second"))
        assertNull(ChartTurn.localAnswer(users, listOf(listOf(answer.copy(chatId = 9))), "writer"))
        assertNull(ChartTurn.localAnswer(users, listOf(listOf(answer.copy(linkedMessageId = 99))), "writer"))
        assertNull(ChartTurn.localAnswer(listOf(user, current.copy(content = "Show charts for new phones")), replies, "writer"))
    }

    @Test fun combinedDisplayRequiresADeliveredFinalAndItsSelectedWriter() {
        val contributor = answer.copy(platformType = "helper")
        val final = answer.copy(currentRunId = "combined-synthesis:chart")
        val replies = listOf(listOf(contributor, final))
        val users = listOf(user)
        assertEquals("writer", ChartTurn.combinedDisplayOwner(current, users, replies, setOf("writer", "helper")))
        assertNull(ChartTurn.combinedDisplayOwner(current, users, replies, setOf("helper")))
        assertNull(ChartTurn.combinedDisplayOwner(current, users, listOf(listOf(contributor)), setOf("helper")))
        assertNull(ChartTurn.combinedDisplayOwner(current.copy(content = "Use new scores"), users, replies, setOf("writer")))
    }

    @Test fun failedReadsAndUnrelatedToolsCannotBackANewRow() {
        val calls = listOf("read_url", "github_read", "read_url", "read_url").mapIndexed { i, name ->
            ProviderEvent.ToolCall(i.toString(), name, JsonObject(emptyMap()))
        }
        val results = calls.mapIndexed { i, call ->
            AgentToolResult(call.callId, ToolResultContent.Text("result $i"), isError = i == 0, dispatched = i != 2)
        }
        assertEquals(listOf("result 3"), ChartTurn.evidence(listOf(AgentToolExchange(calls, results))).toList())
    }

    @Test fun validationWithholdsUnsupportedScoresEvenWhenStreamingIsAvailable() = runBlocking {
        val task = current.copy(content = "Give me the top 10 phones")
        val turns = listOf(ConversationTurn(user, answer, false), ConversationTurn(task, null, true))
        val ranking = ChartTurn.ranking(task.content, turns)
        assertNotNull(ranking)
        assertNull(ChartTurn.ranking(task.content, turns.drop(1)))
        val draft = saved.replace("1234", "1200").replace("observed", "estimated")
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                flowOf(ProviderEvent.TextDelta(draft), ProviderEvent.Completed)
        }
        var retained = ""
        val validator = AnswerValidationSession(
            provider,
            task.content,
            chartRanking = ranking,
            replaceDraft = { _, _ -> error("An unverified chart must never be published first") },
            save = { text, completed ->
                assertFalse(completed)
                retained = text
            }
        ) { _, _, _ -> error("An outage must not request a speculative rewrite") }
        val output = validator.streamRound(emptyList(), emptyList()).toList()
        val visible = output.filterIsInstance<ProviderEvent.TextDelta>().single()
        assertEquals(retained, visible.text)
        assertEquals(OutputOrigin.APPLICATION_REPORT, visible.lineage.origin)
        assertTrue("2 of 10" in retained && "1234" in retained && "1200" !in retained)
        assertEquals("RANKING_COVERAGE_INCOMPLETE", (output.last() as ProviderEvent.Failed).errorCode)
    }
}
