package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDiagnosisLedgerPersistenceTest {
    @Test fun existingVerificationOwnerRetainsPublicHypothesisThroughRestartAndInterruptedExtraction() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val task = "Explain the selected repository status."
        fun current() = saved.entries.firstOrNull { it.key.startsWith("verification_current_") }?.value
        fun book() = GitHubEvidenceBook(
            "task", "owner/repo", "main", setOf("github_context"), now = { 10_000L },
            load = { saved[it] }, save = { id, value -> saved[id] = value },
            retainedIds = { saved.keys.filter { it.startsWith("ev_") } }, latestVerdict = ::current
        )
        val original = book()
        original.retainTaskContract(task, 7, emptyList(), 32)
        val call = ProviderEvent.ToolCall("status", "github_context", buildJsonObject { put("action", "status") })
        original.observe(
            call,
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", "failure")
                        put("branch", "main")
                        put("commit_sha", "a".repeat(40))
                    }
                ),
                false
            )
        )
        original.retainProgress(task, emptyList())
        val receipt = original.snapshot().first.keys.single()
        val publicInterpretation = buildJsonObject {
            put("kind", "inferred")
            put("status", "INFERRED")
            put("text", "The recorded failure may explain the interrupted repository check.")
            put(
                "sources",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("status", "VERIFIED")
                            put("receipt_id", receipt)
                            put("pointer", "/status")
                            put("observed", "failure")
                        }
                    )
                )
            )
        }
        original.retainVerdict(JsonObject(requireNotNull(current()) + ("claims" to JsonArray(listOf(publicInterpretation)))))
        val retained = requireNotNull(current()).getValue(GitHubDiagnosisLedger.KEY).jsonObject
        val entry = (retained.getValue("entries") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("INFERENCE"), entry["kind"])
        assertEquals(JsonPrimitive("UNTESTED_HYPOTHESIS"), entry["state"])
        val restarted = book()
        restarted.restore()
        restarted.retainProgress(task, emptyList(), "GITHUB_EXTRACTION_UNAVAILABLE")
        val resumed = requireNotNull(current())
        assertEquals(retained["entries"], resumed.getValue(GitHubDiagnosisLedger.KEY).jsonObject["entries"])
        assertEquals(JsonPrimitive("NOT_ESTABLISHED"), entry["causal_reproduction"])
        assertFalse(resumed["completion_verified"] == JsonPrimitive(true))
        assertTrue(saved.keys.none { it.startsWith("diagnosis_") })
    }
}
