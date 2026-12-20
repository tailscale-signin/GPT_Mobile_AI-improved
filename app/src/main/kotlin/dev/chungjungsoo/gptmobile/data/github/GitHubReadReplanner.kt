package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The model ranks operation kinds only. It cannot supply an argument, resource, tool or cursor. */
internal object GitHubReadReplanner {
    const val ROLE = "github-read-replan"
    const val INSTRUCTION = "Choose one independent GitHub read to maximize new test coverage after stalled checks. Prefer operations unlocking more untested checks. Return just the option number."
    private val safeName = Regex("[a-z_]{1,64}")

    // The final analysis can use the full admitted input window. Protect it even
    // when a finite turn allowance is shared with other generations.
    fun canFundRanking(limit: Int, committed: Long?, rankingInput: Int, rankingOutput: Int, finalInput: Int, finalOutput: Int): Boolean {
        if (rankingInput <= 0 || rankingOutput !in 32..128 || finalInput <= 0 || finalOutput < 256) return false
        if (limit == Int.MAX_VALUE) return true
        if (committed == null || committed !in 0L..limit.toLong()) return false
        val templateAllowance = 1536L
        val required = rankingInput.toLong() + rankingOutput + finalInput + minOf(finalOutput, 768) + templateAllowance * 2
        return limit - committed >= required
    }

    class Options(private val choices: List<JsonObject>, val prompt: String) {
        fun apply(plan: GitHubChecklistSchedule.Plan, raw: String): GitHubChecklistSchedule.Plan {
            val index = raw.trim().takeIf { it.matches(Regex("[1-8]")) }?.toInt() ?: return plan
            val row = choices.getOrNull(index - 1) ?: return plan
            val rows = plan.snapshot["candidates"] as? JsonArray ?: return plan
            if (row !in rows || row["admission"] != JsonPrimitive("READY")) return plan
            val name = (row["tool"] as JsonPrimitive).content
            val args = row["arguments"] as JsonObject
            val id = GitHubEvidenceBook.digest(name + "|" + args).take(20)
            val next = ProviderEvent.ToolCall("checklist-replan-$id", name, args)
            val snapshot = JsonObject(
                plan.snapshot + buildJsonObject {
                    put("prior_selection_reason", plan.snapshot.getValue("selection_reason"))
                    put("selection_reason", "AI_RANKED_AUTHORIZED_READ")
                    put("next_call", JsonObject(row.filterKeys { it in setOf("tool", "arguments") }))
                    put("candidates", JsonArray(rows.filterIsInstance<JsonObject>().map { JsonObject(it + ("selected" to JsonPrimitive(it == row))) }))
                }
            )
            return GitHubChecklistSchedule.Plan(next, snapshot)
        }
    }

    fun options(
        task: String,
        plan: GitHubChecklistSchedule.Plan,
        receipts: Map<String, JsonObject>,
        tools: List<AgentToolDefinition>,
        remaining: Int?,
        reserve: Int
    ): Options? {
        if (GitHubIntegrationExecutionMode.from(task) != GitHubIntegrationExecutionMode.AI_ASSISTED ||
            !GitHubChecklistScope.readOnly(task) ||
            remaining == null ||
            remaining <= reserve ||
            plan.snapshot["selection_reason"] !in setOf(JsonPrimitive("READY_ACTION"), JsonPrimitive("REPRESENTATIVE_FIRST_READ")) ||
            GitHubChecklistSchedule.current(plan.snapshot, receipts) == null
        ) {
            return null
        }
        val attempts = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["tool"] != JsonPrimitive(GitHubAuthorizedCatalog.TOOL) }
        // A full or partial traversal is progress. Only repeated failures or identical
        // successful reads warrant spending a separate planning invocation.
        val recent = attempts.takeLast(2)
        if (recent.size != 2 || recent.any { it["arguments"] !is JsonObject }) return null
        val failures = recent.all { it["success"] == JsonPrimitive(false) }
        val repeated = recent[0]["tool"] == recent[1]["tool"] &&
            recent[0]["arguments"] == recent[1]["arguments"] &&
            recent[0]["result_sha256"] != null &&
            recent[0]["result_sha256"] == recent[1]["result_sha256"]
        if (!failures && !repeated) return null
        val choices = mutableListOf<JsonObject>()
        val labels = mutableSetOf<String>()
        val prompt = StringBuilder("Two checks stalled. Eligible alternatives (potential dependent checks):\n")
        for (row in (plan.snapshot["candidates"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            if (row["admission"] != JsonPrimitive("READY")) continue
            val name = (row["tool"] as? JsonPrimitive)?.content ?: continue
            val family = name.githubOperationFamily()
            val args = row["arguments"] as? JsonObject ?: continue
            val action = (args["action"] as? JsonPrimitive)?.content ?: continue
            if (!family.matches(safeName) ||
                !action.matches(safeName) ||
                !GitHubAuthorizationBoundary.isReplayableRead(name, args) ||
                GitHubAuthorizationBoundary.isBranchSelection(name, args) ||
                args.keys.any { it.contains("cursor") || it == "page" } ||
                attempts.any { it["tool"] == row["tool"] && it["arguments"] == args }
            ) {
                continue
            }
            val tool = tools.singleOrNull { it.modelVisible && it.name == name } ?: continue
            if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty() || !labels.add("$family/$action")) continue
            choices += row
            val unlocks = (row["potential_downstream_actions"] as? JsonPrimitive)?.intOrNull ?: 0
            prompt.append("${choices.size}. $family/$action ($unlocks)\n")
            if (choices.size == 8) break
        }
        return if (choices.size >= 2) Options(choices, prompt.toString()) else null
    }
}
