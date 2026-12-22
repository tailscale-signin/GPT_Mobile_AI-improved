package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Shared interpretation of a branch observation. Never grants merge permission. */
internal class EffectiveBranchPolicy private constructor(val state: String, val names: JsonArray?) {
    val verified get() = state != "UNKNOWN"

    companion object {
        fun from(data: JsonObject?): EffectiveBranchPolicy? {
            val policy = data?.get("policy") as? JsonObject
            val unavailable = (data?.get("protection") as? JsonObject)?.get("available") == JsonPrimitive(false)
            if (policy == null && !unavailable) return null
            val names = policy?.get("observed_required_checks") as? JsonArray
            val state = (policy?.get("required_checks_state") as? JsonPrimitive)?.content
            val classicAbsenceVerified = policy?.get("classic_absence_verified_at_branch_head") == JsonPrimitive(true) &&
                policy?.get("rules_available") == JsonPrimitive(true)
            val complete = policy?.get("required_checks_complete") == JsonPrimitive(true) &&
                policy["rules_available"] != JsonPrimitive(false) &&
                (!unavailable || classicAbsenceVerified)
            val verified = when {
                !complete -> "UNKNOWN"
                state == "VERIFIED_NONE" && names.isNullOrEmpty() -> "VERIFIED_NONE"
                state == "VERIFIED_PRESENT" && (names == null || names.isNotEmpty()) -> "VERIFIED_PRESENT"
                else -> "UNKNOWN"
            }
            return EffectiveBranchPolicy(verified, names)
        }
    }
}
