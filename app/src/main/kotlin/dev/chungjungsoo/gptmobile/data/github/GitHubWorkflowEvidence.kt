package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Bind CI evidence to the requested resource, accepting either supported ID encoding. */
internal object GitHubWorkflowEvidence {
    fun objectPayload(text: String): JsonObject = Json.parseToJsonElement(text) as? JsonObject
        ?: throw GitHubReadValidation(
            "GITHUB_UNEXPECTED_RESPONSE",
            buildJsonObject {
                put("code", "GITHUB_UNEXPECTED_RESPONSE")
                put("message", "GitHub returned a non-object response for a workflow resource.")
            }
        )

    /** Definition timestamps describe only the captured page, never a run or build. */
    fun definitionPageEvidence(values: JsonArray, totalCount: Int?, page: Int, perPage: Int): JsonObject {
        val dated = values.mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val timestamp = (row["updated_at"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            runCatching { java.time.Instant.parse(timestamp) }.getOrNull()?.let { it to row }
        }
        val latest = dated.maxOfOrNull { it.first }
        val complete = page == 1 && totalCount != null && totalCount >= 0 && totalCount <= perPage && values.size == totalCount
        return buildJsonObject {
            put("resource_type", "workflow_definitions")
            put("sort_field_for_latest", "updated_at")
            put("latest_scope", "PARSED_TIMESTAMPS_IN_CAPTURED_PAGE")
            put("timestamp_count", dated.size)
            put("unusable_timestamp_count", values.size - dated.size)
            put("collection_coverage_complete", complete)
            put("latest_global_established", complete && dated.size == values.size && latest != null)
            if (latest != null) {
                put("latest_observed_updated_at", latest.toString())
                put(
                    "latest_observed_workflows",
                    JsonArray(
                        dated.filter { it.first == latest }.map { (_, row) ->
                            JsonObject(row.filterKeys { it in setOf("id", "name", "path", "updated_at") })
                        }
                    )
                )
            }
            put("branch_head_verified", false)
            put("workflow_run_verified", false)
            put("build_status_verified", false)
        }
    }

    fun validateRun(run: JsonObject, arguments: JsonObject) {
        validate(run, arguments, "run_id", "workflow run")
        arguments["run_attempt"]?.let { requested ->
            if (id(run["run_attempt"]) != id(requested)) mismatch("The workflow run attempt changed.", run, arguments)
        }
        val workflow = (arguments["workflow_id"] as? JsonPrimitive)?.content
        if (!workflow.isNullOrBlank()) {
            val matches = if (workflow.toLongOrNull() != null) id(run["workflow_id"]) == workflow.toLongOrNull() else run["path"]?.let { (it as? JsonPrimitive)?.content?.substringBefore('@')?.substringAfterLast('/') } == normalizeGitHubWorkflowSelector(workflow)
            if (!matches) mismatch("The workflow run belongs to another workflow.", run, arguments)
        }
        val ref = (arguments["ref"] as? JsonPrimitive)?.content.orEmpty()
        if (GitHubCiFixture.isOwnedRef(ref) && (run["head_branch"] as? JsonPrimitive)?.content != ref) mismatch("The workflow run belongs to another owned fixture ref.", run, arguments)
    }

    fun validateJob(job: JsonObject, arguments: JsonObject) {
        validate(job, arguments, "job_id", "workflow job")
        arguments["run_id"]?.let { requested ->
            if (id(job["run_id"]) != id(requested)) mismatch("The job belongs to another workflow run.", job, arguments)
        }
        arguments["run_attempt"]?.let { requested ->
            // The attempt-specific jobs endpoint can bind older payloads that omit
            // this field. A conflicting or malformed reported attempt is never valid.
            if (id(requested) == null || job["run_attempt"] != null && id(job["run_attempt"]) != id(requested)) {
                mismatch("The job belongs to another workflow run attempt.", job, arguments)
            }
        }
    }

    /** A jobs page retains the independently fetched run identity, not inferred request metadata. */
    fun scopedJobs(page: JsonObject, run: JsonObject, arguments: JsonObject): JsonObject {
        validateRun(run, arguments)
        val attempt = arguments["run_attempt"] ?: run["run_attempt"]
        // A valid run envelope cannot authorize a job from a different run,
        // commit or rerun attempt. Validate reported child identities before
        // projecting the envelope; never overwrite conflicting child evidence.
        val jobs = page["jobs"] as? JsonArray ?: mismatch("The jobs page has no job collection.", page, arguments)
        val seen = mutableSetOf<Long>()
        for (value in jobs) {
            val job = value as? JsonObject ?: mismatch("The jobs page contains a malformed job.", page, arguments)
            val jobId = id(job["id"]) ?: mismatch("The jobs page contains an invalid job ID.", job, arguments)
            if (!seen.add(jobId)) mismatch("The jobs page contains a duplicate job ID.", job, arguments)
            if (job["run_id"] != null && id(job["run_id"]) != id(run["id"])) mismatch("The jobs page includes a job from another workflow run.", job, arguments)
            if (attempt != null && job["run_attempt"] != null && id(job["run_attempt"]) != id(attempt)) mismatch("The jobs page includes a job from another workflow run attempt.", job, arguments)
            val head = (run["head_sha"] as? JsonPrimitive)?.content
            if (head != null && job["head_sha"] != null && !head.equals((job["head_sha"] as? JsonPrimitive)?.content, ignoreCase = true)) {
                mismatch("The jobs page includes a job from another commit.", job, arguments)
            }
        }
        return JsonObject(
            page + buildJsonObject {
                put("run_id", run.getValue("id"))
                listOf("head_sha", "head_branch", "workflow_id", "path", "event").forEach { key -> run[key]?.let { put(key, it) } }
                attempt?.let { put("run_attempt", it) }
                put("eligible_failed_job_ids_on_page", retryCandidates(run, jobs))
                put("retry_selection_scope", "Observed page only. Each selected job needs fresh authorization and validation. GitHub may also run dependent jobs.")
            }
        )
    }

    /** Suggestions never authorize dispatch. The write path re-reads both the selected job and its run. */
    private fun retryCandidates(run: JsonObject, jobs: JsonArray): JsonArray {
        fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        val runId = id(run["id"]) ?: return JsonArray(emptyList())
        val head = run.field("head_sha") ?: return JsonArray(emptyList())
        val attempt = (run["run_attempt"] as? JsonPrimitive)?.intOrNull ?: return JsonArray(emptyList())
        if (GitHubCiRerunPolicy.admit(head, attempt, head, attempt, run.field("status"), run.field("conclusion")) !=
            GitHubCiRerunPolicy.Decision.DISPATCH_FAILED_JOBS
        ) {
            return JsonArray(emptyList())
        }
        return JsonArray(
            jobs.mapNotNull { item ->
                val row = item as? JsonObject ?: return@mapNotNull null
                val jobId = id(row["id"]) ?: return@mapNotNull null
                val job = GitHubCiRerunPolicy.Job(
                    jobId,
                    id(row["run_id"]),
                    row.field("head_sha"),
                    (row["run_attempt"] as? JsonPrimitive)?.intOrNull,
                    row.field("status"),
                    row.field("conclusion")
                )
                if (GitHubCiRerunPolicy.eligibleJob(job, jobId, runId, head, attempt)) JsonPrimitive(jobId) else null
            }
        )
    }

    private fun validate(resource: JsonObject, arguments: JsonObject, idKey: String, kind: String) {
        val expected = id(arguments[idKey])
        if (expected == null || id(resource["id"]) != expected) mismatch("GitHub returned a different $kind.", resource, arguments)
        (arguments["expected_head_sha"] as? JsonPrimitive)?.content?.let { head ->
            val observed = (resource["head_sha"] as? JsonPrimitive)?.content
            if (!head.equals(observed, ignoreCase = true)) mismatch("The $kind belongs to another commit.", resource, arguments)
        }
    }

    private fun id(value: JsonElement?) = (value as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 }

    private fun mismatch(message: String, observed: JsonObject, arguments: JsonObject): Nothing = throw GitHubReadValidation(
        "GITHUB_CI_RESOURCE_MISMATCH",
        buildJsonObject {
            put("code", "GITHUB_CI_RESOURCE_MISMATCH")
            put("message", "$message Refresh the exact run/job and its revision before consuming CI evidence.")
            put("requested", JsonObject(arguments.filterKeys { it in setOf("run_id", "job_id", "expected_head_sha", "workflow_id", "run_attempt", "ref") }))
            put("observed", JsonObject(observed.filterKeys { it in setOf("id", "run_id", "head_sha", "head_branch", "run_attempt", "workflow_id", "path") }))
        }
    )
}
