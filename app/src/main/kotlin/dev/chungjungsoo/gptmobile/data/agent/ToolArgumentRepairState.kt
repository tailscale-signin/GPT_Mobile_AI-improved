package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Durable bounded rejection identity; it never admits or executes a proposal. */
internal class ToolArgumentRepairState {
    data class Attempt(val signature: String, val proposal: String, val previous: Int?, val attempt: Int, val capacityReached: Boolean, val unchangedProposal: Boolean)

    private val failures = linkedMapOf<String, Int>()
    private val lastProposals = mutableMapOf<String, String>()
    private val maxConstraints = 128

    @Synchronized
    fun snapshot(): List<JsonObject> = failures.map { (signature, attempt) ->
        buildJsonObject {
            put("argument_repair_signature_hash", signature)
            put("argument_repair_attempt", attempt)
            lastProposals[signature]?.let { put("argument_repair_proposal_hash", it) }
        }
    }

    /** The caller validates the durable task scope before supplying any receipts. */
    @Synchronized
    fun restore(receipts: Iterable<JsonObject>) {
        for (receipt in receipts) {
            val signature = (receipt["argument_repair_signature_hash"] as? JsonPrimitive)?.contentOrNull ?: continue
            val attempt = (receipt["argument_repair_attempt"] as? JsonPrimitive)?.intOrNull ?: continue
            if (!signature.matches(Regex("[a-f0-9]{64}")) || attempt !in 1..2) continue
            if (failures.size < maxConstraints || signature in failures) {
                val previous = failures[signature] ?: 0
                failures[signature] = maxOf(previous, attempt)
                (receipt["argument_repair_proposal_hash"] as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { attempt >= previous && it.matches(Regex("[a-f0-9]{64}")) }
                    ?.let { lastProposals[signature] = it }
            }
        }
    }

    @Synchronized
    fun record(definition: AgentToolDefinition, arguments: JsonObject, errors: List<String>, validatorSource: String, catalogSelection: Boolean = false): Attempt {
        require(errors.isNotEmpty())
        val identity = buildJsonObject {
            put("schema", "tool.argument-repair.v1")
            put("tool", definition.name)
            put("contract", ToolContractFingerprint.schema(definition.inputSchema))
            put("validator_source", validatorSource)
            // Native execution selectors define state. A new provider call ID or
            // guessed argument value cannot replenish this constraint allowance.
            put("contract_version", definition.contractVersion.toString())
            definition.githubSelectedRepository?.let { put("selected_repository", it) }
            definition.githubSelectedRef?.let { put("selected_ref", it) }
            arguments["action"]?.let { put("action", it) }
            if (catalogSelection && arguments["names"] is JsonArray) put("names", arguments.getValue("names"))
            put("constraints", JsonArray(errors.sorted().map(::JsonPrimitive)))
        }
        val signature = MessageDigest.getInstance("SHA-256").digest(identity.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val previous = failures[signature]
        val proposal = ToolContractFingerprint.exact(
            buildJsonObject {
                put("constraint_state", signature)
                put("arguments", arguments)
            }
        )
        val unchangedProposal = lastProposals[signature] == proposal
        val capacityReached = previous == null && failures.size >= maxConstraints
        val attempt = if (capacityReached) 2 else ((previous ?: 0) + 1).coerceAtMost(2)
        if (!capacityReached) {
            failures[signature] = attempt
            lastProposals[signature] = proposal
        }
        return Attempt(signature, proposal, previous, attempt, capacityReached, unchangedProposal)
    }
}
