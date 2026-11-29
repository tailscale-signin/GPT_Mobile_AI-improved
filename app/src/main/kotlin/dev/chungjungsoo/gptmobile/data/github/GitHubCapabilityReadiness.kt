package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Exact admission inventories describe a missing capability; they never enable a disabled tool. */
internal object GitHubCapabilityReadiness {
    const val FEATURE = "CAPABILITY_READINESS_EVIDENCE_V1"
    val observations = setOf("CATALOG_NO_GITHUB_CAPABILITIES", "CATALOG_CAPABILITIES_NOT_ADVERTISED")
    val countFields = setOf("github_authorized_tool_count", "github_advertised_tool_count")

    fun observe(advertised: List<AgentToolDefinition>, authorized: List<AgentToolDefinition>, catalogObservation: String?): JsonObject {
        fun count(tools: List<AgentToolDefinition>) = tools.filter { it.modelVisible && (it.name.startsWith("github_") || it.name.isGatewayRepositoryTool()) }.distinctBy { it.name }.size
        val allowed = count(authorized)
        val exposed = count(advertised)
        // No directory can expose an empty admitted inventory. Report that local
        // prerequisite first instead of suggesting a remote authorization failure
        // or merely reloading schemas that were never available in this round.
        val observation = when {
            catalogObservation == "CATALOG_TOOL_NOT_EXPOSED" && allowed == 0 && exposed == 0 -> "CATALOG_NO_GITHUB_CAPABILITIES"
            catalogObservation != null -> catalogObservation
            allowed == 0 -> "CATALOG_NO_GITHUB_CAPABILITIES"
            else -> "CATALOG_CAPABILITIES_NOT_ADVERTISED"
        }
        return buildJsonObject {
            put("github_prerequisite_observation", observation)
            put("github_authorized_tool_count", allowed)
            put("github_advertised_tool_count", exposed)
        }
    }

    fun guidance(observation: String?): String = when (observation) {
        "CATALOG_TOOL_NOT_EXPOSED" -> "The authorized tool catalog is not exposed in this round. Review the selected GitHub connection and enabled tools, then resume the saved task."
        "CATALOG_INITIAL_REQUEST_UNAVAILABLE" -> "The GitHub catalog could not prepare its initial discovery request. Review connection readiness, then resume the saved task."
        "CATALOG_NO_GITHUB_CAPABILITIES" -> "No GitHub operations are available in the selected profile/chat tool inventory. Review the profile's tool switches, the chat's GitHub tool selection, and the selected GitHub connection, then resume the saved task. This admission check did not dispatch a GitHub operation, so repository authorization remains untested by this check."
        else -> "Authorized GitHub operations are missing from this round's tool inventory. Reload the selected connection's tools, then resume the saved task."
    }

    fun validValue(key: String, value: JsonElement): JsonElement? = (value as? JsonPrimitive)?.takeIf {
        key in countFields && !it.isString && it.intOrNull in 0..16_000_000
    }
}
