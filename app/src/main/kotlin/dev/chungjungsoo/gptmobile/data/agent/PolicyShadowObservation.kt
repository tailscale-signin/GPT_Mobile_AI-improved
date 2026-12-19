package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Observations contain decisions, never executable callbacks or replacements for the selected policy. */
internal object PolicyShadowObservation {
    enum class Decision { ALLOW, BLOCK }

    data class Candidate(val policyVersion: String, val decision: Decision) {
        init {
            require(version.matches(policyVersion))
        }
    }

    private val version = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")

    fun record(inputDigest: String, activeVersion: String, selectedDecision: Decision, candidate: Candidate?): JsonObject {
        require(inputDigest.matches(Regex("[a-f0-9]{64}")))
        require(version.matches(activeVersion))
        return buildJsonObject {
            put("schema", "policy.shadow-observation.v1")
            put("input_sha256", inputDigest)
            put("active_policy_version", activeVersion)
            put("selected_decision", selectedDecision.name)
            put("candidate_state", if (candidate == null) "UNAVAILABLE" else "OBSERVED")
            candidate?.let {
                put("candidate_policy_version", it.policyVersion)
                put("candidate_decision", it.decision.name)
                put("decisions_agree", selectedDecision == it.decision)
            }
            put("execution_authority", false)
            put("budget_authority", false)
        }
    }

    fun recovery(inputDigest: String, selected: ObservedExecutionOutcome.Recovery, candidate: ObservedExecutionOutcome.Recovery): JsonObject {
        require(inputDigest.matches(Regex("[a-f0-9]{64}")))
        return buildJsonObject {
            put("schema", "policy.recovery-shadow.v1")
            put("input_sha256", inputDigest)
            put("active_policy_version", "trusted-operation-effects.v1")
            put("selected_decision", selected.name)
            put("candidate_policy_version", "legacy-read-approval.v1")
            put("candidate_decision", candidate.name)
            put("decisions_agree", selected == candidate)
            put("execution_authority", false)
            put("budget_authority", false)
        }
    }
}
