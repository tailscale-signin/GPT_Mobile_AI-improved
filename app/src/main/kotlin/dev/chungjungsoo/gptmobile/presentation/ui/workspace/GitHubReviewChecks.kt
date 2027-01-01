package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCheckConclusion
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCheckReceipt
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCheckStatus
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCiVerdict
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringRequiredCheck
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubEngineeringCiPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Read-only projection. Observed branch checks carry no required-check policy. */
internal data class GitHubReviewChecks(
    val sha: String,
    val rows: List<Row>,
    val guidance: String? = null
) {
    data class Row(val name: String, val appId: Long?, val attempt: EngineeringCheckReceipt?) {
        val verdict = GitHubEngineeringCiPolicy.verdict(attempt)
    }

    companion object {
        private val commit = Regex("[0-9a-f]{40}")
        private val order = compareBy<Row> { it.verdict == EngineeringCiVerdict.PASSED }.thenBy { it.name }

        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }

        /** Receipts are written by GitHubEngineeringController after the second branch and policy read. */
        fun required(receipt: String): GitHubReviewChecks? {
            val data = try {
                Json.parseToJsonElement(receipt) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null
            val sha = data.text("sha")?.takeIf(commit::matches) ?: return null
            val rules = (data["required"] as? JsonArray ?: return null).map {
                val rule = it as? JsonObject ?: return null
                val name = rule.text("name")?.takeIf(String::isNotBlank) ?: return null
                val app = rule.number("appId")
                if (app == null && "appId" in rule && rule["appId"] != JsonNull) return null
                EngineeringRequiredCheck(name, app)
            }
            if (rules.isEmpty()) return GitHubReviewChecks(sha, emptyList(), "No required checks were recorded.")
            val checks = (data["checks"] as? JsonArray ?: return null).map {
                val row = it as? JsonObject ?: return null
                val source = row.text("source")?.takeIf { it == "check_run" || it == "status" } ?: return null
                val app = row.number("appId")
                if (app == null && "appId" in row && row["appId"] != JsonNull) return null
                EngineeringCheckReceipt(
                    name = row.text("name")?.takeIf(String::isNotBlank) ?: return null,
                    status = EngineeringCheckStatus.entries.find { it.name == row.text("status") } ?: return null,
                    conclusion = EngineeringCheckConclusion.entries.find { it.name == row.text("conclusion") },
                    headSha = row.text("headSha")?.takeIf(commit::matches) ?: return null,
                    runId = row.number("id") ?: return null,
                    appId = app,
                    source = source
                )
            }.groupBy { it.name }
            val rows = rules.distinct().map { rule ->
                val current = GitHubEngineeringCiPolicy.currentAttempt(sha, rule, checks[rule.name].orEmpty())
                Row(rule.name, rule.appId ?: current?.appId, current)
            }
            return GitHubReviewChecks(sha, rows.sortedWith(order))
        }

        fun observed(sha: String, data: JsonObject): GitHubReviewChecks? {
            if (!commit.matches(sha)) return null
            val runs = data["check_runs"] as? JsonArray ?: return null
            val rows = runs.mapNotNull {
                val run = it as? JsonObject ?: return@mapNotNull null
                if (run.text("head_sha") != sha) return@mapNotNull null
                val name = run.text("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val app = (run["app"] as? JsonObject)?.number("id")
                val check = EngineeringCheckReceipt(
                    name = name,
                    status = EngineeringCheckStatus.entries.find { it.name.lowercase() == run.text("status") } ?: EngineeringCheckStatus.QUEUED,
                    conclusion = EngineeringCheckConclusion.entries.find { it.name.lowercase() == run.text("conclusion") },
                    headSha = sha,
                    runId = run.number("id") ?: return@mapNotNull null,
                    appId = app
                )
                Row(name, app, check)
            }
            val total = (data["total_count"] as? JsonPrimitive)?.intOrNull
            val partial = rows.size != runs.size ||
                total != rows.size ||
                (data["truncated"] as? JsonPrimitive)?.booleanOrNull == true ||
                (data["has_more"] as? JsonPrimitive)?.booleanOrNull == true
            val guidance = when {
                partial -> "Only matching checks on this page are shown. Review the full list on GitHub."
                rows.isEmpty() -> "No checks reported for this commit yet."
                else -> "Branch protection rules are not included in this view."
            }
            return GitHubReviewChecks(sha, rows.sortedWith(order), guidance)
        }
    }
}
