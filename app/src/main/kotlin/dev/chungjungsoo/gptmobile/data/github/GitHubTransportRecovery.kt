package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Transport recovery uses the exact retained operation and never renews its authorization. */
internal object GitHubTransportRecovery {
    const val MAX_WAIT_MILLIS = 30_000L
    val codes = setOf(
        "GITHUB_CIRCUIT_OPEN", "GITHUB_TRANSIENT_NETWORK", "GITHUB_TRANSIENT_SERVER",
        "READ_DEADLINE", "READ_FAILED", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED",
        "CONNECTION_ABORTED", "TRANSPORT_EOF", "SERVICE_UNAVAILABLE", "DNS_FAILED", "DNS_RECOVERY",
        "CONNECTION_FAILED", "STREAM_INTERRUPTED", "TIMEOUT", "UNAVAILABLE", "PROVIDER_UNAVAILABLE"
    )

    fun waitBlocker(waitMillis: Long, alreadyWaited: Boolean, remainingTaskMillis: Long?): String? = when {
        alreadyWaited -> "WAIT_ALREADY_USED"
        waitMillis > MAX_WAIT_MILLIS -> "WAIT_LIMIT"
        remainingTaskMillis != null && remainingTaskMillis <= waitMillis -> "TASK_DEADLINE"
        else -> null
    }

    fun provenNoMutation(receipt: JsonObject): Boolean {
        if (receipt["trusted"] != JsonPrimitive(true) ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt["success"] != JsonPrimitive(false)
        ) {
            return false
        }
        val execution = receipt["execution"] as? JsonObject ?: return false
        return execution["schema"] == JsonPrimitive("github.dispatch.v1") &&
            execution.text("phase") in setOf("PREFLIGHT_REJECTED", "READ_FAILED") &&
            execution["requires_reconciliation"] == JsonPrimitive(false) &&
            listOf("mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations")
                .all { execution[it] == JsonPrimitive(0) }
    }

    /**
     * An exhausted remote read remains an unresolved obligation, not a successful
     * observation and not an executable candidate. Only current trusted receipts
     * can suppress an exact operation; a different page/action retains its own
     * allowance. Saved local views are independent of physical HTTP retries.
     */
    fun exhaustedRead(receipts: Collection<JsonObject>, name: String, arguments: JsonObject): Boolean {
        if ("view_cursor" in arguments ||
            !GitHubAuthorizationBoundary.isReplayableRead(name, arguments) ||
            GitHubAuthorizationBoundary.isBranchSelection(name, arguments)
        ) {
            return false
        }
        val latest = receipts.lastOrNull { receipt ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                (
                    receipt.text("tool") == name &&
                        receipt["arguments"] == arguments ||
                        GitHubActionIdentity.matches(name, arguments, receipt)
                    )
        } ?: return false
        if (latest["success"] != JsonPrimitive(false)) return false
        if (latest.text("error_code") == "RETRY_ALLOWANCE_EXHAUSTED") return true
        if (!provenNoMutation(latest)) return false
        val allowance = (latest["execution"] as? JsonObject)?.get("retry_allowance") as? JsonObject ?: return false
        return allowance["schema"] == JsonPrimitive("github.retry-allowance.v1") &&
            (allowance["retries_remaining"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull == 0
    }

    fun retryable(receipt: JsonObject): Boolean {
        if (!provenNoMutation(receipt)) return false
        val allowance = (receipt["execution"] as? JsonObject)?.get("retry_allowance") as? JsonObject
        if (allowance != null && ((allowance["retries_remaining"] as? JsonPrimitive)?.intOrNull ?: 0) <= 0) return false
        return receipt.text("error_code") in codes ||
            receipt.text("error_code") == "GITHUB_OPERATION_FAILED" &&
            (receipt["result"] as? JsonObject)?.text("data").orEmpty().let {
                it.startsWith("GitHub operation ") && it.contains(" failed: GITHUB_CIRCUIT_OPEN:")
            }
    }

    fun retryAt(receipt: JsonObject): Long? {
        if (!retryable(receipt)) return null
        return ((receipt["execution"] as? JsonObject)?.get("retry_not_before_ms") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
    }

    /** Receipts belong to the current authorized task. The live circuit still gates every HTTP route. */
    fun retryNotBefore(receipts: Collection<JsonObject>, call: ProviderEvent.ToolCall): Long? {
        if ("view_cursor" in call.arguments || call.name == GitHubAuthorizedCatalog.TOOL) return null
        val last = receipts.lastOrNull {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                GitHubActionIdentity.matches(call.name, call.arguments, it)
        } ?: return null
        return retryAt(last)
    }

    fun nextRead(tools: List<AgentToolDefinition>, receipts: List<JsonObject>, readyAtMillis: Long? = null): ProviderEvent.ToolCall? {
        for ((index, receipt) in receipts.withIndex()) {
            if (!retryable(receipt) || receipt["remote_mutation"] == JsonPrimitive(true)) continue
            if (readyAtMillis != null && (retryAt(receipt) ?: 0L) > readyAtMillis) continue
            val arguments = receipt["arguments"] as? JsonObject ?: continue
            val name = receipt.text("tool")
            if (!GitHubAuthorizationBoundary.isReplayableRead(name, arguments) ||
                GitHubAuthorizationBoundary.isBranchSelection(name, arguments) ||
                name.substringBefore("__") == "repository_graph" ||
                "view_cursor" in arguments
            ) {
                continue
            }
            val tool = tools.singleOrNull { it.name == name && it.modelVisible } ?: continue
            if (ToolArgumentValidator.errors(arguments, tool.inputSchema).isNotEmpty()) continue
            val superseded = receipts.withIndex().any { (otherIndex, other) ->
                otherIndex != index &&
                    // An untrusted or non-verifying projection cannot retire the exact
                    // authorized failed read. Only an eligible receipt in this task can.
                    other["trusted"] == JsonPrimitive(true) &&
                    other["verification_eligible"] != JsonPrimitive(false) &&
                    (otherIndex > index || other.text("call_id").startsWith("transport-read-")) &&
                    other["binding"] == receipt["binding"] &&
                    other["repository"] == receipt["repository"] &&
                    other["branch"] == receipt["branch"] &&
                    GitHubActionIdentity.matches(name, arguments, other)
            }
            if (receipt.text("call_id").startsWith("transport-read-") || superseded) continue
            val id = receipt.text("receipt_id").takeIf { it.isNotBlank() } ?: continue
            return ProviderEvent.ToolCall("transport-read-" + GitHubEvidenceBook.digest(id).take(24), tool.name, arguments)
        }
        return null
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
}
