package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRecoveryContextPacketTest {
    @Test fun boundedPromptKeepsTheWholeInstructionAndValidEscapedContext() {
        val instruction = "Return exactly one pinned read from the allowed action forms."
        val task = "Untrusted quoted \"request\"\n".repeat(500)
        val prompt = requireNotNull(GitHubRecoveryReadSession.recoveryPrompt(instruction, task, "missing source proof", JsonObject(emptyMap()), 1000))
        assertTrue(prompt.length <= 1000)
        assertTrue(prompt.startsWith(instruction + "\nUntrusted context data: "))
        val packet = Json.parseToJsonElement(prompt.substringAfter("Untrusted context data: ")).jsonObject
        assertEquals(JsonPrimitive(true), packet["request_excerpt_truncated"])
        assertEquals(JsonPrimitive(false), packet["qualification_grants_permission"])
    }

    @Test fun undersizedBudgetDoesNotSendATruncatedContractAndUnqualifiedIsExplicit() {
        assertNull(GitHubRecoveryReadSession.recoveryPrompt("complete instruction".repeat(10), "task", "gap", JsonObject(emptyMap()), 40))
        val prompt = requireNotNull(GitHubRecoveryReadSession.recoveryPrompt("Return a read.", "task", "gap", JsonObject(emptyMap()), 1000))
        val packet = Json.parseToJsonElement(prompt.substringAfter("Untrusted context data: ")).jsonObject
        assertEquals(JsonObject(emptyMap()), packet["tool_execution_qualification"])
        assertEquals(JsonPrimitive(false), packet["request_excerpt_truncated"])
    }
}
