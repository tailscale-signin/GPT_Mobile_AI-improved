package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Evidence about one finished attempt of a workflow run.
 *
 * GitHub gives a rerun a new attempt number and new job IDs. The job list, the job and the log of an
 * attempt that has ended therefore never change, so a reading of them does not expire. An attempt that
 * is still running, a log that was cut, and every reading that describes "the latest" run stay mutable.
 */
internal object GitHubSettledAttempt {
    private val sha = Regex("[a-fA-F0-9]{40}")

    fun observed(receipt: JsonObject): Boolean {
        if ((receipt.text("tool")).githubOperationFamily() != "github_ci" || receipt["success"] != JsonPrimitive(true)) return false
        val arguments = receipt["arguments"] as? JsonObject ?: return false
        if ("view_cursor" in arguments) return false
        val data = GitHubStatusEvidence.data(receipt) ?: return false
        if (data["observationTruncated"] == JsonPrimitive(true)) return false
        if (!sha.matches(data.text("head_sha")) || data.positive("run_id") == null || data.positive("run_attempt") == null) return false
        // The request must name the same attempt. A result for "the latest attempt" describes a moving target.
        if (listOf("run_id", "run_attempt").any { key -> arguments[key]?.let { it != data[key] } == true }) return false
        return when (arguments.text("action")) {
            "logs" -> data.positive("job_id") != null &&
                data["job_id"] == arguments["job_id"] &&
                data["job_status"] == JsonPrimitive("completed") &&
                data["log_complete"] == JsonPrimitive(true)
            "job" -> data["id"] == arguments["job_id"] && ended(data)
            "jobs" -> {
                val jobs = (data["jobs"] as? JsonArray)?.map { it as? JsonObject ?: return false } ?: return false
                arguments.positive("run_attempt") != null &&
                    data["complete"] == JsonPrimitive(true) &&
                    data["has_more"] == JsonPrimitive(false) &&
                    jobs.isNotEmpty() &&
                    jobs.all { ended(it) && it["run_attempt"] == data["run_attempt"] && it["run_id"] == data["run_id"] }
            }
            else -> false
        }
    }

    private fun ended(job: JsonObject): Boolean = job["status"] == JsonPrimitive("completed") && job.text("conclusion").isNotBlank()

    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.positive(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
}
