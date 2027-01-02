package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFinishedAnswerTest {
    private val receipt = buildJsonObject {
        put("call_id", "logs")
        put("trusted", true)
        put("success", true)
    }
    private val exchange = AgentToolExchange(listOf(ProviderEvent.ToolCall("logs", "github_ci", JsonObject(emptyMap()))), emptyList())
    private val short = "I will check the logs next."
    private val answer = "The macOS runner was never assigned. ".repeat(10)

    @Test fun onlyASuccessfulReadOfThisRunMakesAReplyAnAnswer() {
        assertTrue(GitHubFinishedAnswer.readInThisRun(listOf(exchange), mapOf("r" to receipt)))
        assertFalse(GitHubFinishedAnswer.readInThisRun(emptyList(), mapOf("r" to receipt)))
        for (changed in listOf("success", "trusted", "verification_eligible")) {
            assertFalse(changed, GitHubFinishedAnswer.readInThisRun(listOf(exchange), mapOf("r" to JsonObject(receipt + (changed to JsonPrimitive(false))))))
        }
    }

    @Test fun theFullerAnswerIsKeptAndAnAnnouncementIsNot() {
        val receipts = mapOf("r" to receipt)
        assertEquals(answer, GitHubFinishedAnswer.select(listOf(answer, short), receipts))
        assertEquals(answer + "More.", GitHubFinishedAnswer.select(listOf(answer, answer + "More."), receipts))
        assertNull(GitHubFinishedAnswer.select(listOf(short, ""), receipts))
        assertNull("Text beside an untrusted receipt is never shown", GitHubFinishedAnswer.select(listOf(answer), mapOf("r" to JsonObject(receipt + ("trusted" to JsonPrimitive(false))))))
    }
}
