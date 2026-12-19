package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

class GitHubExecutionIntelligencePolicyTest {
    private val task = "Diagnose CI failures"
    private val source = Json.parseToJsonElement("""{"receipt_id":"jobs","pointer":"/jobs/0/conclusion","value":"failure"}""").jsonObject
    private fun receipt() = Json.parseToJsonElement("""{"trusted":true,"success":true,"immutable":true,"observed_at_ms":1000,"epoch":0,"tool":"github_ci","arguments":{"action":"jobs"},"result":{"jobs":[{"id":29,"name":"Audit locked dependencies","conclusion":"failure","status":"completed"}]}}""").jsonObject
    private fun claim(kind: String, text: String) = buildJsonObject {
        put("kind", kind)
        put("text", text)
        put("sources", JsonArray(listOf(source)))
    }

    @Test fun logBasedHypothesesAndAdviceRemainQualifiedAndCannotAssertExecutedRepairs() {
        val receipts = mapOf("jobs" to receipt())
        val claims = listOf(
            claim("hypothesis", "The failed audit may reflect a dependency problem; inspect its error log to confirm."),
            claim("recommendation", "Inspect the failing audit log and update a dependency only if the evidence identifies it."),
            claim("recommendation", "The tests passed and the code was fixed."),
            claim("executed_repair", "Implemented the repair."),
            claim("source_correctness", "The source mishandles errors.")
        )
        val (text, report) = GitHubEvidencePolicy.render(buildJsonObject { put("claims", JsonArray(claims)) }, receipts, 1000, 0, task)
        val checked = (report.getValue("claims") as JsonArray).map { it.jsonObject }
        assertEquals(listOf("INFERRED", "INFERRED", "NOT_MEASURED", "NOT_MEASURED", "NOT_MEASURED").map(::JsonPrimitive), checked.map { it["status"] })
        assertEquals(JsonPrimitive("DIAGNOSIS_HYPOTHESIS"), checked.first()["evidence_type"])
        assertTrue(text.contains("not a confirmed cause"))
        assertFalse(text.contains("The tests passed"))
    }

    @Test fun localRefusalRetainsCompletedAdviceAndDeterministicFailedStepWithoutCompletion() {
        val criterion = GitHubRequestCompletion.id(task)
        val batch = buildJsonObject {
            put("claims", JsonArray(listOf(claim("recommendation", "Inspect the audit error before choosing a dependency repair."))))
            put("requirement_claims", buildJsonObject { put(criterion, JsonArray(listOf(JsonPrimitive(0)))) })
            put("acceptance", JsonObject(emptyMap()))
            put("questions", JsonArray(emptyList()))
        }
        val (text, report) = GitHubEvidencePolicy.partial(mapOf("jobs" to receipt()), 1000, 0, task, "GITHUB_OPERATION_BLOCKED", completedBatches = listOf(batch))
        assertTrue(text.contains("Inspect the audit error"))
        assertTrue(text.contains("Audit locked dependencies"))
        assertTrue(text.contains("same run attempt and commit"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
    }

    @Test fun restoredVerifiedSessionPublishesDurableSupportedClaimsWithoutOpeningAnotherModel() = runBlocking {
        val stored = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("partial-test", "o/r", "main", setOf("github_ci"), now = { 1000L }, load = { stored[it] }, save = { key, value -> stored[key] = value }, retainedIds = { stored.filterValues { it["receipt_id"] != null }.keys.toList() })
        val first = book()
        first.retainTaskContract(task, 0, emptyList(), 48)
        val call = ProviderEvent.ToolCall("jobs-read", "github_ci", buildJsonObject { put("action", "jobs") })
        first.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(receipt().getValue("result")), false))
        val receipts = first.snapshot().first
        val id = receipts.keys.single()
        val actualSource = JsonObject(source + ("receipt_id" to JsonPrimitive(id)))
        val criterion = GitHubRequestCompletion.id(task)
        val batch = buildJsonObject {
            put(
                "claims",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("kind", "recommendation")
                            put("text", "Inspect the audit log before selecting the repair.")
                            put("sources", JsonArray(listOf(actualSource)))
                        }
                    )
                )
            )
            put("requirement_claims", buildJsonObject { put(criterion, JsonArray(listOf(JsonPrimitive(0)))) })
            put("acceptance", JsonObject(emptyMap()))
            put("questions", JsonArray(emptyList()))
        }
        first.retainClaimBatches("prior-context", "prior-plan", "Unverified draft", listOf(batch), listOf(setOf(criterion)), pending = false)
        assertTrue(first.retainedClaimExtraction(requireCurrentTask = true) != null)
        val key = stored.keys.single { it.startsWith("claim_extraction_current_") }
        val original = stored.getValue(key)
        for ((field, changed) in listOf("accepted_request_digest" to JsonPrimitive("another-task"), "semantic_criteria_digest" to JsonPrimitive("another-plan"), "evidence_epoch" to JsonPrimitive(999))) {
            stored[key] = JsonObject(original + (field to changed))
            assertEquals(field, null, first.retainedClaimExtraction(requireCurrentTask = true))
        }
        stored[key] = original
        val restored = book()
        restored.restore()
        val forbidden = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("A local refusal publishes retained evidence without model inference")
        }
        val session = GitHubVerifiedSession(forbidden, restored, task, { 8192 }, { error("No new verifier") }, {}, {}, now = { 1000L }, remainingToolCalls = { 31 })
        val events = session.retainedFailureResponse(GitHubProposalRefusal.failure(GitHubProposalRefusal.Reason.NON_READ_OPERATION)).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(text, text.contains("Inspect the audit log before selecting the repair"))
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().isNotEmpty())
    }

    @Test fun rejectedProposalCarriesSafeIdentityAndKeepsProviderSuccessSeparate() {
        val call = ProviderEvent.ToolCall("call-private", "github_ci__selected", Json.parseToJsonElement("""{"action":"rerun","token":"secret-not-for-diagnostics","run_id":17}""").jsonObject)
        val refusal = GitHubProposalRefusal.failure(GitHubProposalRefusal.Reason.NON_READ_OPERATION, call, "invocation-known")
        val details = requireNotNull(refusal.failureDetails)
        assertEquals(JsonPrimitive(false), details["dispatched"])
        assertEquals(JsonPrimitive(false), details["provider_failure"])
        assertEquals(JsonPrimitive("rerun"), details["proposed_action"])
        assertEquals(JsonPrimitive("invocation-known"), details["originating_invocation_id"])
        assertFalse(details.toString().contains("secret-not-for-diagnostics"))
        assertFalse(details.toString().contains("call-private"))
        assertTrue(details.containsKey("normalized_arguments_reference"))
    }
}
