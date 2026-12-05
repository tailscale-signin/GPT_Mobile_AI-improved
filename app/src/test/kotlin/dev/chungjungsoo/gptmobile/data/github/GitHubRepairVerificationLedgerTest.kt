package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GitHubRepairVerificationLedgerTest {
    private val source = "a".repeat(40)
    private val other = "b".repeat(40)
    private fun runtime(sha: String = source) = buildJsonObject {
        put("identity_source", "RUNNING_PROCESS_BUILD_CONFIG")
        put("app_source_repository", "owner/repo")
        put("app_source_sha", sha)
        put("version_name", "1.2.3")
        put("version_code", 123)
    }
    private fun ledger(
        revisions: List<String> = listOf(source),
        runtime: JsonObject = runtime(),
        receipts: List<JsonObject> = emptyList(),
        changed: GitHubAcceptanceLedger.State = GitHubAcceptanceLedger.State.PASS
    ) = GitHubRepairVerificationLedger.snapshot(7, "owner/repo", revisions, changed, changed, GitHubAcceptanceLedger.State.PASS, receipts, runtime, 10_000L)

    @Test fun issueClosureAndCiCannotEstablishInstalledRuntimeResolution() {
        val row = ledger()
        assertEquals(JsonPrimitive("PASS"), row["issue_closure"])
        assertEquals(JsonPrimitive("SOURCE_MATCHED_TEST_PENDING"), row["installed_runtime"])
        assertEquals(JsonPrimitive("NOT_TESTED"), row["device_execution"])
        assertEquals(JsonPrimitive(false), row["runtime_resolution_verified"])
        assertEquals(JsonPrimitive(false), row["closure_proves_runtime_resolution"])
    }

    @Test fun differentInstalledSourceAndAmbiguousFixRevisionsRemainVisible() {
        assertEquals(JsonPrimitive("DIFFERENT_SOURCE_REVISION"), ledger(runtime = runtime(other))["installed_runtime"])
        assertEquals(JsonPrimitive("EXACT_FIX_REVISION_REQUIRED"), ledger(revisions = listOf(source, other))["installed_runtime"])
        assertEquals(JsonPrimitive("UNOBSERVED"), ledger(runtime = JsonObject(runtime() + ("app_source_repository" to JsonPrimitive("other/repo"))))["installed_runtime"])
    }

    @Test fun closedWithoutPublishedFixRetainsMissingProof() {
        val row = ledger(emptyList(), changed = GitHubAcceptanceLedger.State.NOT_TESTED)
        assertEquals(JsonPrimitive("NOT_TESTED"), row["source_change"])
        assertEquals(JsonPrimitive("FIX_REVISION_UNOBSERVED"), row["installed_runtime"])
        assertEquals(JsonPrimitive("NOT_VERIFIED"), row["release_publication"])
        assertFalse(GitHubRepairVerificationLedger.summary(row).isBlank())
    }

    @Test fun publicationMustMatchTrustedExactSourceAssetEvidence() {
        fun receipt(sha: String, trusted: Boolean = true) = buildJsonObject {
            put("receipt_id", "release-proof")
            put("tool", "github_release__selected")
            put("evidence_origin", "LIVE")
            put("observed_at_ms", 10_000L)
            put("repository", "owner/repo")
            put("trusted", trusted)
            put("success", true)
            put(
                "arguments",
                buildJsonObject {
                    put("action", "status")
                    put("expected_head_sha", source)
                    put("workflow_run_id", 123L)
                }
            )
            put(
                "result",
                buildJsonObject {
                    put("published", true)
                    put("release_asset_source_verified", true)
                    put(
                        "release_asset_evidence",
                        buildJsonObject {
                            put("verified", true)
                            put("source_sha", sha)
                            put("run_id", 123L)
                            put("artifact_id", 456L)
                            put("artifact_digest", "f".repeat(64))
                        }
                    )
                }
            )
        }
        assertEquals(JsonPrimitive("VERIFIED"), ledger(receipts = listOf(receipt(source)))["release_publication"])
        assertEquals(JsonPrimitive("NOT_VERIFIED"), ledger(receipts = listOf(receipt(other)))["release_publication"])
        assertEquals(JsonPrimitive("NOT_VERIFIED"), ledger(receipts = listOf(receipt(source, false)))["release_publication"])
        assertEquals(JsonPrimitive("NOT_VERIFIED"), ledger(receipts = listOf(JsonObject(receipt(source) + ("tool" to JsonPrimitive("github_read__selected")))))["release_publication"])
        assertEquals(JsonPrimitive("NOT_VERIFIED"), ledger(receipts = listOf(JsonObject(receipt(source) + ("observed_at_ms" to JsonPrimitive(99_000L)))))["release_publication"])
    }
}
