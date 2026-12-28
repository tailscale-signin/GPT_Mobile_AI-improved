package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Checks of the repository that the reads of a tool test saw fail.
 *
 * A test of the tools passes when a read works, also when the read reports a broken build. The report
 * names these checks apart from the test result, so that a green tool test cannot hide them.
 */
internal object GitHubObservedCheckFailures {
    data class Failure(val name: String, val conclusion: String, val headSha: String, val output: String)

    private val unsuccessful = setOf("failure", "timed_out", "cancelled", "startup_failure", "action_required")

    /** The latest observation of each check decides. A check that passed later is not listed. */
    fun from(receipts: Collection<JsonObject>): List<Failure> {
        val checks = linkedMapOf<String, JsonObject>()
        val outputs = mutableMapOf<String, String>()
        val reads = receipts.filter {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["success"] == JsonPrimitive(true) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE")
        }
        for (receipt in reads) {
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: continue
            when (receipt.text("tool").githubOperationFamily() to (receipt["arguments"] as? JsonObject)?.text("action")) {
                "github_context" to "checks" -> root.child("check_details")?.rows("check_runs")
                "github_pr" to "context" -> root.child("qualification_snapshot")?.child("feeds")?.child("checks")?.rows("rows")
                "github_ci" to "failure" -> {
                    // A check run of GitHub Actions and its job share one number.
                    val rows = root.rows("diagnosis")
                    val named = rows.firstOrNull { "exception_type" in it }?.get("excerpt") as? JsonPrimitive
                    (named ?: rows.firstNotNullOfOrNull { row -> (row["step_output"] as? JsonArray)?.lastOrNull() as? JsonPrimitive })
                        ?.contentOrNull?.let { outputs[root.text("job_id")] = it }
                    null
                }
                else -> null
            }.orEmpty().filter { it.text("id").isNotBlank() && it.text("name").isNotBlank() }.forEach { checks[it.text("id")] = it }
        }
        return checks.values.filter { it.text("conclusion") in unsuccessful }.map { check ->
            Failure(check.text("name"), check.text("conclusion"), check.text("head_sha"), outputs[check.text("id")].orEmpty())
        }
    }

    private fun JsonObject.child(key: String) = get(key) as? JsonObject
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
