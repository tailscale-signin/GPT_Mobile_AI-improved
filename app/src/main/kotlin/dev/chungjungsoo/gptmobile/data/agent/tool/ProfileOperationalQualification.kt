package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A tool-specific execution observation, separate from reasoning and complete engineering qualification. */
internal object ProfileOperationalQualification {
    enum class State { UNAVAILABLE, EVIDENCE_UNAVAILABLE, UNTESTED, STALE, RECOVERY_REQUIRED, INSUFFICIENT_EVIDENCE, OBSERVED_RELIABLE }

    data class Result(val state: State, val successes: Int, val failures: Int, val lastAt: Long?) {
        val automaticRecoveryEligible get() = state !in setOf(State.UNAVAILABLE, State.EVIDENCE_UNAVAILABLE, State.RECOVERY_REQUIRED)
        val summary get() = when (state) {
            State.UNAVAILABLE -> "Current tool contract is unavailable."
            State.EVIDENCE_UNAVAILABLE -> "Execution history could not be verified; automatic recovery waits for current evidence."
            State.UNTESTED -> "Tool execution has not been observed for this setup."
            State.STALE -> "Earlier execution evidence is stale; current capability is unconfirmed."
            State.RECOVERY_REQUIRED -> "Recent repeated failures require recovery before automatic escalation."
            State.INSUFFICIENT_EVIDENCE -> "Too few successful executions to qualify this tool."
            State.OBSERVED_RELIABLE -> "Observed executions support this tool only; full workflow ability is unconfirmed."
        }

        fun receipt(): JsonObject = buildJsonObject {
            put("schema", "profile.operational-qualification.v1")
            put("state", state.name)
            put("successful_executions", successes)
            put("failed_executions", failures)
            lastAt?.let { put("last_observed_at", it) }
            put("scope", "EXACT_PROFILE_SOURCE_AUTHORITY_TOOL_CONTRACT")
            put("engineering_workflow_qualified", false)
            put("execution_authority", false)
        }
    }

    fun evaluate(available: Boolean, health: ProfileToolHealth?, now: Long): Result {
        val state = when {
            !available -> State.UNAVAILABLE
            health == null -> State.UNTESTED
            now - health.lastAt !in 0 until ProfileToolFailureKnowledge.MAX_AGE_MS -> State.STALE
            health.consecutiveFailures >= 2 -> State.RECOVERY_REQUIRED
            health.successes < 3 || health.consecutiveFailures > 0 || health.reliability < 75 -> State.INSUFFICIENT_EVIDENCE
            else -> State.OBSERVED_RELIABLE
        }
        return Result(state, health?.successes ?: 0, health?.failures ?: 0, health?.lastAt)
    }
}
