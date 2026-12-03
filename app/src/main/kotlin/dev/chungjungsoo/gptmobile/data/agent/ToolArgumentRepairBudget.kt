package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant
import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One initial rejection and one correction per unchanged constraint in the accepted task. */
internal class ToolArgumentRepairBudget {
    private val failures = linkedMapOf<String, Int>()
    private val maxConstraints = 128

    @Synchronized
    fun snapshot(): List<JsonObject> = failures.map { (signature, attempt) ->
        buildJsonObject {
            put("argument_repair_signature_hash", signature)
            put("argument_repair_attempt", attempt)
        }
    }

    /** Receipts are restored only after the caller validates the durable task/recovery scope. */
    @Synchronized
    fun restore(receipts: Iterable<JsonObject>) {
        for (receipt in receipts) {
            val signature = (receipt["argument_repair_signature_hash"] as? JsonPrimitive)?.contentOrNull ?: continue
            val attempt = (receipt["argument_repair_attempt"] as? JsonPrimitive)?.intOrNull ?: continue
            if (!signature.matches(Regex("[a-f0-9]{64}")) || attempt !in 1..2) continue
            if (failures.size < maxConstraints || signature in failures) failures[signature] = maxOf(failures[signature] ?: 0, attempt)
        }
    }

    @Synchronized
    fun rejection(callId: String, definition: AgentToolDefinition, arguments: JsonObject, errors: List<String>, readRules: Set<dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.ReadRule> = emptySet(), ciRejections: Set<dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.CiRejection> = emptySet(), searchValidationOwner: GitHubSearchValidationEvidence.Owner? = null, catalog: ProgressiveToolCatalog? = null): AgentToolResult {
        require(errors.isNotEmpty())
        val identity = buildJsonObject {
            put("schema", "tool.argument-repair.v1")
            put("tool", definition.name)
            put("contract", ToolContractFingerprint.schema(definition.inputSchema))
            put("validator_source", dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.VALIDATOR_SOURCE_DIGEST)
            arguments["action"]?.let { put("action", it) }
            if (catalog != null && arguments["names"] is JsonArray) put("names", arguments.getValue("names"))
            put("constraints", JsonArray(errors.sorted().map(::JsonPrimitive)))
        }
        val signature = MessageDigest.getInstance("SHA-256").digest(identity.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val previous = failures[signature]
        // Never grant an untracked correction opportunity when the durable ledger is full.
        val capacityReached = previous == null && failures.size >= maxConstraints
        val attempt = if (capacityReached) 2 else ((previous ?: 0) + 1).coerceAtMost(2)
        if (!capacityReached) failures[signature] = attempt
        val rejected = ToolArgumentValidator.rejection(callId, definition.name, arguments, definition.inputSchema, errors, readRules, ciRejections, searchValidationOwner, catalog)
        val exhausted = attempt >= 2
        val payload = (rejected.content as ToolResultContent.Json).value as JsonObject
        val correctionPending = !exhausted && DiscoveryArgumentProgress.hasCorrection(payload)
        // Bind the exact validator-issued local recipe without putting its raw
        // query or selector text in the durable execution receipt.
        val localRecipe = if (correctionPending && definition.name == ProgressiveToolCatalog.NAME) {
            (payload["correction_call"] as? JsonObject)?.takeIf { recipe ->
                recipe["tool"] == JsonPrimitive(ProgressiveToolCatalog.NAME) &&
                    (recipe["arguments"] as? JsonObject)?.get("catalog_only") == JsonPrimitive(true)
            }
        } else {
            null
        }
        // A fresh, explicitly selected read is not another repair allowance.
        // Retain only self-validated, bounded read recipes that preserve the
        // supplied run or source window. They cannot reopen automatic repair.
        val independentRead = if (exhausted) independentReadRecipe(definition, arguments, payload) else null
        val content = if (exhausted) {
            ToolResultContent.Json(
                JsonObject(
                    (payload - "correction_calls" - "correction_call") + buildJsonObject {
                        put("corrected_proposal_limit", 0)
                        independentRead?.let {
                            put("correction_call", it)
                            put("independent_read_available", true)
                        }
                        put("reason", if (capacityReached) "ARGUMENT_REPAIR_LEDGER_FULL" else "ARGUMENT_REPAIR_EXHAUSTED")
                        put(
                            "message",
                            if (capacityReached) {
                                "The bounded argument repair ledger is full. No action was dispatched and no new correction allowance was issued. Valid proposals and other authorized operations remain available."
                            } else {
                                "Repeated proposals still violate the same declared constraints. No action was dispatched. Finish from retained evidence if this is the only remaining work; valid corrected arguments and other authorized operations remain available." +
                                    if (independentRead != null) " The displayed read is an independent fresh proposal, subject to ordinary authorization and call limits; automatic repair remains exhausted." else ""
                            }
                        )
                    }
                )
            )
        } else {
            rejected.content
        }
        return rejected.copy(
            content = content,
            sharedResult = !capacityReached && attempt > 1,
            executionReceipt = JsonObject(
                rejected.executionReceipt.orEmpty() + buildJsonObject {
                    put("argument_repair_signature_hash", signature)
                    put("argument_repair_attempt", attempt)
                    put("argument_repair_exhausted", exhausted)
                    put("argument_repair_ledger_full", capacityReached)
                    put("argument_repair_pending", correctionPending)
                    // Only the first transition to exhaustion may keep the next
                    // provider round open. Restored/repeated exhausted constraints
                    // cannot mint another handoff or reset the repair ledger.
                    if (independentRead != null && previous == 1) {
                        put("argument_repair_independent_handoff", true)
                        put("argument_repair_independent_recipe_sha256", ScopedToolGrant.canonicalHash(independentRead))
                    }
                    localRecipe?.let { put("argument_repair_local_recipe_sha256", ScopedToolGrant.canonicalHash(it)) }
                }
            )
        )
    }

    private fun independentReadRecipe(definition: AgentToolDefinition, original: JsonObject, payload: JsonObject): JsonObject? {
        val operation = definition.name.githubOperationFamily()
        val expected = when (operation) {
            "github_ci" -> ToolArgumentValidator.jobsReadWithoutCursor(definition.name, original)
            "github_read" -> ToolArgumentValidator.boundedReadCorrection(operation, original)
            else -> null
        } ?: return null
        val recipe = payload["correction_call"] as? JsonObject ?: return null
        if (recipe["tool"] != JsonPrimitive(definition.name) || recipe["arguments"] != expected) return null
        if (ToolArgumentValidator.errors(expected, definition.inputSchema).isNotEmpty() ||
            GitHubOperationArguments.errors(operation, expected).isNotEmpty() ||
            !GitHubAuthorizationBoundary.isReplayableRead(definition.name, expected)
        ) {
            return null
        }
        return recipe
    }
}

/**
 * A rejected proposal is not an observed inventory lookup. Preserve a fresh
 * validator-issued correction opportunity without granting an execution or
 * resetting the existing per-constraint, observed-call or model-round limits.
 */
internal object DiscoveryArgumentProgress {
    fun hasCorrection(payload: JsonObject): Boolean =
        payload["state"] == JsonPrimitive("PRECHECK_REJECTED") &&
            ((payload["corrected_proposal_limit"] as? JsonPrimitive)?.intOrNull ?: 0) > 0 &&
            (payload["correction_call"] is JsonObject || (payload["correction_calls"] as? JsonArray)?.isNotEmpty() == true)

    fun pending(result: AgentToolResult): Boolean {
        if (!result.isError ||
            result.dispatched ||
            result.errorCode != "INVALID_ARGUMENTS" ||
            result.executionReceipt?.get("argument_repair_exhausted") == JsonPrimitive(true)
        ) {
            return false
        }
        if (result.executionReceipt?.get("argument_repair_pending") == JsonPrimitive(true)) return true
        val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        return hasCorrection(payload)
    }

    private fun inventoryAdvanced(result: AgentToolResult): Boolean {
        if (result.isError || result.dispatched || result.sharedResult) return false
        val receipt = result.executionReceipt ?: return false
        val count = (receipt["inventory_new_entries"] as? JsonPrimitive)?.intOrNull ?: return false
        val version = (receipt["inventory_version"] as? JsonPrimitive)?.contentOrNull ?: return false
        val offset = (receipt["inventory_offset"] as? JsonPrimitive)?.intOrNull ?: return false
        return receipt["inventory_page_advanced"] == JsonPrimitive(true) &&
            count in 1..256 &&
            version.matches(Regex("[a-f0-9]{64}")) &&
            offset >= 0
    }

    private fun inventoryRestartPending(result: AgentToolResult): Boolean {
        if (!result.isError ||
            result.dispatched ||
            result.sharedResult ||
            result.errorCode != "STALE_INVENTORY" ||
            result.inventoryPaginationEvidence == null
        ) {
            return false
        }
        val receipt = result.executionReceipt ?: return false
        val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        val recipe = payload["correction_call"] as? JsonObject ?: return false
        return receipt["catalog_pagination_invalidated"] == JsonPrimitive(true) &&
            receipt["requires_argument_correction"] == JsonPrimitive(true) &&
            payload["schema"] == JsonPrimitive("tools.inventory-restart.v1") &&
            payload["restart_offered"] == JsonPrimitive(true) &&
            recipe["tool"] == JsonPrimitive(ProgressiveToolCatalog.NAME) &&
            recipe["arguments"] == JsonObject(emptyMap())
    }

    /** Host-issued, one-shot guidance, not a new repair allowance or execution grant. */
    fun independentReadHandoff(result: AgentToolResult): Boolean =
        result.isError &&
            !result.dispatched &&
            result.errorCode == "INVALID_ARGUMENTS" &&
            result.executionReceipt?.get("argument_repair_exhausted") == JsonPrimitive(true) &&
            result.executionReceipt?.get("argument_repair_pending") == JsonPrimitive(false) &&
            result.executionReceipt?.get("argument_repair_independent_handoff") == JsonPrimitive(true)

    fun stalled(result: AgentToolResult): Boolean {
        // Listing new authorized entries is catalog coverage, not source evidence.
        // It must not be confused with the unchanged advertised schema window.
        if (pending(result) || inventoryAdvanced(result) || inventoryRestartPending(result)) return false
        val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject
        return result.isError || payload?.get("catalog_unchanged") == JsonPrimitive(true)
    }
}

/** Fresh per flow collection; parallel tool workers inherit the same bounded repair ledger. */
internal class ToolArgumentRepairScope(val budget: ToolArgumentRepairBudget = ToolArgumentRepairBudget()) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolArgumentRepairScope>
}
