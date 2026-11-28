package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskContractPersistenceTest {
    private val durable = mutableMapOf<String, JsonObject>()
    private var clock = 1000L
    private var failPointer = false
    private fun book() = GitHubEvidenceBook(
        "task",
        "owner/repo",
        "main",
        emptySet(),
        now = { clock },
        load = { durable[it] },
        save = { key, value ->
            check(!failPointer || !key.startsWith("task_refinement_current_")) { "Pointer save failed" }
            check(GitHubEvidenceBook.currentSnapshot(key) || durable[key] == null || durable[key] == value) { "Immutable task or evidence was overwritten" }
            durable[key] = value
        }
    )

    @Test fun legacyCompilationAppendsDerivedStateWithoutMigratingTaskPermissionsOrLimits() = runBlocking {
        val task = "Inspect the source and implement the repair"
        book().retainTaskContract(task, 2, emptyList(), 17, 13, "a".repeat(40))
        val legacy = JsonObject(durable.getValue("task_contract") - "acceptance_contract")
        durable["task_contract"] = legacy
        val restored = book()
        restored.retainTaskContract(task, 2, emptyList(), 99, 99, "b".repeat(40))
        assertEquals(legacy, durable["task_contract"])
        val effective = requireNotNull(restored.acceptedPromptContract())
        assertNotNull(effective["acceptance_contract"])
        assertEquals(JsonPrimitive(17), effective["tool_call_limit"])
        assertEquals(JsonPrimitive(13), effective["effective_tool_call_limit"])
        assertEquals(JsonPrimitive("a".repeat(40)), effective["accepted_head_sha"])
        assertEquals(effective, book().acceptedPromptContract())
        assertFalse(GitHubEvidenceBook.currentSnapshot("task_contract"))
        assertTrue(durable.keys.filter { it.startsWith("task_refinement_") && !it.startsWith("task_refinement_current_") }.all { !GitHubEvidenceBook.currentSnapshot(it) })
    }

    @Test fun onlyCompleteLiteralSemanticClausesBecomePersistedDerivedCriteria() = runBlocking {
        val left = "The parser should log missing symbols"
        val right = "the settings should show the selected profile"
        val task = "$left and $right"
        val active = book()
        active.retainTaskContract(task, 2, emptyList(), 17)
        val original = durable.getValue("task_contract")
        fun plan(vararg clauses: String) = buildJsonObject {
            put("steps", JsonArray(clauses.map { buildJsonObject { put("criterion", it) } }))
        }
        active.retainSemanticSteps(task, plan(left, "publish the change"))
        assertEquals(setOf("task_contract"), durable.keys)
        active.retainSemanticSteps(task, plan(left, right))
        val effective = requireNotNull(active.acceptedPromptContract())
        assertEquals(JsonArray(listOf(left, right).map(::JsonPrimitive)), effective["acceptance_criteria"])
        assertNotNull(effective["semantic_criteria"])
        assertEquals(original, durable["task_contract"])
        assertEquals(effective, book().acceptedPromptContract())
        assertEquals(task, book().acceptedTaskRequest())
    }

    @Test fun aFailedWaitPointerCannotAdvanceTheInMemoryTaskBeyondDurableState() = runBlocking {
        val active = book()
        active.retainTaskContract("Implement the change. Budget: 10 minutes and 17 tool calls.", 2, emptyList(), 17)
        val original = durable.getValue("task_contract")
        val context = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
        val choice = GitHubChatDecision(
            "choice", 1, 2, "profile", GitHubChatDecisions.workspaceKey(context), "Which layout?", "",
            listOf(GitHubDecisionOption("Compact"), GitHubDecisionOption("Spacious")), persistent = true,
            offeredAtMillis = 11000L, answeredAtMillis = 86411000L
        )
        clock = 86411000L
        failPointer = true
        assertTrue(runCatching { active.retainDecisionWaits(listOf(choice), 1, context) }.isFailure)
        assertEquals("WINDOW_EXPIRED", active.executionAdmission().observation)
        assertEquals("WINDOW_EXPIRED", book().executionAdmission().observation)
        assertEquals(original, durable["task_contract"])
        failPointer = false
        active.retainDecisionWaits(listOf(choice), 1, context)
        assertEquals(590000L, active.executionAdmission().remainingMillis)
        assertEquals(590000L, book().executionAdmission().remainingMillis)
        assertEquals(original, durable["task_contract"])
    }
}
