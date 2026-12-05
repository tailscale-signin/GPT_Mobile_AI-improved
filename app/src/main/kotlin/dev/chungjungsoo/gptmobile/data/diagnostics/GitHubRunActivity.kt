package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Observed events describe a stopped collection, never dispatch or task completion. */
internal class GitHubRunActivity {
    enum class Stage { NOT_OBSERVED, RESTORED_RESULTS, PROVIDER_EVENT, TOOL_STARTED, TOOL_FINISHED }
    enum class Stop { FAILED_EVENT, UPSTREAM_EXCEPTION, MISSING_TERMINAL }

    private var stage = Stage.NOT_OBSERVED
    private var started = 0
    private var finished = 0
    private var restored = 0
    private var capped = false

    fun providerEvent() {
        stage = Stage.PROVIDER_EVENT
    }

    fun toolStarted() {
        stage = Stage.TOOL_STARTED
        started = add(started, 1)
    }

    fun toolFinished() {
        stage = Stage.TOOL_FINISHED
        finished = add(finished, 1)
    }

    fun resultsRestored(count: Int) {
        if (count < 0) return
        stage = Stage.RESTORED_RESULTS
        restored = add(restored, count)
    }

    fun snapshot(stop: Stop): JsonObject = buildJsonObject {
        put("github_run_last_observed_stage", stage.name)
        put("github_run_stop_observation", stop.name)
        put("github_run_tool_started_events", started)
        put("github_run_tool_finished_events", finished)
        put("github_run_restored_result_count", restored)
        put("github_run_activity_counts_capped", capped)
    }

    private fun add(current: Int, amount: Int): Int {
        val total = current.toLong() + amount
        if (total > MAX_COUNT) capped = true
        return total.coerceAtMost(MAX_COUNT.toLong()).toInt()
    }

    companion object {
        const val FEATURE = "GITHUB_RUN_ACTIVITY_V1"
        private const val MAX_COUNT = 1_000_000
        val countFields = setOf("github_run_tool_started_events", "github_run_tool_finished_events", "github_run_restored_result_count")
        val fields = countFields + setOf("github_run_last_observed_stage", "github_run_stop_observation", "github_run_activity_counts_capped")

        fun validValue(key: String, value: JsonElement): JsonElement? {
            val primitive = value as? JsonPrimitive ?: return null
            if (key == "github_run_last_observed_stage") return primitive.takeIf { it.isString && it.content in Stage.entries.map(Stage::name) }
            if (key == "github_run_stop_observation") return primitive.takeIf { it.isString && it.content in Stop.entries.map(Stop::name) }
            if (key == "github_run_activity_counts_capped") return primitive.takeUnless { it.isString }?.booleanOrNull?.let(::JsonPrimitive)
            if (key !in countFields) return null
            return primitive.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..MAX_COUNT }?.let(::JsonPrimitive)
        }
    }
}
