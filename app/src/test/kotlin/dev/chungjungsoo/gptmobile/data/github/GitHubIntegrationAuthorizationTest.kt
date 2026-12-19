package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationAuthorizationTest {
    private val identityField = "github_authorization_identity_sha256"
    private val authority = "a".repeat(64)
    private val policy = "b".repeat(64)
    private val changedPolicy = "c".repeat(64)
    private val changedAuthority = "d".repeat(64)
    private val binding = "account-connection-task"
    private val repository = "owner/repository"

    private fun source(id: String = "source", currentAuthority: String = authority, currentPolicy: String = policy) = buildJsonObject {
        put("receipt_id", id)
        put("binding", binding)
        put("repository", repository)
        put("branch", "main")
        put("workspace_branch", "main")
        put("tool", "github_context__selected")
        put("trusted", true)
        put("success", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", 1000)
        put("api_version", "2026-03-10")
        put("tool_schema_sha256", "e".repeat(64))
        put(GitHubPolicyReadRecovery.AUTHORITY, currentPolicy)
        put(identityField, currentAuthority)
        put("arguments", buildJsonObject { put("action", "status") })
        put(
            "result",
            buildJsonObject {
                put("branch", "main")
                put("commit_sha", "f".repeat(40))
            }
        )
    }

    private fun snapshot(first: JsonObject, next: JsonObject) =
        GitHubIntegrationRunContext.snapshot(linkedMapOf("source" to first, "next" to next))

    @Test fun providerPolicyAndDocumentConsentRevisionsDoNotBecomeGitHubIdentityChanges() {
        val first = source()
        val state = snapshot(first, source("continued", currentPolicy = changedPolicy))
        assertEquals(JsonPrimitive("LOCKED"), state["state"])
        assertEquals(JsonPrimitive(true), state["qualification_eligible"])
        assertEquals(JsonPrimitive(authority), state.getValue("context").jsonObject["authentication_identity_sha256"])
        assertEquals(JsonPrimitive("TASK_BOUND_GITHUB_ACCOUNT_CONNECTION"), state.getValue("context").jsonObject["authentication_identity_scope"])
        assertEquals(JsonPrimitive(policy), first[GitHubPolicyReadRecovery.AUTHORITY])
    }

    @Test fun undispatchedPaginationRejectionCannotInventAnAccountChangeFromProviderPolicy() {
        val failed = JsonObject(
            source("transport-wake", currentPolicy = changedPolicy) + mapOf(
                "tool" to JsonPrimitive("github_ci__selected"),
                "success" to JsonPrimitive(false),
                "dispatched" to JsonPrimitive(false),
                "evidence_origin" to JsonPrimitive("NOT_TESTED"),
                "error_code" to JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE"),
                "arguments" to buildJsonObject {
                    put("action", "runs")
                    put("page", 2)
                },
                "result" to buildJsonObject {
                    put("reason", "PAGINATION_CHECKPOINT_EXPIRED")
                    put("complete", false)
                }
            )
        )
        val state = snapshot(source(), failed)
        assertEquals(JsonPrimitive("LOCKED"), state["state"])
        assertEquals(JsonArray(emptyList()), state["conflicts"])
        assertEquals(JsonPrimitive(false), failed["success"])
        assertEquals(JsonPrimitive(false), failed["dispatched"])
    }

    @Test fun actualGitHubAccountOrConnectionChangeStillInvalidates() {
        val state = snapshot(source(), source("different-account", currentAuthority = changedAuthority))
        assertEquals(JsonPrimitive("INVALIDATED"), state["state"])
        assertEquals(JsonPrimitive(false), state["acquisition_allowed"])
        assertEquals(JsonPrimitive(true), state["restart_required"])
        assertEquals(JsonArray(listOf(JsonPrimitive("AUTHORIZATION_IDENTITY_CHANGED"))), state["conflict_reason_codes"])
    }

    @Test fun missingOrMalformedCurrentGitHubIdentityCannotBorrowTheGenericPolicyHash() {
        val next = source("continued")
        val missing = JsonObject(next - identityField)
        val invalid = listOf(JsonNull, JsonPrimitive(""), JsonPrimitive("invalid"), JsonPrimitive(123), Json.parseToJsonElement("1".repeat(64)), JsonPrimitive(true))
            .map { JsonObject(next + (identityField to it)) } + missing
        for (receipt in invalid) {
            val state = snapshot(source(), receipt)
            assertEquals(JsonPrimitive("INVALIDATED"), state["state"])
            assertEquals(JsonPrimitive(false), state["qualification_eligible"])
            assertEquals(JsonArray(listOf(JsonPrimitive("AUTHORIZATION_IDENTITY_UNAVAILABLE"))), state["conflict_reason_codes"])
        }
    }

    @Test fun explicitlyMissingSelectedIdentityDoesNotFallBackWhenCapturingANewSuite() {
        val receipt = JsonObject(source() + (identityField to JsonNull))
        val context = requireNotNull(GitHubIntegrationRunContext.capture(receipt, "2026-03-10"))
        assertEquals(JsonNull, context["authentication_identity_sha256"])
        val state = GitHubIntegrationRunContext.snapshot(mapOf("source" to receipt))
        assertEquals(JsonPrimitive("INCOMPLETE"), state["state"])
        assertEquals(JsonPrimitive(false), state["qualification_eligible"])
        assertTrue(state.getValue("missing_prerequisites").toString().contains("AUTHENTICATION_IDENTITY"))
    }

    @Test fun legacySuiteRetainsItsOriginalPolicyIdentityInsteadOfRebasing() {
        val legacy = JsonObject(source() - identityField)
        val original = requireNotNull(GitHubIntegrationRunContext.capture(legacy, "2026-03-10"))
        val state = snapshot(legacy, source("continued", currentPolicy = changedPolicy))
        assertEquals(JsonPrimitive("INVALIDATED"), state["state"])
        assertEquals(JsonPrimitive(policy), original["authentication_identity_sha256"])
        assertEquals(original, state["context"])
        assertEquals(JsonArray(listOf(JsonPrimitive("AUTHORIZATION_IDENTITY_CHANGED"))), state["conflict_reason_codes"])
    }

    @Test fun savedContextKeepsItsIdentityAcrossRestartWithoutRewritingEvidence() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        var writes = 0
        fun journal() = GitHubIntegrationContextJournal(
            binding,
            repository,
            load = { saved[it]?.let { value -> Json.parseToJsonElement(value.toString()).jsonObject } },
            save = { key, value ->
                writes++
                saved[key] = value
            },
            exists = { it in saved }
        )
        val first = journal().contextualize(source(), "2026-03-10", null)
        val original = first.getValue("execution_context")
        val continued = journal().contextualize(source("continued", currentPolicy = changedPolicy), "2026-03-10", null)
        val state = snapshot(first, continued)
        assertEquals(JsonPrimitive("LOCKED"), state["state"])
        assertEquals(original, continued["execution_context"])
        assertEquals(1, writes)
        val changed = journal().contextualize(source("changed-account", currentAuthority = changedAuthority), "2026-03-10", null)
        assertEquals(JsonPrimitive("INVALIDATED"), snapshot(first, changed)["state"])
        assertEquals(original, changed["execution_context"])
        assertEquals(1, writes)
        assertFalse(saved.isEmpty())
    }
}
