package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One bounded projection per run. No arguments, response bodies, free-form errors or credentials. */
internal object GitHubRunIncident {
    private val code = Regex("[A-Z][A-Z0-9_]{1,95}")
    private val revision = Regex("[a-f0-9]{40}")
    private fun JsonObject?.string(key: String) = (this?.get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject?.code(key: String) = string(key)?.takeIf(code::matches)

    fun key(run: String): String = "incident_current_" + GitHubEvidenceBook.digest(run).take(24)

    fun project(run: String, observed: Long, receipts: Collection<JsonObject>, verdict: JsonObject?): JsonObject {
        val own = receipts.filter { it["source_run_id"] == JsonPrimitive(run) }
        val lastFailed = own.lastOrNull { it["success"] == JsonPrimitive(false) }
        val success = own.lastOrNull { it["success"] == JsonPrimitive(true) && it["trusted"] == JsonPrimitive(true) }
        val reason = verdict?.get("stop_reason") as? JsonObject
        // A historical failed read is not the cause of a later admission, budget,
        // prerequisite or verification stop. Only the verdict's explicit receipt
        // references can join a transport failure to that terminal observation.
        val blockingReceipts = (reason?.get("blocking_capabilities") as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>()
            .flatMap { (it["receipt_ids"] as? JsonArray).orEmpty() }
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { id -> id.isString }?.contentOrNull }
            .toSet()
        val failed = if (verdict == null) {
            lastFailed
        } else {
            own.lastOrNull {
                it["success"] == JsonPrimitive(false) && it.string("receipt_id") in blockingReceipts
            }
        }
        val transport = failed?.get("execution") as? JsonObject
        val verdictCode = reason.code("code") ?: verdict.code("verification_failure") ?: verdict.code("failure_code") ?: verdict.code("error_code")
        return buildJsonObject {
            put("schema", "github.run-incident.v1")
            put("run_id", run)
            put("observed_at_ms", observed)
            put("phase", if (verdict == null) "TOOL_FAILURE" else "VERIFICATION")
            verdict.code("task_outcome")?.let { put("task_outcome", it) }
            (reason.code("code") ?: verdict.code("verification_failure"))?.let { put("stop_reason", it) }
            ((verdict?.get("effective_recovery") as? JsonObject).code("recovery_action") ?: verdict.code("recovery_action"))?.let { put("recovery_action", it) }
            (failed.code("error_code") ?: verdictCode)?.let { put("error_code", it) }
            put(
                "error_code_scope",
                if (verdict == null) {
                    "CURRENT_TOOL_FAILURE"
                } else if (failed != null) {
                    "VERDICT_RECEIPT"
                } else {
                    "CURRENT_VERDICT"
                }
            )
            put(
                "failure_receipt_causality",
                if (verdict == null) {
                    "CURRENT_TOOL_FAILURE"
                } else if (failed != null) {
                    "BOUND_TO_VERDICT"
                } else {
                    "NOT_ESTABLISHED"
                }
            )
            lastFailed.code("error_code")?.let { put("last_failed_error_code", it) }
            lastFailed.string("receipt_id")?.let { put("last_failed_receipt_sha256", GitHubEvidenceBook.digest(it)) }
            if (lastFailed != null) put("last_failed_receipt_scope", "HISTORICAL_RUN_OBSERVATION")
            failed.string("call_id")?.let { put("call_id_sha256", GitHubEvidenceBook.digest(it)) }
            failed.string("receipt_id")?.let { put("failed_receipt_sha256", GitHubEvidenceBook.digest(it)) }
            success.string("receipt_id")?.let { put("last_successful_receipt_sha256", GitHubEvidenceBook.digest(it)) }
            failed.string("tool")?.githubOperationFamily()?.takeIf { it.matches(Regex("github_[a-z_]{1,32}")) }?.let { put("operation", it) }
            (failed?.get("arguments") as? JsonObject).string("action")?.takeIf { it.matches(Regex("[a-z_]{1,32}")) }?.let { put("action", it) }
            transport.string("pr_read_stage")?.takeIf { it in GitHubPrReadStage.stages }?.let { put("pr_read_stage", it) }
            if (transport.string("pr_failure_phase") == "DECODE") put("pr_failure_phase", "DECODE")
            (transport?.get("pr_completed_stages") as? kotlinx.serialization.json.JsonArray)?.let { steps ->
                put("pr_completed_stages", kotlinx.serialization.json.JsonArray(steps.filter { it is JsonPrimitive && it.isString && it.content in GitHubPrReadStage.stages }.distinct().take(GitHubPrReadStage.stages.size)))
            }
            for (field in listOf("observed_pr_base_sha", "observed_pr_head_sha")) transport.string(field)?.takeIf(revision::matches)?.let { put(field, it) }
            ((transport?.get("last_http_status") ?: transport?.get("http_status")) as? JsonPrimitive)?.intOrNull?.takeIf { it in 100..599 }?.let { put("http_status", it) }
        }
    }
}
