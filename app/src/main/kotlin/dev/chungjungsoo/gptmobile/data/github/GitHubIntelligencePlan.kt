package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Planning inputs frozen at primary admission. Live grants and execution receipts have separate owners. */
internal class GitHubIntelligencePlan(
    preferences: GitHubChatProfileOverride,
    task: String,
    effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null
) {
    val strategy = GitHubEngineeringStrategy.predict(preferences.intelligenceLevel, task).let { predicted ->
        val level = if (effort == null || task.isBlank()) predicted.level else predicted.level.forEffort(effort, predicted.complexity)
        predicted.copy(level = level, selectedEffort = effort)
    }
    val preferences = preferences.copy(intelligenceLevel = strategy.level)

    fun receipt(contextTokens: Int, outputTokens: Int, catalogEnabled: Boolean, repetitionGuard: Boolean): JsonObject = buildJsonObject {
        put("schema", "github.intelligence-plan.v7")
        put("scope", "ADMITTED_PLANNING_INPUTS")
        put("settings", settingsReceipt(preferences))
        put("task_complexity", strategy.complexity.name)
        strategy.selectedEffort?.let { put("selected_effort", it.name) }
        put("requested_effort", strategy.effort.name)
        put("context_ceiling_tokens", contextTokens)
        put("resolved_output_cap", outputTokens)
        put("adaptive_catalog_preference", catalogEnabled)
        put("repetition_guard", repetitionGuard)
    }

    companion object {
        private val codec = Json { encodeDefaults = true }

        // Closed enums, booleans and validated numeric settings are safe to describe. Everything
        // else (including new fields, workflow prompts, destination IDs and consents) stays opaque.
        private val publicFields = setOf(
            "webSearch", "githubTools", "engineeringMode", "maximumContext", "engineeringMemory",
            "contextVariant", "allowCloudEngineeringMemory", "sampling", "copilotExecutionOwner",
            "engineeringGatewayDefaultApplied", "intelligenceLevel", "nextActionPolicy", "evidenceElaboration"
        )

        // Compare exactly the profile inputs consumed by a newly submitted Gateway job.
        fun sameGatewayInputs(accepted: GitHubChatProfileOverride, current: GitHubChatProfileOverride): Boolean =
            accepted.engineeringGatewayProfileUid == current.engineeringGatewayProfileUid &&
                accepted.executionBatchMode == current.executionBatchMode &&
                accepted.contextVariant == current.contextVariant &&
                accepted.nextActionPolicy == current.nextActionPolicy &&
                accepted.engineeringMode == current.engineeringMode &&
                accepted.engineeringMemory == current.engineeringMemory &&
                accepted.sampling == current.sampling

        internal fun settingsReceipt(settings: GitHubChatProfileOverride): JsonObject {
            val fields = codec.encodeToJsonElement(GitHubChatProfileOverride.serializer(), settings) as JsonObject
            return buildJsonObject {
                put("settings_sha256", GitHubEvidenceBook.digest(fields.toString()))
                put("preferences", JsonObject(fields.filterKeys { it in publicFields }))
                put("quick_workflow_count", settings.quickWorkflows.size)
                put("gateway_selected", !settings.engineeringGatewayProfileUid.isNullOrBlank())
                put("execution_batch_mode", settings.executionBatchMode.takeIf { it in setOf("standard", "smart", "full") } ?: "unknown")
            }
        }
    }
}
