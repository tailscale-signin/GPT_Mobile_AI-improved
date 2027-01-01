package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** This flag comes from the local planner. Provider call IDs and JSON cannot opt in. */
internal class SharedGitHubDiscovery private constructor(private val call: ProviderEvent.ToolCall?) : AbstractCoroutineContextElement(Key) {
    fun matches(name: String, id: String, args: JsonObject) = call != null && call.name == name && call.callId == id && call.arguments == args

    companion object Key : CoroutineContext.Key<SharedGitHubDiscovery> {
        private val independent = SharedGitHubDiscovery(null)

        fun from(call: ProviderEvent.ToolCall): SharedGitHubDiscovery =
            if (call.localReadReason in setOf("INITIAL_PR_OBSERVATION", "INITIAL_STATUS_OBSERVATION")) SharedGitHubDiscovery(call) else independent
    }
}

/** Share only the native read, inside each profile's authorization, presentation and accounting boundaries. */
internal class SharedGitHubRead(
    private val broker: SharedToolCallBroker,
    private val scope: String,
    private val identity: String,
    private val name: String,
    private val repository: String,
    private val authorized: suspend (JsonObject) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis
) : AbstractCoroutineContextElement(Key) {
    suspend fun read(
        modelName: String,
        callId: String,
        arguments: JsonObject,
        native: JsonObject,
        execute: suspend () -> AgentToolResult
    ): AgentToolResult {
        val context = currentCoroutineContext()
        val initial = context[SharedGitHubDiscovery]?.matches(modelName, callId, arguments) == true
        if (modelName != name || !eligible(arguments, native, initial)) return execute()
        if (!authorized(arguments)) throw SecurityException("Tool permission changed")
        val allowance = context[ToolOutputAllowance]?.let { "${it.bytes}/${it.remainingToolBytes}/${it.githubFirstPageBytes}" }
        val result = broker.executeShared(scope, "$identity:output=$allowance", callId, arguments, inFlightOnly = true) {
            val started = clock()
            val observed = execute()
            val receipt = observed.executionReceipt
            if (observed.callId == callId &&
                !observed.sharedResult &&
                observed.dispatched &&
                receipt != null &&
                !observed.isError &&
                observed.errorCode == null &&
                !observed.outputBudgetExhausted &&
                !observed.toolCallBudgetExhausted &&
                !observed.combinedWorkBudgetExhausted &&
                observed.personalData.isEmpty() &&
                observed.media.isEmpty() &&
                live(receipt) &&
                structured(observed.content)
            ) {
                observed.copy(
                    executionReceipt = JsonObject(
                        receipt + buildJsonObject {
                            put("source_observation_call_id", callId)
                            put("source_observation_invocation_id", receipt.getValue("invocation_id"))
                            // Start time is a conservative lower bound, never the follower's delivery time.
                            put("source_observed_at_ms", started)
                        }
                    )
                )
            } else {
                observed
            }
        }
        if (!authorized(arguments)) throw SecurityException("Tool permission changed")
        if (!result.sharedResult) return result
        val source = result.executionReceipt
        val at = (source?.get("source_observed_at_ms") as? JsonPrimitive)?.longOrNull ?: 0L
        if (source == null ||
            !live(source) ||
            source["source_observation_invocation_id"] != source["invocation_id"] ||
            (source["source_observation_call_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrBlank() ||
            at <= 0L ||
            clock() - at !in 0L..120_000L
        ) {
            // The first access check decides whether this profile may start, and it names the reason when it may not.
            if (GitHubOperationTool.operationName(name) == "github_context") return execute()
            // No hidden second request for a rejected or incomplete read. The caller's
            // normal recovery policy can plan another attempt with its own allowance.
            return AgentToolResult(
                callId,
                ToolResultContent.Text("No current shared GitHub observation is available. This profile sent no additional request."),
                true,
                sharedResult = true,
                errorCode = "GITHUB_SHARED_READ_UNAVAILABLE",
                dispatched = false
            )
        }
        return AgentToolResult(
            callId,
            result.content,
            false,
            retainedContent = result.retainedContent,
            sharedResult = true,
            statisticsProducerId = result.statisticsProducerId,
            dispatched = false,
            executionReceipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("invocation_id", UUID.randomUUID().toString())
                put("phase", "LOCAL_OR_REPLAYED")
                put("read_source", "RETAINED")
                put("observation_origin", "SHARED_IN_FLIGHT")
                put("source_observation_call_id", source.getValue("source_observation_call_id"))
                put("source_observation_invocation_id", source.getValue("source_observation_invocation_id"))
                put("source_observation_read_requests", source.getValue("read_requests"))
                put("source_observation_read_response_observations", source.getValue("read_response_observations"))
                put("source_observed_at_ms", at)
                put("live_read_requested", arguments["verify_live"] == JsonPrimitive(true))
                put("live_read_performed", false)
                put("live_read_status", "NOT_PERFORMED")
                put("read_requests", 0)
                put("read_response_observations", 0)
                put("cached_read_observations", 1)
                put("requires_reconciliation", false)
                mutationCounters.forEach { put(it, 0) }
            }
        )
    }

    private fun eligible(args: JsonObject, native: JsonObject, initial: Boolean): Boolean {
        if (args.keys.any { it in excluded } ||
            !GitHubAuthorizationBoundary.isReplayableRead(name, args) ||
            native != GitHubOperationTool.nativeArguments(name, JsonObject(args - "response_detail"))
        ) {
            return false
        }
        if ("owner" in args || "repo" in args) {
            val owner = (args["owner"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
            val repo = (args["repo"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
            if (!repository.equals("$owner/$repo", true)) return false
        }
        return when (GitHubOperationTool.operationName(name)) {
            "github_read", "github_search" ->
                args["verify_live"] == null &&
                    GitHubOperationTool.immutableRead(name, args) &&
                    args["page"] in setOf(null, JsonPrimitive(1))
            "github_context" ->
                initial &&
                    args.keys == statusKeys &&
                    args["action"] == JsonPrimitive("status") &&
                    args["verify_live"] == JsonPrimitive(true)
            "github_pr" -> {
                if (!initial || args["verify_live"] != JsonPrimitive(true)) return false
                when (args["action"]) {
                    JsonPrimitive("list") ->
                        args.keys == listKeys &&
                            args["state"] == JsonPrimitive("open") &&
                            args["page"] == JsonPrimitive(1) &&
                            args["per_page"] == JsonPrimitive(100)
                    JsonPrimitive("context") ->
                        args.keys == contextKeys &&
                            ((args["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0) > 0 &&
                            args["include_files"] == JsonPrimitive(false) &&
                            args["include_checks"] == JsonPrimitive(false)
                    else -> false
                }
            }
            else -> false
        }
    }

    // The native client can return either a JSON value or the serialized JSON text
    // that GitHubOperationTool will project independently for each profile.
    private fun structured(content: ToolResultContent): Boolean = when (content) {
        is ToolResultContent.Json -> content.value is JsonObject
        is ToolResultContent.Text -> try {
            Json.parseToJsonElement(content.text) is JsonObject
        } catch (_: IllegalArgumentException) {
            false
        }
        else -> false
    }

    private fun live(receipt: JsonObject): Boolean =
        receipt["schema"] == JsonPrimitive("github.dispatch.v1") &&
            (receipt["invocation_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() == true &&
            receipt["read_source"] == JsonPrimitive("LIVE") &&
            receipt["phase"] == JsonPrimitive("OBSERVED") &&
            receipt["parent_result_successful"] == JsonPrimitive(true) &&
            receipt["live_read_performed"] == JsonPrimitive(true) &&
            ((receipt["read_requests"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: 0) > 0 &&
            receipt["read_response_observations"] == receipt["read_requests"] &&
            receipt["unobserved_read_requests"] == JsonPrimitive(0) &&
            receipt["read_http_failures"] == JsonPrimitive(0) &&
            receipt["observation_mismatches"] == JsonPrimitive(0) &&
            receipt["requires_reconciliation"] == JsonPrimitive(false) &&
            mutationCounters.all { receipt[it] == JsonPrimitive(0) }

    companion object Key : CoroutineContext.Key<SharedGitHubRead> {
        private val excluded = setOf("view_cursor", "view_query", "after", "evidence_id", "search_id", "index_cursor", "fresh", "no_cache")
        private val statusKeys = setOf("owner", "repo", "action", "ref", "verify_live")
        private val listKeys = setOf("owner", "repo", "action", "state", "page", "per_page", "verify_live")
        private val contextKeys = setOf("owner", "repo", "action", "pull_number", "include_files", "include_checks", "verify_live")
        private val mutationCounters = listOf("mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations")

        fun follower(result: AgentToolResult) = result.sharedResult &&
            !result.dispatched &&
            result.executionReceipt?.get("observation_origin") == JsonPrimitive("SHARED_IN_FLIGHT")
    }
}
