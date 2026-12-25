package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A ceiling inside the accepted task; it cannot renew a task or provider deadline. */
internal data class GitHubExplanationBudget(val required: Boolean, val timeoutMillis: Long, val outputTokens: Int, val remainingTaskMillis: Long?, val remainingWorkerMillis: Long?) {
    val admitted: Boolean get() = timeoutMillis >= 5_000 && outputTokens >= 256

    fun json(): JsonObject = buildJsonObject {
        put("schema", "github.analysis-stage-budget.v1")
        put("purpose", "github-final-explanation")
        put("required", required)
        put("maximum_stage_millis", if (required) 60_000 else 20_000)
        put("timeout_millis", timeoutMillis)
        put("output_tokens_ceiling", outputTokens)
        put("minimum_output_tokens", 256)
        put("admitted", admitted)
        remainingTaskMillis?.let { put("remaining_task_millis", it) }
        remainingWorkerMillis?.let { put("remaining_worker_millis", it) }
        put("renews_task_deadline", false)
        put("provider_deadline_policy", "UNCHANGED")
    }

    companion object {
        fun resolve(required: Boolean, outputAllowance: Int?, remainingTaskMillis: Long?, remainingWorkerMillis: Long? = null): GitHubExplanationBudget = GitHubExplanationBudget(
            required,
            listOfNotNull(if (required) 60_000L else 20_000L, remainingTaskMillis, remainingWorkerMillis).min().coerceAtLeast(0),
            (outputAllowance ?: 0).coerceIn(0, 768),
            remainingTaskMillis?.coerceAtLeast(0),
            remainingWorkerMillis?.coerceAtLeast(0)
        )
    }
}
