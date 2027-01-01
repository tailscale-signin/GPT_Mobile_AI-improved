package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Jobs that ended without a verdict. GitHub reports a job that never got a machine, or that ran into its
 * time limit, as cancelled rather than failed. Results it should have produced are then missing, which can
 * fail a later job. Without this observation only that later job is visible.
 */
internal object GitHubStoppedJobs {
    const val KEY = "stopped_jobs"
    private const val MAX_JOBS = 6
    private val conclusions = setOf("cancelled", "timed_out", "startup_failure")

    /** [jobs] must already belong to the requested run, attempt and revision. */
    fun observe(jobs: List<JsonObject>): JsonArray? = jobs
        .filter { it.text("status") == "completed" && it.text("conclusion") in conclusions }
        .mapNotNull(::observation)
        .take(MAX_JOBS)
        .takeIf(List<JsonObject>::isNotEmpty)
        ?.let(::JsonArray)

    private fun observation(job: JsonObject): JsonObject? {
        val id = job.text("id").toLongOrNull()?.takeIf { it > 0 } ?: return null
        val name = job.text("name").takeIf { it.isNotBlank() && it.length <= MAX_NAME } ?: return null
        val steps = (job["steps"] as? JsonArray)?.filterIsInstance<JsonObject>()
        return buildJsonObject {
            put("job_id", id)
            put("job_name", name)
            put("conclusion", job.text("conclusion"))
            for (key in listOf("run_id", "run_attempt")) job.text(key).toLongOrNull()?.takeIf { it > 0 }?.let { put(key, it) }
            // An absent field is unknown. Only a recorded empty value shows that nothing started.
            if (steps != null) put("first_step_started", steps.any { it.text("conclusion") != "skipped" })
            if ("runner_name" in job) put("machine_assigned", job.text("runner_name").isNotBlank())
            (job["duration_ms"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.let { put("minutes", it / 60_000) }
            steps?.firstOrNull { it.text("conclusion") in conclusions }?.text("name")
                ?.takeIf { it.isNotBlank() && it.length <= MAX_NAME }?.let { put("stopped_step", it) }
        }
    }

    /** States only what was recorded. Why GitHub or a person stopped the job stays open. */
    fun describe(row: JsonObject, safe: (String) -> String): String {
        val ended = if (row.text("conclusion") == "timed_out") "timed out" else "was stopped"
        val after = row.text("minutes").toLongOrNull()?.let { " after $it min" }.orEmpty()
        val detail = when {
            row["first_step_started"] == JsonPrimitive(false) && row["machine_assigned"] == JsonPrimitive(false) ->
                " without getting a machine or starting a step. It left no results for later jobs"
            row["first_step_started"] == JsonPrimitive(false) -> " before a step started. It left no results for later jobs"
            row.text("stopped_step").isNotBlank() -> " during ${safe(row.text("stopped_step"))}. Its later steps did not finish"
            else -> ". It gave no pass or fail result"
        }
        return "Job ${safe(row.text("job_name"))} $ended$after$detail"
    }

    private const val MAX_NAME = 160
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
