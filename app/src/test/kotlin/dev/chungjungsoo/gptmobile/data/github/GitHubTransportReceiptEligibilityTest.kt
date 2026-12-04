package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubTransportReceiptEligibilityTest {
    private val toolName = "github_ci__github_api"
    private val tools = listOf(GitHubOperationTool.definition("github_ci", toolName))
    private val arguments = buildJsonObject {
        put("action", "runs")
        put("owner", "owner")
        put("repo", "repo")
        put("ref", "main")
        put("page", 2)
        put("per_page", 10)
    }

    private fun failedReceipt() = buildJsonObject {
        put("receipt_id", "failed-read")
        put("call_id", "original-read")
        put("tool", toolName)
        put("binding", "task-authorization")
        put("repository", "owner/repo")
        put("branch", "main")
        put("arguments", arguments)
        put("trusted", true)
        put("verification_eligible", true)
        put("success", false)
        put("remote_mutation", false)
        put("error_code", "GITHUB_TRANSIENT_NETWORK")
        put(
            "execution",
            buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "READ_FAILED")
                put("requires_reconciliation", false)
                put("mutation_requests", 0)
                put("accepted_mutations", 0)
                put("rejected_mutations", 0)
                put("unknown_mutations", 0)
            }
        )
    }

    @Test fun untrustedOrIneligibleProjectionCannotRetireExactFailedRead() {
        val failed = failedReceipt()
        val base = requireNotNull(GitHubTransportRecovery.nextRead(tools, listOf(failed)))
        assertEquals(arguments, base.arguments)
        for (projection in listOf(
            JsonObject(
                failed + mapOf(
                    "trusted" to JsonPrimitive(false),
                    "success" to JsonPrimitive(true)
                )
            ),
            JsonObject(
                failed + mapOf(
                    "verification_eligible" to JsonPrimitive(false),
                    "success" to JsonPrimitive(true)
                )
            )
        )) {
            val later = JsonObject(
                projection + ("call_id" to JsonPrimitive("later-projection"))
            )
            assertEquals(base, GitHubTransportRecovery.nextRead(tools, listOf(failed, later)))
        }
    }

    @Test fun eligibleSameScopeSuccessOrPriorRecoveryStillPreventsReplay() {
        val failed = failedReceipt()
        val later = JsonObject(failed + mapOf("success" to JsonPrimitive(true), "call_id" to JsonPrimitive("later-read")))
        assertNull(GitHubTransportRecovery.nextRead(tools, listOf(failed, later)))
        val attempted = JsonObject(failed + ("call_id" to JsonPrimitive("transport-read-previous")))
        assertNull(GitHubTransportRecovery.nextRead(tools, listOf(failed, attempted)))
        assertNull(GitHubTransportRecovery.nextRead(tools, listOf(attempted, failed)))
    }

    @Test fun transientReadCodesRequireProvenNoMutationBeforeAutomaticRecovery() {
        val original = failedReceipt()
        val execution = original.getValue("execution") as JsonObject
        for (code in listOf("READ_DEADLINE", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "TRANSPORT_EOF", "PROVIDER_UNAVAILABLE")) {
            val transient = JsonObject(original + ("error_code" to JsonPrimitive(code)))
            assertNotNull(code, GitHubTransportRecovery.nextRead(tools, listOf(transient)))

            val mutation = JsonObject(transient + ("remote_mutation" to JsonPrimitive(true)))
            assertNull(code, GitHubTransportRecovery.nextRead(tools, listOf(mutation)))

            val uncertain = JsonObject(
                transient + ("execution" to JsonObject(execution + ("requires_reconciliation" to JsonPrimitive(true))))
            )
            assertNull(code, GitHubTransportRecovery.nextRead(tools, listOf(uncertain)))
        }
        val denied = JsonObject(original + ("error_code" to JsonPrimitive("AUTHORIZATION_DENIED")))
        assertNull(GitHubTransportRecovery.nextRead(tools, listOf(denied)))
    }

    @Test fun successfulReceiptFromAnotherBranchOrBindingDoesNotRetireRead() {
        val failed = failedReceipt()
        for (scope in listOf("branch", "binding")) {
            val later = JsonObject(failed + mapOf(scope to JsonPrimitive("other"), "success" to JsonPrimitive(true)))
            assertNotNull(GitHubTransportRecovery.nextRead(tools, listOf(failed, later)))
        }
    }
}
