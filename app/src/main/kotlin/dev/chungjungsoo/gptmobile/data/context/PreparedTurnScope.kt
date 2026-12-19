package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Protected preparation provenance. These are original-input hashes, never redacted-export hashes. */
@Serializable
data class PreparedTurnPlan(val schemaSha256: String, val replaySha256: String, val advertisedTools: Int, val replayResults: Int) {
    init {
        require(listOf(schemaSha256, replaySha256).all { it.matches(Regex("[a-f0-9]{64}")) })
        require(advertisedTools >= 0 && replayResults >= 0)
    }
}

/** An exact final-wire identity, distinct from the earlier provider-neutral plan. */
@Serializable
data class PreparedTurnReceipt(val wireSha256: String, val admissionSha256: String, val plan: PreparedTurnPlan? = null) {
    companion object {
        internal fun capture(payload: String, admission: RequestAdmissionReceipt, capacity: CapacitySnapshot, plan: PreparedTurnPlan?): PreparedTurnReceipt {
            val wire = researchHash(payload)
            val identity = buildJsonObject {
                put("schema", "prepared-turn.v1")
                put("wire_sha256", wire)
                // These versioned DTO representations are hashed only in this protected
                // admission path. Prompt bytes and credentials never enter a log field.
                put("admission", admission.toString())
                put("capacity", capacity.copy(observedAtMillis = 0).toString())
                plan?.let {
                    put("schemas_sha256", it.schemaSha256)
                    put("replay_sha256", it.replaySha256)
                    put("advertised_tools", it.advertisedTools)
                    put("replay_results", it.replayResults)
                }
            }
            return PreparedTurnReceipt(wire, researchHash(identity.toString()), plan)
        }
    }
}

/** The final serializer consumes this scope; it does not bypass its live authorization guard. */
internal class PreparedTurnScope(val plan: PreparedTurnPlan) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PreparedTurnScope>

    /** Advisory/review requests may inherit the coroutine, but never the primary's schema/replay proof. */
    fun forRequest(role: String): PreparedTurnPlan? = plan.takeIf { role in setOf("primary", "github-output-continuation") }
}
