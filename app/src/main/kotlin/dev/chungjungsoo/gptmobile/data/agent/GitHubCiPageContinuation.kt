package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity
import dev.chungjungsoo.gptmobile.data.github.GitHubCiLogIdentity
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Advance an exact native-issued CI page, without asking a model to restate its recipe. */
internal object GitHubCiPageContinuation {
    fun next(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        if (call.name.githubOperationFamily() != "github_ci" ||
            call.callId != result.callId ||
            result.isError ||
            result.sharedResult ||
            result.toolCallBudgetExhausted ||
            result.outputBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            "view_cursor" in call.arguments
        ) {
            return null
        }
        val args = GitHubActionIdentity.canonicalArguments(call.name, call.arguments)
        val action = args.text("action")
        if (action !in setOf("jobs", "logs")) return null
        val receipt = result.executionReceipt ?: return null
        val resource = receipt["resource_context"] as? JsonObject ?: return null
        if (receipt["schema"] != JsonPrimitive("github.dispatch.v1") ||
            receipt["parent_result_successful"] != JsonPrimitive(true) ||
            receipt["mutation_requests"] != JsonPrimitive(0) ||
            receipt["requires_reconciliation"] != JsonPrimitive(false) ||
            receipt["saved_view_source_call_id"] != JsonPrimitive(call.callId) ||
            listOf("owner", "repo").any { args.text(it).isBlank() || !args.text(it).equals(resource.text(it), true) }
        ) {
            return null
        }
        val source = ToolResultEnvelope.element(result.retainedContent ?: result.content) as? JsonObject ?: return null
        val data = GitHubSemanticSummary.data(source)
        if (data["has_more"] != JsonPrimitive(true) || data["pagination_inconsistent"] == JsonPrimitive(true)) return null
        if (!args.text("expected_head_sha").matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) ||
            !args.text("expected_head_sha").equals(data.text("head_sha"), true) ||
            listOf("run_id", "run_attempt").any { args.positive(it) == null || args.positive(it) != data.positive(it) }
        ) {
            return null
        }
        if (action == "logs" && !GitHubCiLogIdentity.captured(args, data)) return null
        val visible = GitHubReplayRecovery.envelope(result.content)
        val recipes = listOfNotNull(visible?.get("continuation_call") as? JsonObject) +
            listOf(visible?.get("remote_continuations"), receipt["retained_remote_continuations"])
                .flatMap { (it as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>().mapNotNull { it["call"] as? JsonObject }
        return recipes.distinct().firstNotNullOfOrNull { recipe ->
            val next = (recipe["arguments"] as? JsonObject)?.let { GitHubActionIdentity.canonicalArguments(call.name, it) } ?: return@firstNotNullOfOrNull null
            if (recipe["tool"] != JsonPrimitive(call.name) || "view_cursor" in next) return@firstNotNullOfOrNull null
            val moving = if (action == "jobs") setOf("page") else setOf("start_line", "start_offset", "expected_source_sha256")
            fun scope(value: JsonObject): JsonObject {
                val fields = (value - moving).toMutableMap()
                if (action == "jobs") fields.putIfAbsent("per_page", JsonPrimitive(30))
                return JsonObject(fields)
            }
            if (scope(args) != scope(next)) return@firstNotNullOfOrNull null
            val advances = if (action == "jobs") {
                val page = args.integer("page") ?: 1
                next.integer("page") == page + 1 && page in 1..999
            } else {
                val first = args.integer("start_line") ?: 1
                val offset = args.integer("start_offset") ?: 0
                val line = next.integer("start_line") ?: return@firstNotNullOfOrNull null
                val nextOffset = next.integer("start_offset") ?: 0
                val total = data.integer("total_lines") ?: return@firstNotNullOfOrNull null
                next["expected_source_sha256"] == data["source_sha256"] &&
                    (args["expected_source_sha256"] == null || args["expected_source_sha256"] == data["source_sha256"]) &&
                    line in first..total &&
                    nextOffset >= 0 &&
                    (line > first || nextOffset > offset) &&
                    (args.integer("end_line")?.let { line <= it } != false)
            }
            next.takeIf { advances }
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun JsonObject.positive(key: String) = text(key).toLongOrNull()?.takeIf { it > 0 }
    private fun JsonObject.integer(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
}
