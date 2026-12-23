package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.network.GitHubTransportCheckpoint
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A bounded tool-read wait, separate from provider generation and unknown-write recovery. */
internal object GitHubTransportWait {
    const val RETRY_SOURCE = "GITHUB_TOOL_TRANSPORT"
    const val MAX_WAKE_ATTEMPTS = 3
    private const val CALL_PREFIX = "transport-wake-"

    data class Plan(
        val binding: String,
        val call: ProviderEvent.ToolCall,
        val sourceReceiptId: String,
        val sourceReceiptDigest: String,
        val failureCode: String,
        val retryAtMillis: Long,
        val taskDeadlineMillis: Long?,
        val attempt: Int,
        val reasonCode: String? = null,
        val httpStatus: Int? = null,
        val roundsUsed: Int = 0
    )

    sealed interface Resume {
        data class Ready(val call: ProviderEvent.ToolCall) : Resume
        data class Waiting(val retryAtMillis: Long) : Resume
        data class Blocked(val reason: String) : Resume
        data object Consumed : Resume
    }

    fun plan(binding: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, now: Long, remainingTaskMillis: Long?, absoluteTaskDeadlineMillis: Long? = null): Plan? {
        if (!binding.matches(Regex("[a-f0-9]{64}")) || now <= 0 || remainingTaskMillis?.let { it <= 0 } == true || absoluteTaskDeadlineMillis?.let { it <= now } == true || unresolved(receipts)) return null
        for (entry in receipts.entries) {
            val receipt = entry.value
            if (receipt["binding"] != JsonPrimitive(binding) || !safeRead(receipt)) continue
            val call = readCall(receipt) ?: continue
            val matching = receipts.filterValues { sameOperation(receipt, it, call) }
            // Only the latest owned observation can schedule a new wait. A successful
            // matching read or a more recent rejection supersedes this failure. DAO
            // restore order is not causal when observations share a timestamp.
            if (matching.keys.any { it != entry.key && !follows(entry.key, it, matching) }) continue
            val successes = matching.filterValues { it["success"] == JsonPrimitive(true) }.keys
            val attempted = matching.count { (id, observed) ->
                observed.text("call_id").startsWith(CALL_PREFIX) && successes.none { follows(it, id, matching) }
            }
            if (attempted >= MAX_WAKE_ATTEMPTS) continue
            val tool = tools.singleOrNull { it.modelVisible && it.name == call.name } ?: continue
            if (ToolArgumentValidator.errors(call.arguments, tool.inputSchema).isNotEmpty()) continue
            // A lost connection usually lasts longer than a busy server. The scheduler also needs a network to wake.
            val lookupFailed = (receipt["execution"] as? JsonObject)?.text("github_transport_kind") == "DNS"
            val backoff = if (lookupFailed) 15_000L shl (2 * attempted) else 5_000L shl attempted
            val reported = retryAt(receipt)
            val retry = maxOf(now + backoff.coerceAtMost(Long.MAX_VALUE - now), reported ?: 0L)
            val deadline = listOfNotNull(absoluteTaskDeadlineMillis, retryDeadline(receipt), remainingTaskMillis?.let { now + it.coerceAtMost(Long.MAX_VALUE - now) }).minOrNull()
            if (retry <= now || deadline?.let { retry >= it } == true) continue
            val id = CALL_PREFIX + GitHubEvidenceBook.digest("$binding|${entry.key}").take(24) + "-${attempted + 1}"
            val execution = receipt["execution"] as? JsonObject
            val reason = execution?.text("reason_code")?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,95}")) }
            val status = execution.number("http_status")?.takeIf { it in 100..599 }?.toInt()
            return Plan(binding, call.copy(callId = id), entry.key, sourceDigest(receipt), receipt.text("error_code"), retry, deadline, attempted + 1, reason, status)
        }
        return null
    }

    fun checkpoint(plan: Plan, toolCheckpointBinding: String, toolJournalDigest: String, runId: String, ownershipFence: Long, outputContinuationAttempts: Int = 0): JsonObject {
        require(toolCheckpointBinding.isNotBlank() && toolCheckpointBinding.length <= 4096)
        require(toolJournalDigest.matches(Regex("[a-f0-9]{64}")) && runId.isNotBlank() && ownershipFence >= 0)
        require(plan.binding.matches(Regex("[a-f0-9]{64}")) && plan.sourceReceiptDigest.matches(Regex("[a-f0-9]{64}")))
        require(plan.attempt in 1..MAX_WAKE_ATTEMPTS && plan.retryAtMillis > 0 && plan.taskDeadlineMillis?.let { plan.retryAtMillis >= it } != true)
        require(plan.roundsUsed >= 0)
        require(outputContinuationAttempts in 0..2)
        return buildJsonObject {
            put("schema", GitHubTransportCheckpoint.SCHEMA)
            put("state", "WAITING_TOOL_TRANSPORT")
            put("binding", plan.binding)
            put("owner_run_id", runId)
            put("owner_fence", ownershipFence)
            put("resume_allowed", true)
            put("request_replay_allowed", false)
            put("requires_reconciliation", false)
            put("source_receipt_id", plan.sourceReceiptId)
            put("source_receipt_digest", plan.sourceReceiptDigest)
            put("failure_code", plan.failureCode)
            put(
                "failure_details",
                buildJsonObject {
                    put("failed_stage", "github_tool")
                    put("retry_source", RETRY_SOURCE)
                    put("retry_at_ms", plan.retryAtMillis)
                    put("request_replay_allowed", false)
                    put("retryable", true)
                    plan.reasonCode?.let { put("reason_code", it) }
                    plan.httpStatus?.let { put("http_status", it) }
                }
            )
            put("retry_not_before_ms", plan.retryAtMillis)
            plan.taskDeadlineMillis?.let { put("task_deadline_at_ms", it) }
            put("wake_attempt", plan.attempt)
            put("rounds_used", plan.roundsUsed)
            put("output_continuation_attempts", outputContinuationAttempts)
            put("tool_checkpoint_binding", toolCheckpointBinding)
            put("tool_journal_digest", toolJournalDigest)
            put(
                "call",
                buildJsonObject {
                    put("call_id", plan.call.callId)
                    put("tool", plan.call.name)
                    put("arguments", plan.call.arguments)
                }
            )
        }
    }

    fun reference(checkpoint: JsonObject): GitHubTransportCheckpoint = GitHubTransportCheckpoint(
        checkpoint.text("binding"),
        GitHubEvidenceBook.digest(checkpoint.toString()),
        checkpoint.number("task_deadline_at_ms")
    )

    /** Missing or malformed counters cannot replenish the accepted task's output requests. */
    fun continuationAttempts(checkpoint: JsonObject): Int {
        val count = (checkpoint["output_continuation_attempts"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        require(count != null && count in 0..2) { "Transport output continuation allowance is unavailable." }
        return count
    }

    /** Called after the durable owner is claimed and authority/journal identity are revalidated. */
    fun resume(checkpoint: JsonObject, binding: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, now: Long): Resume {
        fun blocked(reason: String) = Resume.Blocked(reason)
        if (checkpoint["schema"] != JsonPrimitive(GitHubTransportCheckpoint.SCHEMA) || checkpoint["binding"] != JsonPrimitive(binding) || checkpoint["state"] != JsonPrimitive("WAITING_TOOL_TRANSPORT") || checkpoint["resume_allowed"] != JsonPrimitive(true)) return blocked("TRANSPORT_WAIT_CHECKPOINT_CHANGED")
        if ("task_deadline_at_ms" in checkpoint && checkpoint.number("task_deadline_at_ms")?.let { now < it } != true) return blocked("TASK_DEADLINE")
        if (checkpoint.number("rounds_used") !in 0..Int.MAX_VALUE.toLong()) return blocked("TRANSPORT_ROUND_ALLOWANCE_UNAVAILABLE")
        if (runCatching { continuationAttempts(checkpoint) }.isFailure) return blocked("TRANSPORT_OUTPUT_ALLOWANCE_UNAVAILABLE")
        if (unresolved(receipts)) return blocked("RECONCILE_REMOTE_OUTCOME")
        val source = receipts[checkpoint.text("source_receipt_id")] ?: return blocked("TRANSPORT_RECEIPT_UNAVAILABLE")
        if (sourceDigest(source) != checkpoint.text("source_receipt_digest") || source["binding"] != JsonPrimitive(binding) || !safeRead(source)) return blocked("TRANSPORT_RECEIPT_CHANGED")
        if (retryDeadline(source)?.let { now >= it } == true) return blocked("TASK_DEADLINE")
        val row = checkpoint["call"] as? JsonObject ?: return blocked("TRANSPORT_CALL_UNAVAILABLE")
        val args = row["arguments"] as? JsonObject ?: return blocked("TRANSPORT_CALL_UNAVAILABLE")
        val call = ProviderEvent.ToolCall(row.text("call_id"), row.text("tool"), args)
        val original = readCall(source) ?: return blocked("TRANSPORT_CALL_UNAVAILABLE")
        val attempt = (checkpoint["wake_attempt"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        if (attempt !in 1..MAX_WAKE_ATTEMPTS || !call.callId.startsWith(CALL_PREFIX) || call.name != original.name || call.arguments != original.arguments) return blocked("TRANSPORT_CALL_CHANGED")
        if (receipts.values.any { it.text("call_id") == call.callId && sameOperation(source, it, call) }) return Resume.Consumed
        // A different owned read may settle this operation while the durable wake
        // waits. Retire the stale wake only with causal proof; collection order is
        // not retained by the DAO. Ambiguous legacy history cannot authorize replay.
        val sourceId = checkpoint.text("source_receipt_id")
        val matching = receipts.filterValues { sameOperation(source, it, call) }
        if (matching.keys.any { follows(it, sourceId, matching) }) return Resume.Consumed
        if (matching.keys.any { it != sourceId && !follows(sourceId, it, matching) }) return blocked("TRANSPORT_OBSERVATION_ORDER_UNAVAILABLE")
        val tool = tools.singleOrNull { it.name == call.name && it.modelVisible } ?: return blocked("TRANSPORT_TOOL_UNAVAILABLE")
        if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty()) return blocked("TRANSPORT_TOOL_SCHEMA_CHANGED")
        val retry = checkpoint.number("retry_not_before_ms") ?: return blocked("TRANSPORT_DEADLINE_UNAVAILABLE")
        if (now < retry) return Resume.Waiting(retry)
        return Resume.Ready(call)
    }

    /** An early wake reuses its original deadline and call identity without a new retry allowance. */
    fun restoredPlan(checkpoint: JsonObject, binding: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, now: Long): Plan? {
        val state = resume(checkpoint, binding, tools, receipts, now)
        if (state !is Resume.Ready && state !is Resume.Waiting) return null
        val row = checkpoint["call"] as JsonObject
        val details = checkpoint["failure_details"] as? JsonObject
        return Plan(
            binding,
            ProviderEvent.ToolCall(row.text("call_id"), row.text("tool"), row["arguments"] as JsonObject),
            checkpoint.text("source_receipt_id"),
            checkpoint.text("source_receipt_digest"),
            checkpoint.text("failure_code"),
            requireNotNull(checkpoint.number("retry_not_before_ms")),
            checkpoint.number("task_deadline_at_ms"),
            requireNotNull(checkpoint.number("wake_attempt")).toInt(),
            details?.text("reason_code")?.takeIf { it.isNotBlank() },
            details.number("http_status")?.toInt(),
            requireNotNull(checkpoint.number("rounds_used")).toInt()
        )
    }

    private fun unresolved(receipts: Map<String, JsonObject>): Boolean {
        val reconciled = GitHubExecutionLedger.reconciledReceiptIds(receipts)
        return receipts.any { (id, receipt) ->
            if (id in reconciled || receipt["trusted"] != JsonPrimitive(true)) return@any false
            val execution = receipt["execution"] as? JsonObject
            GitHubExecutionLedger.receiptState(receipt) in setOf(GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME, GitHubExecutionLedger.ReceiptState.DISPATCHED) ||
                receipt["requires_reconciliation"] == JsonPrimitive(true) ||
                execution?.get("requires_reconciliation") == JsonPrimitive(true) ||
                (execution.number("unknown_mutations") ?: 0) > 0 ||
                execution?.get("index_outcome_unknown") == JsonPrimitive(true) ||
                execution?.get("current_index_outcome_unknown") == JsonPrimitive(true) ||
                execution?.text("phase") in setOf("UNKNOWN_OUTCOME", "OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "DISPATCHED")
        }
    }

    private fun safeRead(receipt: JsonObject): Boolean {
        if (receipt["trusted"] != JsonPrimitive(true) || receipt["verification_eligible"] == JsonPrimitive(false) || receipt["success"] != JsonPrimitive(false) || receipt["remote_mutation"] == JsonPrimitive(true)) return false
        val call = readCall(receipt) ?: return false
        if (!GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments) || GitHubAuthorizationBoundary.isBranchSelection(call.name, call.arguments) || "view_cursor" in call.arguments) return false
        if (GitHubTransportRecovery.retryable(receipt)) return true
        val execution = receipt["execution"] as? JsonObject ?: return false
        return call.name.substringBefore("__") == "repository_graph" &&
            execution["schema"] == JsonPrimitive("gptmobile.repository-graph.v1") &&
            execution["retryable"] == JsonPrimitive(true) &&
            execution["replay_safe"] == JsonPrimitive(true) &&
            execution["request_replay_allowed"] == JsonPrimitive(true) &&
            execution["mutation_state"] == JsonPrimitive("NOT_APPLICABLE_READ_ONLY") &&
            execution["requires_reconciliation"] == JsonPrimitive(false) &&
            execution["index_outcome_unknown"] == JsonPrimitive(false) &&
            execution["current_index_outcome_unknown"] == JsonPrimitive(false) &&
            call.arguments.text("map_source") in setOf("phone", "gateway")
    }

    private fun readCall(receipt: JsonObject): ProviderEvent.ToolCall? {
        val name = receipt.text("tool").takeIf { it.isNotBlank() } ?: return null
        val arguments = receipt["arguments"] as? JsonObject ?: return null
        if (name.substringBefore("__") != "repository_graph") return ProviderEvent.ToolCall(receipt.text("call_id"), name, arguments)
        val result = GitHubInventoryObservation.planningRoot(receipt)
        val recovery = result?.get("recovery_call") as? JsonObject ?: return null
        val pinned = recovery["arguments"] as? JsonObject ?: return null
        if (recovery.text("tool") != name || recovery.text("source_call_id") != receipt.text("call_id") || JsonObject(pinned - "map_source") != JsonObject(arguments - "map_source")) return null
        return ProviderEvent.ToolCall(receipt.text("call_id"), name, pinned)
    }

    private fun sameOperation(source: JsonObject, other: JsonObject, call: ProviderEvent.ToolCall): Boolean =
        other["trusted"] == JsonPrimitive(true) &&
            other["verification_eligible"] != JsonPrimitive(false) &&
            other["binding"] == source["binding"] &&
            other["repository"] == source["repository"] &&
            other["branch"] == source["branch"] &&
            (GitHubActionIdentity.matches(call.name, call.arguments, other) || other.text("tool") == call.name && other["arguments"] == call.arguments || readCall(other)?.let { it.name == call.name && it.arguments == call.arguments } == true)

    /** Native attempt links survive equal timestamps, null failure times and reordered restore. */
    private fun follows(laterId: String, earlierId: String, matching: Map<String, JsonObject>): Boolean {
        if (laterId == earlierId) return false
        fun linked(descendant: String, ancestor: String): Boolean {
            val pending = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            pending.add(descendant)
            while (pending.isNotEmpty()) {
                val id = pending.removeLast()
                if (!visited.add(id)) continue
                val previous = matching[id]?.get("previous_attempt_ids") as? JsonArray ?: continue
                for (value in previous) {
                    val predecessor = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    if (predecessor !in matching) continue
                    if (predecessor == ancestor) return true
                    if (predecessor !in visited) pending.add(predecessor)
                }
            }
            return false
        }
        val forward = linked(laterId, earlierId)
        val reverse = linked(earlierId, laterId)
        // Contradictory/cyclic lineage is not proof, even if wall-clock time differs.
        if (forward || reverse) return forward && !reverse
        val later = matching[laterId].number("observed_at_ms")?.takeIf { it > 0 } ?: return false
        val earlier = matching[earlierId].number("observed_at_ms")?.takeIf { it > 0 } ?: return false
        return later > earlier
    }

    private fun retryAt(receipt: JsonObject): Long? {
        val execution = receipt["execution"] as? JsonObject
        return listOf(execution.number("retry_not_before_ms"), execution.number("retry_at_ms"), GitHubTransportRecovery.retryAt(receipt)).filterNotNull().filter { it > 0 }.maxOrNull()
    }

    private fun retryDeadline(receipt: JsonObject): Long? {
        val allowance = (receipt["execution"] as? JsonObject)?.get("retry_allowance") ?: return null
        // A malformed present allowance cannot be treated like a legacy receipt
        // with no durable operation deadline.
        return (allowance as? JsonObject).number("deadline_ms")?.takeIf { it > 0 } ?: 0
    }

    /** Restore revalidates catalog projections; the immutable invocation and result stay fixed. */
    private fun sourceDigest(receipt: JsonObject): String {
        val identity = receipt.filterKeys {
            it in setOf(
                "schema", "receipt_id", "binding", "call_id", "original_invocation_fingerprint", "tool", "api_version", "tool_schema_sha256",
                "source_run_id", "repository", "repository_role", "branch", "workspace_branch", "resource_branch", "resource_sha",
                "arguments", "action_identity_sha256", "epoch", "source_head_sha", "head_observation", "trusted", "success", "dispatched",
                "shared_result", "evidence_origin", "remote_mutation", "error_code", "execution", "result_sha256", "source_result_sha256"
            )
        }.toMutableMap()
        if (listOf("source_result_sha256", "result_sha256").none { receipt.text(it).matches(Regex("[a-f0-9]{64}")) }) {
            receipt["result"]?.let { identity["result"] = it }
        }
        // Graph recovery pins the original source even if the ordinary display used auto selection.
        readCall(receipt)?.let { identity["recovery_arguments"] = it.arguments }
        fun ordered(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.toSortedMap().mapValues { ordered(it.value) })
            is JsonArray -> JsonArray(value.map(::ordered))
            else -> value
        }
        return GitHubEvidenceBook.digest(ordered(JsonObject(identity)).toString())
    }

    private fun JsonObject?.text(key: String) = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun JsonObject?.number(key: String) = (this?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
}
