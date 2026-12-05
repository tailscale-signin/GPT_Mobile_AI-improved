package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Observations about an immutable candidate, never an approval to merge or publish it. */
data class GitHubReleaseCandidate(
    val repository: String,
    val branch: String,
    val commitSha: String,
    val observedHead: String,
    val branchStableDuringRead: Boolean,
    val checks: String,
    val checkCount: Int,
    val failingChecks: List<String>,
    val pullNumber: Int?,
    val merged: Boolean?,
    val mergeCommitSha: String?,
    val observedAt: Long = System.currentTimeMillis()
) {
    val current: Boolean get() = branchStableDuringRead && commitSha == observedHead

    companion object {
        internal fun project(
            repository: String,
            branch: String,
            commitSha: String,
            beforeHead: String,
            afterHead: String,
            checks: JsonObject,
            statuses: JsonObject,
            pulls: JsonArray,
            complete: Boolean
        ): GitHubReleaseCandidate {
            require(listOf(commitSha, beforeHead, afterHead).all { it.matches(Regex("[a-fA-F0-9]{40}")) })
            val runs = (checks["check_runs"] as? JsonArray).orEmpty()
            val identified = runs.all { (it as? JsonObject)?.text("head_sha") == commitSha } && statuses.text("sha") == commitSha
            val summary = if (complete && identified) runCatching { gitHubCheckSummary(checks, statuses, waitForAll = true) }.getOrDefault("UNKNOWN") else "UNKNOWN"
            val failures = runs.mapNotNull { it as? JsonObject }.filter {
                it.text("conclusion") in setOf("failure", "cancelled", "timed_out", "action_required", "startup_failure")
            }.map { it.text("name").take(160) }.filter(String::isNotBlank).distinct().take(10)
            val matched = pulls.takeIf { complete }.orEmpty().mapNotNull { it as? JsonObject }.filter { pull ->
                val head = pull["head"] as? JsonObject
                val base = pull["base"] as? JsonObject
                head?.text("sha") == commitSha &&
                    head.text("ref") == branch &&
                    (head["repo"] as? JsonObject)?.text("full_name").equals(repository, true) &&
                    (base?.get("repo") as? JsonObject)?.text("full_name").equals(repository, true)
            }.singleOrNull()
            val merged = matched?.let {
                when {
                    it.text("merged_at").isNotBlank() && it.text("merge_commit_sha").matches(Regex("[a-fA-F0-9]{40}")) -> true
                    it.text("state") in setOf("open", "closed") && it["merged_at"] == kotlinx.serialization.json.JsonNull -> false
                    else -> null
                }
            }
            return GitHubReleaseCandidate(
                repository, branch, commitSha, afterHead, beforeHead == afterHead, summary, runs.size + ((statuses["total_count"] as? JsonPrimitive)?.intOrNull ?: 0),
                if (identified) failures else emptyList(), (matched?.get("number") as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
                merged, matched?.text("merge_commit_sha")?.takeIf { merged == true }
            )
        }

        private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
}

enum class GitHubReleaseChannel { STABLE, PREVIEW, ALL }

internal fun GitHubApkBuild.inChannel(channel: GitHubReleaseChannel): Boolean = when (channel) {
    GitHubReleaseChannel.STABLE -> source == GitHubBuildSource.RELEASE && !prerelease
    GitHubReleaseChannel.PREVIEW -> source == GitHubBuildSource.WORKFLOW || prerelease
    GitHubReleaseChannel.ALL -> true
}
