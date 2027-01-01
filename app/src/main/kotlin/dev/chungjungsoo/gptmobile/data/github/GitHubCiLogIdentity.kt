package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Historical log evidence has a stronger identity than the mutable latest run. */
internal object GitHubCiLogIdentity {
    private val sha = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")
    private val component = Regex("[A-Za-z0-9_.-]+")
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun JsonObject.id(key: String) = text(key).toLongOrNull()?.takeIf { it > 0 }

    fun source(owner: String, repo: String, job: JsonObject, run: Long? = null, attempt: Int? = null, head: String? = null): String? {
        if (!component.matches(owner) || !component.matches(repo) || job.text("status") != "completed") return null
        val jobId = job.id("id") ?: return null
        val runId = job.id("run_id") ?: run?.takeIf { it > 0 } ?: return null
        val runAttempt = job.id("run_attempt") ?: attempt?.toLong()?.takeIf { it > 0 } ?: return null
        val revision = job.text("head_sha").ifBlank { head.orEmpty() }.takeIf(sha::matches) ?: return null
        if (run != null && run != runId || attempt != null && attempt.toLong() != runAttempt || head != null && !head.equals(revision, true)) return null
        return buildJsonObject {
            put("repository", "${owner.lowercase(Locale.ROOT)}/${repo.lowercase(Locale.ROOT)}")
            put("head_sha", revision.lowercase(Locale.ROOT))
            put("run_id", runId)
            put("run_attempt", runAttempt)
            put("job_id", jobId)
            // A changed terminal observation cannot borrow the previous source.
            listOf("conclusion", "started_at", "completed_at").forEach { field -> job[field]?.let { put(field, it) } }
        }.toString()
    }

    /** Only explicit immutable selectors can reuse a short-lived job observation. */
    fun metadataKey(origin: String, token: String, taskScope: String, arguments: JsonObject): String? {
        val owner = arguments.text("owner").takeIf(component::matches) ?: return null
        val repo = arguments.text("repo").takeIf(component::matches) ?: return null
        val head = arguments.text("expected_head_sha").takeIf(sha::matches) ?: return null
        val run = arguments.id("run_id") ?: return null
        val attempt = arguments.id("run_attempt") ?: return null
        val job = arguments.id("job_id") ?: return null
        return "ci-log-job:$origin:${GitHubRepositoryStateStore.digest(token)}:${GitHubRepositoryStateStore.digest(taskScope)}:" +
            "/repos/${owner.lowercase(Locale.ROOT)}/${repo.lowercase(Locale.ROOT)}/actions/jobs/$job:${head.lowercase(Locale.ROOT)}:$run:$attempt"
    }

    fun matches(job: JsonObject, arguments: JsonObject): Boolean =
        job.text("status") == "completed" &&
            job.id("id") == arguments.id("job_id") &&
            job.id("run_id") == arguments.id("run_id") &&
            job.id("run_attempt") == arguments.id("run_attempt") &&
            job.text("head_sha").matches(sha) &&
            job.text("head_sha").equals(arguments.text("expected_head_sha"), true)

    fun captured(arguments: JsonObject, data: JsonObject): Boolean =
        listOf("run_id", "run_attempt", "job_id").all { arguments.id(it) != null && arguments.id(it) == data.id(it) } &&
            arguments.text("expected_head_sha").matches(sha) &&
            arguments.text("expected_head_sha").equals(data.text("head_sha"), true) &&
            data.text("job_status") == "completed" &&
            data["source_capture_complete"] == JsonPrimitive(true) &&
            data["transport_complete"] == JsonPrimitive(true) &&
            data["log_complete"] == JsonPrimitive(true) &&
            data.text("source_sha256").matches(Regex("[a-f0-9]{64}"))
}
