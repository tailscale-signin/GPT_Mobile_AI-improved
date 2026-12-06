package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Issue state, source proof, CI, publication and the installed runtime are independent observations. */
internal object GitHubRepairVerificationLedger {
    fun snapshot(
        issue: Int,
        repository: String,
        revisions: List<String>,
        source: GitHubAcceptanceLedger.State,
        tests: GitHubAcceptanceLedger.State,
        closure: GitHubAcceptanceLedger.State,
        receipts: Collection<JsonObject>,
        runtime: JsonObject,
        now: Long = System.currentTimeMillis()
    ): JsonObject {
        val targets = revisions.filter { it.matches(Regex("[a-fA-F0-9]{40}")) }.map(String::lowercase).distinct()
        val target = targets.singleOrNull()
        val installed = runtime.text("app_source_sha").lowercase().takeIf {
            runtime.text("identity_source") == "RUNNING_PROCESS_BUILD_CONFIG" &&
                runtime.text("app_source_repository").equals(repository, true) &&
                it.matches(Regex("[a-f0-9]{40}"))
        }
        val publication = receipts.filter { row ->
            val result = row["result"] as? JsonObject
            val data = (result?.get("data") as? JsonObject) ?: result
            val proof = data?.get("release_asset_evidence") as? JsonObject
            val arguments = row["arguments"] as? JsonObject
            val family = row.text("tool").substringBefore("__")
            val statusOperation = family == "github_release" && arguments.text("action") in setOf("", "status") || family == "github" && arguments.text("action") == "release_status"
            val observed = (row["observed_at_ms"] as? JsonPrimitive)?.longOrNull
            val run = (arguments?.get("workflow_run_id") as? JsonPrimitive)?.longOrNull
            target != null &&
                statusOperation &&
                row.text("receipt_id").isNotBlank() &&
                row.text("evidence_origin") == "LIVE" &&
                observed != null &&
                observed > 0 &&
                now - observed in 0..120_000L &&
                arguments.text("expected_head_sha").equals(target, true) &&
                run != null &&
                run > 0 &&
                row["trusted"] == JsonPrimitive(true) &&
                row["success"] == JsonPrimitive(true) &&
                row["verification_eligible"] != JsonPrimitive(false) &&
                row.text("repository").equals(repository, true) &&
                data?.get("published") == JsonPrimitive(true) &&
                data["release_asset_source_verified"] == JsonPrimitive(true) &&
                proof?.get("verified") == JsonPrimitive(true) &&
                (proof["run_id"] as? JsonPrimitive)?.longOrNull == run &&
                (proof["artifact_id"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true &&
                proof.text("source_sha").equals(target, true) &&
                proof.text("artifact_digest").matches(Regex("[a-f0-9]{64}"))
        }
        val installedState = when {
            installed == null -> "UNOBSERVED"
            targets.isEmpty() -> "FIX_REVISION_UNOBSERVED"
            target == null -> "EXACT_FIX_REVISION_REQUIRED"
            installed != target -> "DIFFERENT_SOURCE_REVISION"
            else -> "SOURCE_MATCHED_TEST_PENDING"
        }
        return buildJsonObject {
            put("schema", "github.repair-verification-ledger.v1")
            put("issue_number", issue)
            put("repository", repository)
            put("fix_revisions", JsonArray(targets.map(::JsonPrimitive)))
            put("source_change", source.name)
            put("exact_revision_tests", tests.name)
            put("issue_closure", closure.name)
            put("release_publication", if (publication.isNotEmpty()) "VERIFIED" else "NOT_VERIFIED")
            put("publication_receipt_ids", JsonArray(publication.mapNotNull { it["receipt_id"] }.distinct()))
            put("publication_observation_scope", "LIVE_SOURCE_AND_ASSET_ATTESTATION_AT_RECORDED_RECEIPT_TIME")
            put("installed_runtime", installedState)
            installed?.let { put("installed_app_source_sha", it) }
            runtime["version_name"]?.let { put("installed_app_version", it) }
            runtime["version_code"]?.let { put("installed_app_version_code", it) }
            put("device_execution", "NOT_TESTED")
            put("gateway_runtime_execution", "NOT_TESTED")
            put("runtime_resolution_verified", false)
            put("closure_proves_runtime_resolution", false)
            put("next_action", if (installedState == "SOURCE_MATCHED_TEST_PENDING") "Run the affected scenario on this installed source and retain its device or gateway execution evidence." else "Install the exact verified fix revision, capture its running source identity, and rerun the affected scenario.")
        }
    }

    fun summary(ledger: JsonObject): String =
        "Source ${ledger.text("source_change")}; exact-revision tests ${ledger.text("exact_revision_tests")}; publication ${ledger.text("release_publication")}; installed runtime ${ledger.text("installed_runtime")}; runtime scenario NOT_TESTED. Issue closure ${ledger.text("issue_closure")} does not verify runtime resolution."

    private fun JsonObject?.text(key: String) = (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
