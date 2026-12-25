package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A green run alone cannot show that a requested job was actually executed. */
internal object GitHubWorkflowExecutionEvidence {
    private val mutations = setOf("dispatch", "rerun", "rerun_all", "rerun_failed_jobs")
    private val commit = Regex("[0-9a-fA-F]{40}")
    private val testName = Regex("(?i)\\b(?:tests?|unit|instrumentation)\\b")

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
    private fun JsonObject.attempt(key: String = "run_attempt") = (get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
    private fun JsonObject.action() = (get("arguments") as? JsonObject)?.text("action")
    private fun JsonObject.payload(): JsonObject? {
        val root = get("result") as? JsonObject ?: return null
        return (root["data"] as? JsonObject) ?: root
    }

    fun from(receipts: List<JsonObject>): JsonArray {
        val live = receipts.filter {
            it.text("tool").substringBefore("__") == "github_ci" &&
                it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["success"] == JsonPrimitive(true) &&
                it["dispatched"] == JsonPrimitive(true) &&
                it["shared_result"] != JsonPrimitive(true) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                "source_observation_receipt_id" !in it &&
                !GitHubEvidenceOrigin.unsettled(it, it.payload()) &&
                GitHubEvidenceOrigin.of(it) == "LIVE"
        }.sortedBy { it.number("observed_at_ms") }
        return JsonArray(
            live.filter { it.action() in mutations && it.payload()?.text("status") != "no_failed_jobs" }
                .map { execution(it, live) }
        )
    }

    private fun execution(mutation: JsonObject, live: List<JsonObject>): JsonObject {
        val args = mutation.getValue("arguments") as JsonObject
        val result = mutation.payload() ?: JsonObject(emptyMap())
        val accepted = result["receipt"] as? JsonObject
        val dispatch = mutation.action() == "dispatch"
        val selected = "job_id" in args || "job_id" in result || result.text("rerun_scope") == "SELECTED_JOB_AND_DEPENDENTS"
        val runId = if (dispatch) accepted?.number("workflow_run_id") ?: accepted?.number("id") ?: result.number("run_id") else args.number("run_id")
        val head = args.text("expected_head_sha").ifEmpty { args.text("commit_sha") }
        val mutationTime = mutation.number("observed_at_ms")
        val previous = args.attempt()
        val expected = result.attempt("expected_run_attempt")
        val matchesRetry = previous != null &&
            previous < Int.MAX_VALUE &&
            expected == previous + 1 &&
            result.number("run_id") == runId &&
            result.attempt("previous_run_attempt") == previous &&
            result.text("status") == "accepted"
        val bound = mutation.text("binding").isNotBlank() &&
            mutation.text("repository").isNotBlank() &&
            head.matches(commit) &&
            runId != null &&
            mutationTime != null &&
            (dispatch || matchesRetry)
        val scope = if (!bound) {
            emptyList()
        } else {
            live.filter {
                it["tool"] == mutation["tool"] &&
                    it["binding"] == mutation["binding"] &&
                    it["repository"] == mutation["repository"] &&
                    it.payload()?.text("head_sha").equals(head, ignoreCase = true)
            }
        }
        val subsequent = scope.filter { (it.number("observed_at_ms") ?: 0L) > (mutationTime ?: Long.MAX_VALUE) }
        val observation = subsequent.asReversed().firstNotNullOfOrNull { read ->
            val selector = read["arguments"] as? JsonObject ?: return@firstNotNullOfOrNull null
            if (read.action() !in setOf("run", "status") ||
                "job_id" in selector ||
                (read.action() == "status" || "run_id" in selector) &&
                selector.number("run_id") != runId
            ) {
                return@firstNotNullOfOrNull null
            }
            read.payload()?.takeIf { it.number("id") == runId }
        }?.takeIf { dispatch || it.attempt() == expected }

        fun pages(rows: List<JsonObject>, attempt: Int?) = rows.filter {
            val page = it.payload()
            it.action() == "jobs" && page?.number("run_id") == runId && attempt != null && page?.attempt() == attempt
        }

        val attempt = if (dispatch) observation?.attempt() else expected
        val superseded = subsequent.any { receipt ->
            val data = receipt.payload() ?: return@any false
            val id = data.number("run_id") ?: data.number("id")
            id == runId && attempt != null && maxOf(data.attempt() ?: 0, data.attempt("expected_run_attempt") ?: 0) > attempt
        }
        val jobReceipts = pages(subsequent, attempt)
        val jobs = if (superseded) null else GitHubWorkflowJobEvidence.completeReceipts(jobReceipts)
        val replacement = if (selected && jobs != null && matchesRetry && !dispatch) {
            val prior = pages(scope.filter { (it.number("observed_at_ms") ?: Long.MAX_VALUE) < (mutationTime ?: 0L) }, previous)
            val original = GitHubWorkflowJobEvidence.completeReceipts(prior)
            original?.let { replacement(args, result, it, jobs) }
        } else {
            null
        }
        val jobsVerified = jobs != null &&
            (!selected || replacement != null) &&
            jobs.all {
                it.text("status") == "completed" && it.text("conclusion") in setOf("success", "skipped", "neutral")
            }
        val verified = jobsVerified && observation?.text("status") == "completed" && observation.text("conclusion") == "success"
        return buildJsonObject {
            val testJobs = jobs.orEmpty().filter { testName.containsMatchIn(it.text("name")) }
            if (verified && testJobs.isNotEmpty() && testJobs.all { it.text("conclusion") == "success" }) {
                put("test_job_receipts", JsonArray(jobReceipts.mapNotNull { it["receipt_id"] }))
            }
            put("attempt_jobs_verified", jobsVerified)
            put("execution_verified", verified)
            mutation["receipt_id"]?.let { put("dispatch_receipt", it) }
            runId?.let { put("run_id", it) }
            if (head.isNotBlank()) put("commit_sha", head)
            expected?.let { put("expected_run_attempt", it) }
            if (selected) {
                args.number("job_id")?.let { put("selected_job_id", it) }
                replacement?.let { put("replacement_job_id", it) }
                put("selected_job_verified", replacement != null)
                if (replacement == null) put("verification_gap", "A selected retry needs complete original and new job inventories and one successful replacement with the same unique name.")
            }
            put("status", observation?.text("status") ?: "PENDING_ASSOCIATION_OR_RESULT")
            put("conclusion", observation?.text("conclusion") ?: "NOT_MEASURED")
            put("scope", "Explicitly initiated workflow only. Identify executed test jobs before claiming application-test coverage.")
        }
    }

    private fun replacement(args: JsonObject, result: JsonObject, original: List<JsonObject>, jobs: List<JsonObject>): Long? {
        val selected = args.number("job_id") ?: return null
        if (args.text("action") !in setOf("rerun", "rerun_failed_jobs") ||
            result.text("rerun_scope") != "SELECTED_JOB_AND_DEPENDENTS" ||
            result.number("job_id") != selected ||
            !result.text("head_sha").equals(args.text("expected_head_sha"), ignoreCase = true)
        ) {
            return null
        }
        val failed = original.singleOrNull { it.number("id") == selected } ?: return null
        val name = failed.text("name")
        if (name.isBlank() ||
            original.count { it.text("name") == name } != 1 ||
            failed.text("status") != "completed" ||
            failed.text("conclusion") !in setOf("failure", "timed_out")
        ) {
            return null
        }
        val next = jobs.singleOrNull { it.text("name") == name } ?: return null
        if (next.text("status") != "completed" || next.text("conclusion") != "success") return null
        return next.number("id")?.takeUnless { id -> original.any { it.number("id") == id } }
    }
}
