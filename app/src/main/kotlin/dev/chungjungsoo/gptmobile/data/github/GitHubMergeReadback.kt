package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Confirm a completed write independently. A newer base tip needs ancestry proof. */
internal object GitHubMergeReadback {
    suspend fun confirm(
        response: JsonObject,
        number: Int,
        head: String,
        branch: String,
        read: suspend (String) -> JsonObject
    ): JsonObject {
        val merged = GitHubInventoryQuery.commitSha(response["sha"])?.content?.takeIf { it.length == 40 }
        val verified = try {
            if (merged == null || response["merged"] != JsonPrimitive(true)) {
                false
            } else {
                val pull = read("pulls/$number")
                val base = read("branches/${GitHubWorkspaceClient.segment(branch)}")
                val tip = GitHubInventoryQuery.commitSha((base["commit"] as? JsonObject)?.get("sha"))?.content
                val baseContainsMerge = if (tip == null || tip.length != 40) {
                    false
                } else if (tip == merged) {
                    true
                } else {
                    val comparison = read("compare/$merged...$tip?per_page=1")
                    comparison["status"] == JsonPrimitive("ahead") &&
                        (comparison["merge_base_commit"] as? JsonObject)?.get("sha") == JsonPrimitive(merged)
                }
                pull["number"] == JsonPrimitive(number) &&
                    pull["state"] == JsonPrimitive("closed") &&
                    pull["merged"] == JsonPrimitive(true) &&
                    pull["merge_commit_sha"] == JsonPrimitive(merged) &&
                    (pull["head"] as? JsonObject)?.get("sha") == JsonPrimitive(head) &&
                    (pull["base"] as? JsonObject)?.get("ref") == JsonPrimitive(branch) &&
                    base["name"] == JsonPrimitive(branch) &&
                    baseContainsMerge
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        return buildJsonObject {
            put("remote_state_verified", verified)
            put("pull_number", number)
            put("head_sha", head)
            put("base_ref", branch)
            put("merged", if (verified) JsonPrimitive(true) else kotlinx.serialization.json.JsonNull)
            put("merge_observation", if (verified) "VERIFIED" else "READBACK_REQUIRED")
            if (verified) {
                put("merge_commit_sha", requireNotNull(merged))
            } else {
                put("message", "The merge result still needs confirmation. Refresh the pull request before taking further action.")
            }
        }
    }
}
