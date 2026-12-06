package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewWaveTransportTest {
    @Test fun completedApplicationTransportWakeDoesNotPretendAModelInterpretedTheWave() {
        val binding = "a".repeat(64)
        val head = "b".repeat(40)
        val original = "review-source-first"
        val receiptId = "ev_" + GitHubEvidenceBook.digest(binding + "|" + original).take(24)
        val wakeId = "transport-wake-" + GitHubEvidenceBook.digest(binding + "|" + receiptId).take(24) + "-1"
        val args = buildJsonObject {
            put("commit_sha", head)
            put("ranges", JsonArray(listOf(buildJsonObject { put("path", "src/AgentRunner.kt") })))
        }
        fun receipt(id: String, succeeded: Boolean) = buildJsonObject {
            put("call_id", id)
            put("binding", binding)
            put("repository", "owner/repo")
            put("tool", "github_read")
            put("arguments", args)
            put("trusted", true)
            put("verification_eligible", true)
            put("success", succeeded)
        }
        val receipts = linkedMapOf(receiptId to receipt(original, false), "wake" to receipt(wakeId, true))
        val call = ProviderEvent.ToolCall(wakeId, "github_read", args)
        val comparison = buildJsonObject {
            put("binding", binding)
            put("repository", "owner/repo")
            put("base_sha", "c".repeat(40))
            put("head_sha", head)
        }
        assertTrue(GitHubReviewWave.needsSynthesis(listOf(AgentToolExchange(listOf(call), emptyList())), receipts, comparison))
        assertTrue(GitHubReviewWave.needsSynthesis(emptyList(), receipts, comparison))
        val source = receipts.getValue(receiptId)
        val wake = receipts.getValue("wake")
        for (changed in listOf(
            JsonObject(source + ("binding" to JsonPrimitive("d".repeat(64)))),
            JsonObject(source + ("trusted" to JsonPrimitive(false))),
            JsonObject(source + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(source + ("tool" to JsonPrimitive("github_read__another_connection"))),
            JsonObject(source + ("arguments" to JsonObject(args + ("commit_sha" to JsonPrimitive("d".repeat(40))))))
        )) {
            assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), linkedMapOf(receiptId to changed, "wake" to wake), comparison))
        }
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), linkedMapOf("unrelated-source" to source, "wake" to wake), comparison))
        assertFalse(GitHubReviewWave.needsSynthesis(emptyList(), receipts + ("wake" to JsonObject(wake + ("call_id" to JsonPrimitive(wakeId.dropLast(1) + "4")))), comparison))
        val model = call.copy(callId = "model-selected-read")
        assertFalse(GitHubReviewWave.needsSynthesis(listOf(AgentToolExchange(listOf(model), emptyList())), receipts, comparison))
    }
}
