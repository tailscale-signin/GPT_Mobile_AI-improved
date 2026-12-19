package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRemainingWorkPersistenceTest {
    private val durable = mutableMapOf<String, JsonObject>()
    private var authorized = true
    private var unreadable = false
    private var failAfterSave = false
    private val key = GitHubRemainingWork.key("accepted")
    private val request = "Implement parser repair. Do not publish or delete files."
    private fun book() = GitHubEvidenceBook(
        "accepted", "owner/repo", "work", setOf("github"),
        now = { 200_000L },
        load = { if (unreadable && it == key) null else durable[it] },
        retainedRecordExists = { it in durable },
        retainedIds = { durable.keys.filter { it.startsWith("ev_") } },
        authorizeTaskContinuation = { authorized },
        save = { id, value ->
            check(GitHubEvidenceBook.currentSnapshot(id) || durable[id] == null || durable[id] == value)
            durable[id] = value
            if (id == key && failAfterSave) {
                failAfterSave = false
                error("Lost inventory save response")
            }
        }
    )
    private suspend fun accepted(): GitHubEvidenceBook = book().also {
        it.restore()
        it.retainTaskContract(request, 2, emptyList(), 12, 10, "a".repeat(40))
    }

    @Test fun repeatedContinuationAndRestartRetainOneInventoryAndTheOriginalLimits() = runBlocking {
        val active = accepted()
        val original = durable.getValue("task_contract")
        active.retainRemainingWork("Fix everything", 3, emptyList())
        val inventory = durable.getValue(key)
        val restored = accepted()
        restored.retainRemainingWork("Fix all remaining", 4, emptyList())
        assertEquals(inventory, durable[key])
        assertEquals(original, durable["task_contract"])
        assertEquals(JsonPrimitive(12), restored.acceptedPromptContract()?.get("tool_call_limit"))
        assertEquals(JsonPrimitive(10), restored.acceptedPromptContract()?.get("effective_tool_call_limit"))
        assertEquals(JsonPrimitive(false), restored.remainingWorkProgress()?.get("task_completion_verified"))
        assertTrue(restored.acceptedPromptContract()?.containsKey(GitHubRemainingWork.KEY) == true)
        assertFalse(GitHubEvidenceBook.currentSnapshot(key))
    }

    @Test fun lostSaveResponseRestoresItsCommittedInventoryWithoutReplacingMembership() = runBlocking {
        val active = accepted()
        failAfterSave = true
        assertTrue(runCatching { active.retainRemainingWork("Fix everything", 3, emptyList()) }.isFailure)
        val original = durable.getValue(key)
        val restored = accepted()
        restored.retainRemainingWork("Fix all remaining", 4, emptyList())
        assertEquals(original, durable[key])
        assertEquals(original["inventory_id"], restored.remainingWorkProgress()?.get("inventory_id"))
        unreadable = true
        assertTrue(runCatching { accepted().retainRemainingWork("Fix everything", 5, emptyList()) }.isFailure)
        assertEquals(original, durable[key])
    }

    @Test fun revokedOrVerificationOnlyContinuationCannotCreateAnInventory() = runBlocking {
        val active = accepted()
        authorized = false
        assertTrue(runCatching { active.retainRemainingWork("Fix everything", 3, emptyList()) }.isFailure)
        assertFalse(key in durable)
        active.retainRemainingWork("Fix everything", 3, emptyList(), executionAllowed = false)
        assertFalse(key in durable)
        authorized = true
        active.retainRemainingWork("> Fix everything", 3, emptyList())
        assertFalse(key in durable)
    }

    @Test fun uncertainWriteRemainsReconciliationFirstAfterFixEverythingAndRestart() = runBlocking {
        val active = accepted()
        val call = ProviderEvent.ToolCall(
            "lost-write",
            "github",
            buildJsonObject {
                put("action", "commit_files")
                put("expected_head_sha", "a".repeat(40))
            }
        )
        active.observe(call, AgentToolResult(call.callId, ToolResultContent.Text("Response lost"), true, errorCode = "TIMEOUT_OUTCOME_UNKNOWN", dispatched = true))
        val receiptIds = active.snapshot().first.keys
        active.retainRemainingWork("Fix everything", 3, emptyList())
        assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), active.remainingWorkProgress()?.get("status"))
        val restored = accepted()
        restored.retainRemainingWork("Fix all remaining", 4, emptyList())
        assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), restored.remainingWorkProgress()?.get("status"))
        assertEquals(receiptIds, restored.snapshot().first.keys)
        assertEquals(JsonPrimitive(false), restored.remainingWorkProgress()?.get("execution_authority"))
    }

    @Test fun semanticReinterpretationCannotReplaceFrozenAcceptedCriteria() = runBlocking {
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val originalRequest = "$left and $right"
        val active = book()
        active.retainTaskContract(originalRequest, 2, emptyList(), 12, 10, "a".repeat(40))
        active.retainRemainingWork("Fix everything", 3, emptyList())
        val original = active.acceptedPromptContract()?.get("acceptance_criteria")
        active.retainSemanticSteps(originalRequest, buildJsonObject { put("steps", kotlinx.serialization.json.JsonArray(listOf(left, right).map { buildJsonObject { put("criterion", it) } })) })
        assertEquals(original, active.acceptedPromptContract()?.get("acceptance_criteria"))
        assertEquals(durable.getValue(key)["inventory_id"], active.remainingWorkProgress()?.get("inventory_id"))
    }
}
