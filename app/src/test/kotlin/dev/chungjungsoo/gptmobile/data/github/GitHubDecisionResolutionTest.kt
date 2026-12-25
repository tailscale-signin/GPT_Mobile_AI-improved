package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDecisionResolutionTest {
    private val expected = GitHubDecisionContext("conversation", 7, 8, "profile", "connection", "owner/repo", "work", "a".repeat(40), "b".repeat(64))
    private fun selector(kind: String) = buildJsonObject { put("kind", kind) }
    private val operation = buildJsonObject {
        put("kind", "EXISTING_TOOL_AUTHORITY")
        put("tool", "github_read")
        put("arguments", buildJsonObject { put("path", "src/Parser.kt") })
    }

    @Test fun routineFactsComeFromTheExactAcceptedContextWithoutAUserAnswer() = runBlocking {
        for ((kind, value) in listOf("CURRENT_REPOSITORY" to "owner/repo", "CURRENT_BRANCH" to "work", "CURRENT_REVISION" to "a".repeat(40))) {
            val result = GitHubDecisionResolver.resolve(selector(kind), expected, { expected }) { _, _ -> error("No permission probe is needed for a retained context fact") }
            assertTrue(result.resolved)
            assertTrue(result.current())
            assertEquals(JsonPrimitive(value), result.receipt["value"])
            assertEquals(JsonPrimitive(false), result.receipt["authority_granted"])
            assertEquals(JsonPrimitive(false), result.receipt["execution_dispatched"])
            assertFalse(result.receipt.containsKey("user_answer"))
        }
    }

    @Test fun everyTaskIdentityChangePreventsAutomaticResolution() = runBlocking {
        for (current in listOf(
            null, expected.copy(conversationIdentity = "replacement"), expected.copy(chatId = 9), expected.copy(sourceMessageId = 9),
            expected.copy(profileUid = "replacement"), expected.copy(connectionUid = "replacement"), expected.copy(repository = "other/repo"),
            expected.copy(branch = "main"), expected.copy(headSha = "c".repeat(40)), expected.copy(requestSha256 = "d".repeat(64))
        )) {
            val result = GitHubDecisionResolver.resolve(operation, expected, { current }) { _, _ -> error("A stale task cannot inspect a grant") }
            assertFalse(result.resolved)
            assertEquals(JsonPrimitive("TASK_CONTEXT_CHANGED"), result.receipt["reason_code"])
        }
    }

    @Test fun aModelLabelOrReversibleClaimCannotCreateAContextSelector() = runBlocking {
        for (query in listOf(selector("PUBLISH_RELEASE"), selector("AUTO_APPROVE"), JsonObject(selector("CURRENT_BRANCH") + ("reversible" to JsonPrimitive(true))))) {
            val result = GitHubDecisionResolver.resolve(query, expected, { expected }) { _, _ -> error("No grant should be requested") }
            assertFalse(result.resolved)
            assertEquals(JsonPrimitive("UNSUPPORTED_CONTEXT_SELECTOR"), result.receipt["reason_code"])
        }
    }

    @Test fun onlyTheOwnersExactCurrentPermissionObservationCanResolveAnOperation() = runBlocking {
        val evidence = buildJsonObject {
            put("schema_sha256", "e".repeat(64))
            put("arguments_sha256", "f".repeat(64))
            put("reason", "SAVED_SCOPED_GRANT")
        }
        var observed = false
        val result = GitHubDecisionResolver.resolve(operation, expected, { expected }) { tool, arguments ->
            assertEquals("github_read", tool)
            assertEquals(operation["arguments"], arguments)
            observed = true
            GitHubRoutineAuthority(evidence) { true }
        }
        assertTrue(observed)
        assertTrue(result.resolved)
        assertEquals(evidence, result.receipt["existing_authority"])
        assertFalse(result.receipt.containsKey("user_answer"))
    }

    @Test fun missingOrExpiredAuthorityRemainsUnresolved() = runBlocking {
        val missing = GitHubDecisionResolver.resolve(operation, expected, { expected }) { _, _ -> null }
        assertFalse(missing.resolved)
        assertEquals(JsonPrimitive("EXISTING_AUTHORITY_UNAVAILABLE"), missing.receipt["reason_code"])
        val expired = GitHubDecisionResolver.resolve(operation, expected, { expected }) { _, _ -> GitHubRoutineAuthority(JsonObject(emptyMap())) { false } }
        assertFalse(expired.resolved)
        assertEquals(JsonPrimitive("CONTEXT_OR_AUTHORITY_CHANGED"), expired.receipt["reason_code"])
    }

    @Test fun contextChangesDuringGrantInspectionInvalidateTheObservation() = runBlocking {
        var current = expected
        val result = GitHubDecisionResolver.resolve(operation, expected, { current }) { _, _ ->
            current = expected.copy(headSha = "c".repeat(40))
            GitHubRoutineAuthority(JsonObject(emptyMap())) { true }
        }
        assertFalse(result.resolved)
    }

    @Test fun deliveryRechecksRevokedGrantAndChangedContext() = runBlocking {
        var current = expected
        var permitted = true
        val result = GitHubDecisionResolver.resolve(operation, expected, { current }) { _, _ -> GitHubRoutineAuthority(JsonObject(emptyMap())) { permitted } }
        assertTrue(result.current())
        permitted = false
        assertFalse(result.current())
        permitted = true
        current = expected.copy(sourceMessageId = 91)
        assertFalse(result.current())
    }

    @Test fun invalidOrOversizedOperationInputsNeverReachTheGrantOwner() = runBlocking {
        for (query in listOf(
            JsonObject(operation - "arguments"),
            JsonObject(operation + ("tool" to JsonPrimitive(false))),
            JsonObject(operation + ("arguments" to JsonPrimitive("not-an-object"))),
            JsonObject(operation + ("arguments" to buildJsonObject { put("content", "🦊".repeat(17000)) }))
        )) {
            val result = GitHubDecisionResolver.resolve(query, expected, { expected }) { _, _ -> error("Invalid arguments cannot inspect permission") }
            assertFalse(result.resolved)
        }
    }
}
