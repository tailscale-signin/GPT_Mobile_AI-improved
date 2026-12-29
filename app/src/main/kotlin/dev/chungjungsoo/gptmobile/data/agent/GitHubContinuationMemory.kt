package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceRelevance
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Task control state is required input, independently of optional source replay. */
internal object GitHubContinuationMemory {
    private const val SCHEMA = "github.continuation-control.v1"

    fun isRequiredAnnotation(value: JsonObject): Boolean = value["schema"] in setOf(JsonPrimitive(SCHEMA), JsonPrimitive("github.runner-instruction.v1"))

    private fun retireExhaustedRecipes(record: JsonObject): JsonObject {
        if (record["argument_repair_exhausted"] != JsonPrimitive(true)) return record
        return JsonObject(
            record - "correction_call" - "correction_calls" + mapOf(
                "corrected_proposal_limit" to JsonPrimitive(0),
                "argument_repair_pending" to JsonPrimitive(false)
            )
        )
    }

    /** Retain the exact first-handoff read as guidance, never as a renewed correction allowance. */
    private fun independentReadGuidance(result: AgentToolResult, payload: JsonObject): JsonObject? {
        if (!DiscoveryArgumentProgress.independentReadHandoff(result)) return null
        if (payload["independent_read_available"] != JsonPrimitive(true) || payload["corrected_proposal_limit"] != JsonPrimitive(0)) return null
        val recipe = (payload["independent_read_call"] ?: payload["correction_call"]) as? JsonObject ?: return null
        if (recipe.keys != setOf("tool", "arguments")) return null
        val tool = (recipe["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val arguments = recipe["arguments"] as? JsonObject ?: return null
        if (payload["operation"] != JsonPrimitive(tool) || tool.githubOperationFamily() !in setOf("github_ci", "github_read")) return null
        if (!GitHubAuthorizationBoundary.isReplayableRead(tool, arguments)) return null
        val digest = JsonPrimitive(ScopedToolGrant.canonicalHash(recipe))
        if (result.executionReceipt?.get("argument_repair_independent_recipe_sha256") != digest) return null
        return recipe
    }

    private fun matchesDiscoveryCorrection(record: JsonObject, call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean {
        if (call.name != ProgressiveToolCatalog.NAME || record["tool"] != JsonPrimitive(call.name)) return false
        val recipe = record["correction_call"] as? JsonObject ?: return false
        return recipe["tool"] == JsonPrimitive(call.name) &&
            (recipe["arguments"] == call.arguments || recipe["arguments"] == result.executionReceipt?.get("canonical_arguments"))
    }

    fun control(result: AgentToolResult): JsonObject? {
        val payload = payload(result) ?: return null
        if (payload["question"] is JsonPrimitive && payload["user_answer"] is JsonPrimitive && payload["cancelled"] is JsonPrimitive) {
            return JsonObject(payload.filterKeys { it in setOf("question", "user_answer", "answer_source", "cancelled") })
        }
        if (!result.isError || result.dispatched || result.errorCode != "INVALID_ARGUMENTS") return null
        val retained = payload.filterKeys {
            it in setOf("schema", "operation", "state", "validation_errors", "reason", "missing_fields", "invalid_fields", "required_selector", "correction_call", "correction_calls", "recovery_call", "corrected_proposal_limit")
        }
        if (retained.isEmpty()) return null
        val control = retireExhaustedRecipes(
            JsonObject(
                retained + result.executionReceipt.orEmpty().filterKeys {
                    it in setOf("argument_repair_signature_hash", "argument_repair_attempt", "argument_repair_exhausted", "argument_repair_pending", "argument_repair_local_recipe_sha256")
                } + mapOf("error_code" to JsonPrimitive("INVALID_ARGUMENTS"), "dispatched" to JsonPrimitive(false))
            )
        )
        val independentRead = independentReadGuidance(result, payload) ?: return control
        // This separate proposal survives replay projection and remains subject to
        // normal current-schema, repository authorization and execution admission.
        return JsonObject(
            control + mapOf(
                "independent_read_call" to independentRead,
                "independent_read_available" to JsonPrimitive(true),
                "independent_read_requires_fresh_admission" to JsonPrimitive(true)
            )
        )
    }

    fun retain(exchanges: List<AgentToolExchange>): String = snapshot(exchanges)?.toString().orEmpty()

    fun snapshot(exchanges: List<AgentToolExchange>, task: String? = null, includeFinding: Boolean = false): JsonObject? {
        val decisions = linkedMapOf<String, JsonObject>()
        val corrections = linkedMapOf<String, JsonObject>()
        val findings = linkedMapOf<String, JsonObject>()
        for (exchange in exchanges) {
            val calls = exchange.calls.associateBy { it.callId }
            for (result in exchange.results) {
                for (carried in result.assistMetadata.filter { it["schema"] == JsonPrimitive(SCHEMA) }) {
                    // The carrier is the complete state at that point. Merging
                    // older rejected calls would resurrect an already corrected constraint.
                    decisions.clear()
                    corrections.clear()
                    findings.clear()
                    (carried["decisions"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { record ->
                        decisions[record["tool"].toString() + ":" + record["question"].toString()] = record
                    }
                    (carried["corrections"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { record ->
                        (record["constraint_key"] as? JsonPrimitive)?.contentOrNull?.let { corrections[it] = retireExhaustedRecipes(record) }
                    }
                    if (includeFinding) (carried["finding"] as? JsonObject)?.let { finding -> findings[finding["receipt_reference"].toString()] = finding }
                }
                val call = calls[result.callId] ?: continue
                val operation = call.name.githubOperationFamily()
                val action = GitHubOperationTool.nativeArguments(call.name, call.arguments)?.get("action") ?: call.arguments["action"]
                val key = operation + "__" + call.name.substringAfter("__", "") + ":" + action.toString()
                if (!result.isError) {
                    corrections.remove(key)
                    // An action-only proposal can be repaired by a query-only
                    // lookup. Retire the exact recipe even when action keys differ.
                    if (call.name == ProgressiveToolCatalog.NAME) {
                        corrections.entries.removeAll { matchesDiscoveryCorrection(it.value, call, result) }
                    }
                }
                if (includeFinding && !result.isError) {
                    val summary = (result.executionReceipt?.get("semantic_summary") ?: payload(result)?.get("semantic_summary")) as? JsonObject
                    if (summary?.get("schema") == JsonPrimitive("github.semantic-summary.v1")) {
                        val finding = buildJsonObject {
                            put("receipt_reference", "tool-batch/${result.callId}")
                            put("observations", GitHubSemanticSummary.bounded(summary, 1400))
                        }
                        findings[finding["receipt_reference"].toString()] = finding
                    }
                }
                val state = control(result) ?: continue
                val record = buildJsonObject {
                    put("tool", call.name)
                    put("receipt_reference", "tool-batch/${result.callId}")
                    if (operation != "github_decide") put("constraint_key", key)
                    state.forEach { (field, value) -> put(field, value) }
                }
                if (operation == "github_decide" && "user_answer" in state) {
                    // A later answer to the same exact question supersedes the old
                    // answer. Distinct questions are never silently forgotten.
                    decisions[record["tool"].toString() + ":" + state["question"].toString()] = record
                } else if (result.isError && result.errorCode == "INVALID_ARGUMENTS") {
                    corrections[key] = record
                }
            }
        }
        if (decisions.isEmpty() && corrections.isEmpty() && findings.isEmpty()) return null
        val relevance = task?.let(::GitHubEvidenceRelevance)
        val finding = findings.values.maxByOrNull { record ->
            val summary = record["observations"] as JsonObject
            (relevance?.score(null, summary) ?: 0) * 4 + when {
                "resource_observations" in summary -> 3
                summary.keys.any { it in setOf("source_excerpts", "search_observations", "path_observations") } -> 2
                "check_counts" in summary -> 1
                else -> 0
            }
        }
        return buildJsonObject {
            put("schema", SCHEMA)
            put("scope", "Recorded task choices and rejected constraints; not write approval or current source verification. Apply answered choices without asking them again. Correct rejected arguments before dispatch.")
            if (decisions.isNotEmpty()) put("decisions", JsonArray(decisions.values.toList()))
            if (corrections.isNotEmpty()) put("corrections", JsonArray(corrections.values.toList()))
            finding?.let { put("finding", it) }
        }
    }

    /** Add current issue state before projection, sizing and delivery proof. A
     * compact summary is enough on small windows. Keep existing decisions intact. */
    fun issueControl(exchanges: List<AgentToolExchange>, task: String?, progress: JsonObject, allowance: Int): ReplayControl? {
        if (exchanges.none { it.results.isNotEmpty() }) return null
        val limit = minOf(2048, allowance / 8)
        val state = if (reservation(progress) <= limit) progress else JsonObject(progress - "next_by_issue")
        if (reservation(state) > limit) return null
        val original = snapshot(exchanges, task, includeFinding = true)
        val memory = JsonObject(original.orEmpty() + mapOf("schema" to JsonPrimitive(SCHEMA), "task_issue_progress" to state))
        if (reservation(memory) > allowance / 2) return null
        val annotations = project(exchanges, memory).flatMap { it.results }.flatMap { it.assistMetadata }.filter(::isRequiredAnnotation).distinct()
        return ReplayControl(memory, annotations)
    }

    fun reservation(memory: JsonObject?): Int = memory?.let { ((it.toString().encodeToByteArray().size.toLong() + 2) / 3 + 48).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() } ?: 0

    /** A single app-owned carrier survives eviction without rewriting any source body or call arguments. */
    fun project(exchanges: List<AgentToolExchange>, memory: JsonObject?): List<AgentToolExchange> {
        if (memory == null || exchanges.isEmpty()) return exchanges
        val lastResult = exchanges.indexOfLast { it.results.isNotEmpty() }
        require(lastResult >= 0) { "Mandatory task memory has no paired tool result." }
        return exchanges.mapIndexed { index, exchange ->
            exchange.copy(
                results = exchange.results.mapIndexed { resultIndex, result ->
                    val retained = result.assistMetadata.filterNot { it["schema"] == JsonPrimitive(SCHEMA) }
                    result.copy(assistMetadata = if (index == lastResult && resultIndex == exchange.results.lastIndex) retained + memory else retained)
                }
            )
        }
    }

    fun payload(result: AgentToolResult): JsonObject? = when (val content = result.retainedContent ?: result.content) {
        is ToolResultContent.Json -> content.value as? JsonObject
        is ToolResultContent.Text -> if (content.text.trimStart().startsWith('{')) runCatching { Json.parseToJsonElement(content.text) as? JsonObject }.getOrNull() else null
        is ToolResultContent.ResourceLinks -> null
    }
}
