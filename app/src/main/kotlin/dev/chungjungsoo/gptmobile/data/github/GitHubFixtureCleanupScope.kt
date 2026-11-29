package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Conditional cleanup is excluded only after every selected owned workflow finished successfully. */
internal object GitHubFixtureCleanupScope {
    fun cancellationNotNeeded(task: String, fixtures: List<JsonObject>): Boolean {
        if (GitHubIntegrationTestMode.selected(task) != GitHubIntegrationTestMode.FIXTURE) return false
        val selected = fixtures.mapNotNull { parent ->
            val children = (parent["resource_fixtures"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .filter { it["kind"] == JsonPrimitive("workflow") }
            children.takeIf { it.isNotEmpty() }?.let { parent to it }
        }
        return selected.isNotEmpty() &&
            selected.all { (parent, children) ->
                parent["ownership_verified"] == JsonPrimitive(true) &&
                    parent["final_state_verified"] == JsonPrimitive(true) &&
                    parent["cleanup_status"] == JsonPrimitive("CLEANED") &&
                    parent["lifecycle_state"] == JsonPrimitive("REMOVED_VERIFIED") &&
                    children.all { child ->
                        listOf("creation_attempted", "ownership_verified", "ownership_read_verified", "final_state_verified", "workflow_succeeded", "exercised")
                            .all { child[it] == JsonPrimitive(true) } &&
                            child["cleanup_status"] == JsonPrimitive("TERMINAL_RETAINED") &&
                            child["run_status"] == JsonPrimitive("completed") &&
                            child["run_conclusion"] == JsonPrimitive("success") &&
                            listOf("run_id", "run_attempt").all { key -> (child[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull?.let { it > 0 } == true } &&
                            !(child["verification_receipt"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank() &&
                            "cleanup_receipt" !in child
                    }
            }
    }
}
