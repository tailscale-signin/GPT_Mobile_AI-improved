package dev.chungjungsoo.gptmobile.data.github

import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Issue updates retain their existing HTTP journal; a changed lease cannot erase an unknown write. */
internal object GitHubIssueMutation {
    suspend fun update(
        root: String,
        args: JsonObject,
        read: suspend (String) -> JsonObject,
        write: suspend (String, HttpMethod, JsonObject, Boolean) -> JsonObject,
        retained: suspend (String, HttpMethod, JsonObject) -> Boolean,
        requireCurrent: suspend () -> Unit
    ): JsonObject {
        require(root.matches(Regex("/repos/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) { "Select one repository." }
        val number = (args["issue_number"] as? JsonPrimitive)?.longOrNull
        require(number != null && number in 1..Int.MAX_VALUE) { "Select one issue." }
        val expected = args.text("expected_updated_at")
        require(expected.isNotBlank()) { "Read the issue's updated_at before reviewing an update." }
        val body = JsonObject(args.filterKeys { it in setOf("title", "body", "state") })
        require(body.isNotEmpty()) { "Supply title, body or state." }
        require(body.values.all { it is JsonPrimitive && it.isString }) { "Issue fields must be strings." }
        body["state"]?.let { require(body.text("state") in setOf("open", "closed")) }
        val path = "$root/issues/$number"
        requireCurrent()
        // Current read access is required even for a private saved receipt.
        // An observed closed state cannot reconcile who sent an unknown write.
        val before = read(path)
        requireCurrent()
        require("pull_request" !in before) { "Use github_pr for pull requests." }
        val issueId = (before["id"] as? JsonPrimitive)?.longOrNull
        require(issueId != null && issueId > 0 && (before["number"] as? JsonPrimitive)?.longOrNull == number) { "The live issue identity is unavailable or changed." }
        val replayOnly = retained(path, HttpMethod.Patch, body)
        requireCurrent()
        if (!replayOnly) require(expected == before.text("updated_at")) { "Issue changed; refresh and review it before updating." }
        // The adapter enforces replayOnly again at physical dispatch. A claim
        // becoming definitively rejected cannot turn this lookup into a write.
        val result = write(path, HttpMethod.Patch, body, replayOnly)
        requireCurrent()
        if (result["id"] != before["id"] || (result["number"] as? JsonPrimitive)?.longOrNull != number || "pull_request" in result) {
            throw GitHubExecutionBlocked(
                buildJsonObject {
                    put("status", "RECONCILE_REQUIRED")
                    put("code", "GITHUB_ISSUE_MUTATION_IDENTITY_UNCONFIRMED")
                    put("upstream_completed", true)
                    put("verified", false)
                    put("message", "The saved operation result does not identify the currently readable issue. Retain its original HTTP receipt and reconcile the exact target; do not submit a replacement write.")
                    result["execution"]?.let { put("execution", it) }
                }
            )
        }
        return buildJsonObject {
            put("issue", result)
            put("upstream_completed", true)
            put("remote_state_verified", false)
            put("retained_operation", replayOnly)
            put("expected_updated_at", result["updated_at"] ?: JsonNull)
            put("history_scope", "This receipt records the original operation; a subsequent live issue read is required to verify its current disposition. Issue closure does not complete outstanding repair or runtime verification.")
            if (replayOnly) {
                put("current_observation", JsonObject(before.filterKeys { it in setOf("id", "number", "state", "updated_at") }))
            } else {
                put("previous", JsonObject(before.filterKeys { it in setOf("id", "number", "title", "body", "state", "updated_at") }))
            }
            put(
                "continuation",
                buildJsonObject {
                    put("action", "issue_context")
                    put("issue_number", number)
                    put("verify_live", true)
                }
            )
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
