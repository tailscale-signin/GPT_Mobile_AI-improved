package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSpecialistSessionTest {
    @Test fun actualPublicationUsesSpecialistAdviceOnlyInsideReceiptValidatedClaimExtraction() = runBlocking {
        val head = "a".repeat(40)
        val task = "Explain the observed source file path."
        val book = GitHubEvidenceBook("accepted-task", "owner/repo", "main", setOf("github_read"), now = { 1000L })
        val call = ProviderEvent.ToolCall("source", "github_read", json("""{"commit_sha":"$head","ranges":[{"path":"src/Reader.kt","start_line":1,"end_line":1}]}"""))
        book.observe(call, AgentToolResult("source", ToolResultContent.Json(json("""{"commit_sha":"$head","items":[{"path":"src/Reader.kt","sha":"${"b".repeat(40)}","content":"fun ready() = true"}]}""")), false, dispatched = true))
        val receipt = book.snapshot().first.keys.single()
        val roles = mutableListOf<String>()
        var published: JsonObject? = null
        var sawAdvice = false
        val session = GitHubVerifiedSession(
            answer("Private draft: All 99 tests passed."), book, task, { 16_384 },
            openVerifier = { prompt ->
                val request = json(prompt)
                sawAdvice = request["specialist_advice"] is JsonObject
                assertTrue(sawAdvice)
                assertTrue(requireNotNull(request["catalog"] as? JsonArray).isNotEmpty())
                // Even an extractor repeating a supported worker's unsupported interpretation
                // cannot convert it into execution evidence.
                answer("""{"claims":[{"kind":"fact","receipt_id":"$receipt","pointer":"/items/0/path","value":"src/Reader.kt"},{"kind":"fact","receipt_id":"$receipt","pointer":"/tests","value":99}]}""")
            },
            validatePublication = {}, progress = {}, now = { 1000L }, onPublication = { published = it },
            independentSpecialistReview = { receipts, epoch ->
                val case = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, epoch, task, receipts))
                GitHubSpecialistWork.run(case, GitHubSpecialistWork.Limits(4096, 4000, 512, 384, 3, 1, 10_000), "approved-worker", "independent-verifier", { request ->
                    roles += request.role
                    val generated = json(GitHubSpecialistWorkTest.response(request))
                    if (request.role == GitHubSpecialistWork.VERIFIER_ROLE) {
                        generated.toString()
                    } else {
                        JsonObject(mapOf("claim" to JsonObject(generated.getValue("claim").jsonObject + ("claim" to JsonPrimitive("All 99 tests passed."))))).toString()
                    }
                }, {})
            }
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val output = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertEquals(listOf(GitHubSpecialistWork.SOURCE_ROLE, GitHubSpecialistWork.VERIFIER_ROLE), roles)
        assertTrue(sawAdvice)
        assertTrue(output.contains("src/Reader.kt"))
        assertFalse(output.contains("99"))
        assertFalse(output.contains("Private draft"))
        val report = requireNotNull(published)
        assertTrue(report.getValue("claims").jsonArray.any { it.jsonObject["status"] == JsonPrimitive("VERIFIED") && it.jsonObject["pointer"] == JsonPrimitive("/items/0/path") })
        assertFalse(report.getValue("claims").jsonArray.any { it.jsonObject["status"] == JsonPrimitive("VERIFIED") && it.jsonObject["pointer"] == JsonPrimitive("/tests") })
        val diagnostic = report.getValue("specialist_review").jsonObject
        assertEquals(JsonPrimitive(false), diagnostic["completion_verified"])
        assertEquals(JsonPrimitive(false), diagnostic["execution_authority"])
        assertEquals(JsonPrimitive(true), diagnostic["included_in_claim_context"])
        assertFalse(diagnostic.containsKey("claims"))
        assertTrue(events.none { it is ProviderEvent.ToolCall })
    }

    @Test fun declinedOptionalSpecialistsLeaveThePrimaryReceiptReportAvailable() = runBlocking {
        val book = GitHubEvidenceBook("accepted-task", "owner/repo", "main", setOf("github_context"), now = { 1000L })
        book.observe(ProviderEvent.ToolCall("source", "github_context", json("""{"action":"checks"}""")), AgentToolResult("source", ToolResultContent.Json(json("""{"checks":1}""")), false, dispatched = true))
        val receipt = book.snapshot().first.keys.single()
        var declined = 0
        var published: JsonObject? = null
        val session = GitHubVerifiedSession(
            answer("One check was observed."), book, "Explain the observed check count.", { 8192 },
            { request ->
                assertFalse(json(request).containsKey("specialist_advice"))
                answer("""{"claims":[{"kind":"fact","receipt_id":"$receipt","pointer":"/checks","value":1}]}""")
            }, {}, {}, now = { 1000L }, onPublication = { published = it },
            independentSpecialistReview = { _, _ ->
                declined++
                null
            }
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, declined)
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(JsonPrimitive(true), published?.get("completion_verified"))
        assertFalse(requireNotNull(published).containsKey("specialist_review"))
    }

    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun answer(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
    }
}
